package de.invesdwin.context.client.swing.layout;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.HeadlessException;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JScrollPane;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import bibliothek.gui.dock.SplitDockStation;
import bibliothek.gui.dock.SplitDockStation.Orientation;
import bibliothek.gui.dock.common.CControl;
import bibliothek.gui.dock.common.CGrid;
import bibliothek.gui.dock.common.CWorkingArea;
import bibliothek.gui.dock.common.DefaultSingleCDockable;
import bibliothek.gui.dock.common.SingleCDockable;
import bibliothek.gui.dock.common.location.CWorkingAreaLocation;
import bibliothek.gui.dock.common.mode.ExtendedMode;
import bibliothek.gui.dock.station.split.Node;
import de.invesdwin.context.client.swing.frame.content.ContentPaneDockable;
import de.invesdwin.context.client.swing.frame.content.CustomTheme;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaRegionLayout;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.collections.Collections;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.collections.Arrays;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.math.Doubles;
import de.invesdwin.util.math.Integers;
import de.invesdwin.util.swing.EventDispatchThreadUtil;

/**
 * The BorderLayout-like contract of {@link WorkingAreaLocation}, measured on the framework's own objects: one working
 * area, dockables placed through {@code newLocation}, and the geometry read back from each dockable's components.
 * <p>
 * Geometry rather than the placement call, because the framework lays a split tree out as ONE component whose leaves get
 * absolute bounds ({@code Leaf.resetDisplayerBounds} copies them from {@code SplitNode}), so "does this region have room,
 * and can its tabs be seen" is only answerable by measuring. The numbers this replaces are measured on this box, not
 * remembered - before regions named their leaf as well as their node:
 * <ul>
 * <li>two views asked at {@code south(0.25, 2)} (the old South, whose node id was the enum ordinal) came out 182 px and
 * 22 px tall instead of sharing one tabbed region,
 * <li>the points-of-interest ask {@code east(0, 4)} gave its dockable 22 px of a 1600 px frame,
 * <li>an ask that named only one side of a split starved both children of that split.
 * </ul>
 * The framework is not what was missing: it documents the ratio as a fraction of the parent, addresses a split node by
 * id, and a leaf is what the views of one region share as tabs.
 * <p>
 * All Swing work runs on the event thread - this module's fixture installs assertj-swing's
 * {@code FailOnThreadViolationRepaintManager}, which turns an off-EDT frame construction into an error rather than a
 * silent race. Bounds are only meaningful once the frame has been laid out, so nothing is read before
 * {@code packAndValidate}, and the cells skip with the reason when the JVM has no display.
 */
@NotThreadSafe
public class WorkingAreaRegionGeometryTest {

    /**
     * A region that shares the screen with other regions must still be big enough to show its tab labels; the overflow
     * menu a starved station falls back to is not an affordance a user finds.
     */
    private static final int MIN_USABLE_REGION_WIDTH_PX = 200;

    /**
     * The height bar is deliberately lower than the width bar: a tab strip needs horizontal room for its labels, while
     * vertically a region only has to be more than the 22 px a starved region collapses to. Measured with all five
     * regions present, the thinnest is the north strip at 117 px of a 900 px frame.
     */
    private static final int MIN_USABLE_REGION_HEIGHT_PX = 100;

    private static final int FRAME_WIDTH_PX = 1600;
    private static final int FRAME_HEIGHT_PX = 900;

    private JFrame frame;
    private CControl control;
    private CWorkingArea workingArea;
    private final List<SingleCDockable> dockables = new ArrayList<>();
    private final Map<String, JScrollPane> contents = ILockCollectionFactory.getInstance(false)
            .newLinkedMap();

    @BeforeEach
    public void setUp() throws Exception {
        Assumptions.assumeTrue(!GraphicsEnvironment.isHeadless(),
                "region bounds only exist once the frame is laid out, and this JVM is headless");
        EventDispatchThreadUtil.invokeAndWait(() -> {
            try {
                frame = new JFrame("working-area-regions");
            } catch (final HeadlessException e) {
                Assumptions.assumeTrue(false, "no display reachable for the layout cells: " + e.getMessage());
                return;
            }
            control = new CControl(frame);
            final CGrid grid = new CGrid(control);
            workingArea = control.createWorkingArea("contentPaneDockable");
            grid.add(1, 1, 1, 1, workingArea);
            control.getContentArea().deploy(grid);
            //our own theme, so the tab metrics measured here are the metrics the application gets
            control.getController().setTheme(new CustomTheme());
            //the same wiring as ContentPaneView.initComponent: without a content pane on the frame nothing is laid out,
            //and every number below would measure the harness instead of the placement
            final JPanel contentPaneComponent = new JPanel();
            contentPaneComponent.setLayout(new GridLayout());
            contentPaneComponent.add(control.getContentArea());
            frame.setContentPane(contentPaneComponent);
            frame.setSize(FRAME_WIDTH_PX, FRAME_HEIGHT_PX);
            frame.pack();
            frame.setSize(FRAME_WIDTH_PX, FRAME_HEIGHT_PX);
            frame.setVisible(true);
        });
    }

    @AfterEach
    public void tearDown() throws Exception {
        if (control == null) {
            return;
        }
        EventDispatchThreadUtil.invokeAndWait(() -> {
            for (final SingleCDockable dockable : dockables) {
                control.removeDockable(dockable);
            }
            dockables.clear();
            contents.clear();
            control.destroy();
            frame.dispose();
        });
    }

    // ---- placement, always on the event thread -----------------------------

    private void show(final List<Placement> placements) throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            for (final Placement placement : placements) {
                final JPanel panel = new JPanel();
                panel.setName(placement.id);
                final JScrollPane content = new JScrollPane(panel);
                contents.put(placement.id, content);
                //the application's own dockable type and placement rule, so a change to that rule is caught here as
                //well as in the cells that start the whole application
                final ContentPaneDockable dockable = new ContentPaneDockable(placement.id, null, placement.id, content,
                        placement.region);
                dockables.add(dockable);
                workingArea.add(dockable);
                placement.region.setLocation(dockable, workingArea);
                dockable.setVisible(true);
                //the production wiring: ContentPaneView.addView composes the programmed regions after every region
                //arrival, so the geometry below is the one a real first start gets, not a lucky ask order
                Assertions.assertThat(WorkingAreaRegionLayout.compose(workingArea))
                        .as("[" + placement.id + "] region composed").isTrue();
            }
        });
    }

    private static final class Placement {
        private final String id;
        private final WorkingAreaLocation region;

        private Placement(final String id, final WorkingAreaLocation region) {
            this.id = id;
            this.region = region;
        }
    }

    private static Placement placed(final String id, final WorkingAreaLocation region) {
        return new Placement(id, region);
    }

    // ---- measurement -------------------------------------------------------

    private static final class RegionBounds {

        private final int x;
        private final int y;
        private final int width;
        private final int height;
        private final int tabStripWidth;
        private final int tabStripHeight;

        private RegionBounds(final int x, final int y, final int width, final int height, final int tabStripWidth,
                final int tabStripHeight) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.tabStripWidth = tabStripWidth;
            this.tabStripHeight = tabStripHeight;
        }

        @Override
        public boolean equals(final Object other) {
            if (!(other instanceof RegionBounds)) {
                return false;
            }
            final RegionBounds bounds = (RegionBounds) other;
            return bounds.x == x && bounds.y == y && bounds.width == width && bounds.height == height;
        }

        @Override
        public int hashCode() {
            return x * 31 + y * 31 + width * 7 + height;
        }

        private int boxWidth() {
            return tabStripWidth > 0 ? tabStripWidth : width;
        }

        private int boxHeight() {
            return tabStripHeight > 0 ? tabStripHeight : height;
        }

        @Override
        public String toString() {
            return "@" + x + "," + y + " " + width + "x" + height
                    + (tabStripWidth > 0 ? " tabs=" + tabStripWidth + "x" + tabStripHeight : "");
        }

    }

    private Map<String, RegionBounds> measure() throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(() -> {
            packAndValidate();
            final Map<String, RegionBounds> bounds = ILockCollectionFactory.getInstance(false).newLinkedMap();
            for (final SingleCDockable dockable : dockables) {
                final Component content = ((ContentPaneDockable) dockable).getComponent();
                final Component tabStrip = tabStripOf(content);
                final int[] offset = absoluteOffset(content);
                bounds.put(dockable.getUniqueId(),
                        new RegionBounds(offset[0], offset[1], content.getWidth(), content.getHeight(),
                                tabStrip == null ? 0 : tabStrip.getWidth(), tabStrip == null ? 0 : tabStrip.getHeight()));
            }
            return bounds;
        });
    }

    /** The component's absolute offset inside the window, walked from its parents without needing it to be showing. */
    private static int[] absoluteOffset(final Component content) {
        int x = 0;
        int y = 0;
        Component walk = content;
        while (walk != null) {
            x += walk.getX();
            y += walk.getY();
            walk = walk.getParent();
        }
        return new int[] { x, y };
    }

    /**
     * The tab strip a dockable's region is drawn with: the first "Tab" component owned by one of its ancestors. Null
     * means its ancestry offers no tab affordance at all.
     */
    private static Component tabStripOf(final Component content) {
        Component walk = content.getParent();
        while (walk != null) {
            if (walk instanceof Container) {
                for (final Component child : ((Container) walk).getComponents()) {
                    if (child.getClass().getName().contains("Tab")) {
                        return child;
                    }
                }
            }
            walk = walk.getParent();
        }
        return null;
    }

    private void packAndValidate() {
        //layout settles over more than one pass; a single validate right after setVisible reads the pre-layout tree
        for (int i = 0; i < 5; i++) {
            frame.validate();
            frame.repaint();
        }
    }

    private Map<String, RegionBounds> arrange(final Placement... placements) throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            for (final SingleCDockable dockable : dockables) {
                control.removeDockable(dockable);
            }
            dockables.clear();
            contents.clear();
            //an empty station: leftover split nodes from an earlier arrangement must never be measured as this one's
            workingArea.deploy(new CGrid(control));
        });
        show(Arrays.asList(placements));
        return measure();
    }

    private static String describe(final Map<String, RegionBounds> bounds) {
        final StringBuilder builder = new StringBuilder(" bounds:");
        for (final Map.Entry<String, RegionBounds> entry : bounds.entrySet()) {
            builder.append("\n   ").append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.toString();
    }

    private static int smallestWidth(final Map<String, RegionBounds> bounds) {
        int smallest = Integer.MAX_VALUE;
        for (final RegionBounds entry : bounds.values()) {
            smallest = Integers.min(smallest, entry.width);
        }
        return smallest;
    }

    private static int smallestHeight(final Map<String, RegionBounds> bounds) {
        int smallest = Integer.MAX_VALUE;
        for (final RegionBounds entry : bounds.values()) {
            smallest = Integers.min(smallest, entry.height);
        }
        return smallest;
    }

    // ---- cells -------------------------------------------------------------

    @Test
    public void everyRegionGetsUsableBounds() throws Exception {
        show(Arrays.asList(placed("center", WorkingAreaLocation.Center),
                placed("north", WorkingAreaLocation.North), placed("south", WorkingAreaLocation.South),
                placed("west", WorkingAreaLocation.West), placed("east", WorkingAreaLocation.East)));
        final Map<String, RegionBounds> bounds = measure();
        Assertions.assertThat(smallestWidth(bounds)).as("no region starved horizontally" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
        Assertions.assertThat(smallestHeight(bounds)).as("no region starved vertically" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
    }

    @Test
    public void theCentreIsARegionAndNotTheWholeArea() throws Exception {
        //Center used to resolve to the bare working area, which is why a side region could only be placed beside it by
        //luck of the opening order
        show(Arrays.asList(placed("center", WorkingAreaLocation.Center),
                placed("south", WorkingAreaLocation.South)));
        final Map<String, RegionBounds> bounds = measure();
        final RegionBounds centre = bounds.get("center");
        Assertions.assertThat(centre.width).as("centre does not own the whole width" + describe(bounds))
                .isLessThan(FRAME_WIDTH_PX);
        Assertions.assertThat(centre.height).as("centre gives the south region its rows" + describe(bounds))
                .isLessThan(FRAME_HEIGHT_PX);
        Assertions.assertThat(bounds.get("south")).as("south is a region of its own" + describe(bounds))
                .isNotEqualTo(centre);
        Assertions.assertThat(bounds.get("south").height).as("and a usable one" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
    }

    @Test
    public void viewsOfOneRegionShareItsLeafAndTheirTabStripIsUsable() throws Exception {
        show(Arrays.asList(placed("chart", WorkingAreaLocation.Center),
                placed("PositionManager", WorkingAreaLocation.South),
                placed("TradeAlerts", WorkingAreaLocation.South)));
        final Map<String, RegionBounds> bounds = measure();
        Assertions.assertThat(bounds.get("TradeAlerts")).as("both views of South share the region" + describe(bounds))
                .isEqualTo(bounds.get("PositionManager"));
        final RegionBounds south = bounds.get("PositionManager");
        Assertions.assertThat(south.tabStripWidth).as("the shared region draws a tab strip with room for its labels"
                + describe(bounds)).isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
        Assertions.assertThat(south.tabStripHeight).as("and a strip that is actually laid out" + describe(bounds))
                .isPositive();
        final List<List<String>> groups = DockingTestMeasurements.leafGroups((SplitDockStation) workingArea.getStation());
        Assertions.assertThat(groups).as("two leaves: South's tabbed pair and the centre" + describe(bounds)).hasSize(2)
                .contains(List.of("PositionManager", "TradeAlerts"), List.of("chart"));
    }

    @Test
    public void fourSideRegionsAndTheCentreAllStayUsable() throws Exception {
        //the programmatic contract stops at "centre plus sides": everything more complex than that is a written
        //layout, not an ask (see the WorkingAreaLocation comment on why a nested ask does not compose here)
        show(Arrays.asList(placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East), placed("POI", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South),
                placed("TradeAlerts", WorkingAreaLocation.South)));
        final Map<String, RegionBounds> bounds = measure();
        Assertions.assertThat(smallestWidth(bounds)).as("no region starved horizontally" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
        Assertions.assertThat(smallestHeight(bounds)).as("no region starved vertically" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
        Assertions.assertThat(bounds.get("POI")).as("the two detail views share the east region" + describe(bounds))
                .isEqualTo(bounds.get("POI-Orders"));
        Assertions.assertThat(bounds.get("chart")).as("the centre keeps its own space" + describe(bounds))
                .isNotEqualTo(bounds.get("POI"));
        final List<List<String>> groups = DockingTestMeasurements.leafGroups((SplitDockStation) workingArea.getStation());
        Assertions.assertThat(groups).as("three leaves, each region's views tabbed together" + describe(bounds)).hasSize(3)
                .contains(List.of("POI", "POI-Orders"), List.of("PositionManager", "TradeAlerts"), List.of("chart"));
    }

    /**
     * Focus is what the old reuse rule keyed on: it asked {@code setLocationsAside(Filter)}, which searches the focus
     * history for a dockable of the same region. Every real view is shown with a focus request, so this is the shape
     * the application is in - and the two views of one region must still end up in the same leaf.
     */
    @Test
    public void focusedViewsOfOneRegionStillShareTheirLeaf() throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            for (final Placement placement : Arrays.asList(placed("PositionManager", WorkingAreaLocation.South),
                    placed("TradeAlerts", WorkingAreaLocation.South))) {
                final JPanel panel = new JPanel();
                panel.setName(placement.id);
                final JScrollPane content = new JScrollPane(panel);
                contents.put(placement.id, content);
                final ContentPaneDockable dockable = new ContentPaneDockable(placement.id, null, placement.id, content,
                        placement.region);
                dockables.add(dockable);
                workingArea.add(dockable);
                placement.region.setLocation(dockable, workingArea);
                dockable.setVisible(true);
                Assertions.assertThat(WorkingAreaRegionLayout.compose(workingArea)).isTrue();
                dockable.requestFocus();
            }
        });
        final Map<String, RegionBounds> bounds = measure();
        Assertions.assertThat(bounds.get("TradeAlerts")).as("both views of South in one leaf" + describe(bounds))
                .isEqualTo(bounds.get("PositionManager"));
        Assertions.assertThat(DockingTestMeasurements.leafGroups((SplitDockStation) workingArea.getStation()))
                .as("one shared South leaf" + describe(bounds)).hasSize(1)
                .contains(List.of("PositionManager", "TradeAlerts"));
    }

    /**
     * The BorderLayout-shaped geometry the programmed regions promise, asserted ABSOLUTELY rather than by comparing two
     * orders for equality: an earlier version of this cell only demanded that two opening orders measured the same, so
     * two equally collapsed orders (centre taking everything, sides 0 px tall) passed it. The centre is a column beside
     * the east column in one row, and the south strip spans the full width under both.
     */
    private static void assertBorderLayoutRowAndStrip(final Map<String, RegionBounds> bounds) {
        Assertions.assertThat(bounds).as("five region views measured" + describe(bounds)).hasSize(5);
        final RegionBounds centre = bounds.get("chart");
        final RegionBounds east = bounds.get("POI-Orders");
        final RegionBounds south = bounds.get("PositionManager");
        Assertions.assertThat(centre.height).as("centre and east share one row, so they are equally tall"
                + describe(bounds)).isCloseTo(east.height, org.assertj.core.api.Assertions.within(1));
        Assertions.assertThat(east.height).as("the east column is not a collapsed strip"
                + describe(bounds)).isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
        Assertions.assertThat(south.width).as("the south strip spans the whole row width"
                + describe(bounds)).isGreaterThan(centre.width + east.width);
        Assertions.assertThat(centre.width).as("the centre column is wider than the east column"
                + describe(bounds)).isGreaterThan(east.width);
        Assertions.assertThat(south.height).as("the south strip is shorter than the row above it"
                + describe(bounds)).isLessThan(centre.height);
        Assertions.assertThat(smallestWidth(bounds)).as("no region starved horizontally" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
        Assertions.assertThat(smallestHeight(bounds)).as("no region starved vertically" + describe(bounds))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
    }

    @Test
    public void theProgrammedRegionsLandOnTheSameBorderLayoutWhateverOrderViewsOpenIn() throws Exception {
        //non-blocking strategy initialisation made the creation order dynamic; the BorderLayout the regions promise
        //must be a value of the set of views, not of the sequence they happened to arrive in
        final Map<String, RegionBounds> baseline = arrange(placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East), placed("POI", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South), placed("TradeAlerts", WorkingAreaLocation.South));
        assertBorderLayoutRowAndStrip(baseline);
        final List<List<Placement>> orders = Arrays.asList(
                //views-first: the order that used to collapse the layout (sides asked before any centre exists)
                Arrays.asList(placed("PositionManager", WorkingAreaLocation.South),
                        placed("POI-Orders", WorkingAreaLocation.East), placed("TradeAlerts", WorkingAreaLocation.South),
                        placed("POI", WorkingAreaLocation.East), placed("chart", WorkingAreaLocation.Center)),
                //south/east interleaved, centre last
                Arrays.asList(placed("POI", WorkingAreaLocation.East), placed("TradeAlerts", WorkingAreaLocation.South),
                        placed("chart", WorkingAreaLocation.Center), placed("POI-Orders", WorkingAreaLocation.East),
                        placed("PositionManager", WorkingAreaLocation.South)),
                //centre inserted among the side asks, last region a side
                Arrays.asList(placed("PositionManager", WorkingAreaLocation.South), placed("chart", WorkingAreaLocation.Center),
                        placed("POI", WorkingAreaLocation.East), placed("TradeAlerts", WorkingAreaLocation.South),
                        placed("POI-Orders", WorkingAreaLocation.East)));
        int orderIndex = 0;
        for (final List<Placement> order : orders) {
            orderIndex++;
            final Map<String, RegionBounds> measured = arrange(order.toArray(new Placement[0]));
            assertBorderLayoutRowAndStrip(measured);
            for (final String id : baseline.keySet()) {
                Assertions.assertThat(measured.get(id)).as("[" + id + "] in order " + orderIndex
                        + " must equal the centre-first baseline; baseline" + describe(baseline) + " order "
                        + orderIndex + describe(measured)).isEqualTo(baseline.get(id));
            }
        }
    }

    @Test
    public void regionRatiosAreFractionsOfTheWorkingArea() {
        //a ratio that is not a fraction is how a region ends up 22 px: the framework stores the value unclamped
        //(SplitNode.setBounds) and floors only the resulting pixels at zero
        for (final double ratio : new double[] { WorkingAreaLocation.RATIO_NORTH, WorkingAreaLocation.RATIO_SOUTH,
                WorkingAreaLocation.RATIO_WEST, WorkingAreaLocation.RATIO_EAST }) {
            Assertions.assertThat(ratio).as("ratio used by a region").isStrictlyBetween(0.0, 1.0);
        }
        Assertions.assertThat(WorkingAreaLocation.RATIO_SOUTH + WorkingAreaLocation.RATIO_NORTH)
                .as("the two horizontal regions together must leave the centre room").isLessThan(1.0);
        Assertions.assertThat(WorkingAreaLocation.RATIO_EAST + WorkingAreaLocation.RATIO_WEST)
                .as("the two vertical regions together must leave the centre room").isLessThan(1.0);
    }

    @Test
    public void writtenLayoutRoundTripsIntoTheSameRegions() throws Exception {
        show(Arrays.asList(placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South)));
        final Map<String, RegionBounds> before = measure();
        Assertions.assertThat(before).as("three regions placed" + describe(before)).hasSize(3);

        final File layoutFile = File.createTempFile("working-area-regions-roundtrip", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> {
                try {
                    control.writeXML(layoutFile);
                } catch (final Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Assertions.assertThat(layoutFile.length()).as("written layout xml size in bytes").isPositive();
            //the elements PersistentLayoutManager.extractPlaceholders parses: the written tree names every dockable
            final String xml = Files.readFileToString(layoutFile);
            Assertions.assertThat(xml.split("<placeholder>").length - 1)
                    .as("placeholder elements naming the dockables in the written xml").isGreaterThanOrEqualTo(3);
            EventDispatchThreadUtil.invokeAndWait(() -> {
                try {
                    control.readXML(layoutFile);
                } catch (final Exception e) {
                    throw new RuntimeException(e);
                }
            });
            final Map<String, RegionBounds> after = measure();
            final List<String> beforeIds = new ArrayList<>(before.keySet());
            final List<String> afterIds = new ArrayList<>(after.keySet());        beforeIds.sort(String::compareTo);        afterIds.sort(String::compareTo);
            Assertions.assertThat(afterIds).as("same dockables after readXML" + describe(after)).isEqualTo(beforeIds);
            for (final String id : beforeIds) {
                Assertions.assertThat(after.get(id)).as("[" + id + "] keeps its region across the round trip; before"
                        + describe(before) + " after" + describe(after)).isEqualTo(before.get(id));
            }
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * All five regions pass through the generic composer too: the outer north/south strips and the west/centre/east row
     * are a value of the region set, never of the order the views arrived in. The bounds are compared to the same
     * centre-first baseline and must stay usable.
     */
    @Test
    public void allFiveRegionsIgnoreTheOpeningOrderToo() throws Exception {
        final Map<String, RegionBounds> baseline = arrange(placed("center", WorkingAreaLocation.Center),
                placed("north", WorkingAreaLocation.North), placed("south", WorkingAreaLocation.South),
                placed("west", WorkingAreaLocation.West), placed("east", WorkingAreaLocation.East));
        Assertions.assertThat(smallestWidth(baseline)).as("no region starved horizontally" + describe(baseline))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
        Assertions.assertThat(smallestHeight(baseline)).as("no region starved vertically" + describe(baseline))
                .isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
        final Map<String, RegionBounds> reversed = arrange(placed("east", WorkingAreaLocation.East),
                placed("west", WorkingAreaLocation.West), placed("south", WorkingAreaLocation.South),
                placed("north", WorkingAreaLocation.North), placed("center", WorkingAreaLocation.Center));
        Assertions.assertThat(reversed.keySet()).as("same five regions present" + describe(reversed))
                .isEqualTo(baseline.keySet());
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(reversed.get(id)).as("[" + id + "] equals the baseline whatever the order;"
                    + " baseline" + describe(baseline) + " reversed" + describe(reversed))
                    .isEqualTo(baseline.get(id));
        }
    }

    /**
     * A working area holding a view outside the region contract (here a dockable placed with no region, as a plain
     * {@code showView(view)} does) is left exactly as the framework placed it: {@code compose} refuses and deploys
     * nothing, rather than dropping that view from the tree.
     */
    @Test
    public void aWorkingAreaWithANonRegionViewIsLeftUntouched() throws Exception {
        show(List.of(placed("chart", WorkingAreaLocation.Center)));
        EventDispatchThreadUtil.invokeAndWait(() -> {
            final JPanel panel = new JPanel();
            panel.setName("loose");
            final JScrollPane content = new JScrollPane(panel);
            contents.put("loose", content);
            final ContentPaneDockable loose = new ContentPaneDockable("loose", null, "loose", content, null);
            dockables.add(loose);
            workingArea.add(loose);
            loose.setLocationsAsideFocused();
            loose.setVisible(true);
        });
        final Map<String, RegionBounds> beforeAttempt = measure();
        final boolean composed = EventDispatchThreadUtil.invokeAndWait(() -> WorkingAreaRegionLayout.compose(workingArea));
        final Map<String, RegionBounds> afterAttempt = measure();
        //the preservation assertions run BEFORE the refusal verdict so a mutant that drops the guard is caught on
        //the thing it broke (the loose view would vanish), not only on the returned flag
        Assertions.assertThat(afterAttempt.keySet()).as("the loose view is still on the station"
                + describe(afterAttempt)).containsExactlyInAnyOrder("chart", "loose");
        for (final String id : beforeAttempt.keySet()) {
            Assertions.assertThat(afterAttempt.get(id)).as("[" + id + "] is untouched by the refused compose;"
                    + " before" + describe(beforeAttempt) + " after" + describe(afterAttempt))
                    .isEqualTo(beforeAttempt.get(id));
        }
        Assertions.assertThat(composed).as("a view outside the region contract refuses composition").isFalse();
    }

    private ContentPaneDockable dockable(final String id) {
        for (final SingleCDockable candidate : dockables) {
            if (candidate.getUniqueId().equals(id)) {
                return (ContentPaneDockable) candidate;
            }
        }
        throw new AssertionError("No dockable [" + id + "] on the fixture");
    }

    /** Adds ONE dockable to the station and composes, the production arrival path, without clearing what stands. */
    private ContentPaneDockable showAdditional(final Placement placement) throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(() -> {
            final JPanel panel = new JPanel();
            panel.setName(placement.id);
            final JScrollPane content = new JScrollPane(panel);
            contents.put(placement.id, content);
            final ContentPaneDockable dockable = new ContentPaneDockable(placement.id, null, placement.id, content,
                    placement.region);
            dockables.add(dockable);
            workingArea.add(dockable);
            placement.region.setLocation(dockable, workingArea);
            dockable.setVisible(true);
            Assertions.assertThat(WorkingAreaRegionLayout.compose(workingArea)).isTrue();
            return dockable;
        });
    }

    private static void assertNode(final SplitDockStation station, final long nodeId, final Orientation orientation,
            final double divider) {
        final Node node = DockingTestMeasurements.nodeById(station, nodeId);
        Assertions.assertThat(node).as("split node [" + nodeId + "] exists").isNotNull();
        Assertions.assertThat(node.getOrientation()).as("split node [" + nodeId + "] orientation")
                .isEqualTo(orientation);
        Assertions.assertThat(Doubles.abs(node.getDivider() - divider)).as("split node [" + nodeId + "] divider="
                + node.getDivider() + " expected=" + divider).isLessThan(0.02);
    }

    private static void assertRatio(final double actual, final double expected, final String message) {
        Assertions.assertThat(Doubles.abs(actual - expected) <= 0.03).as(message + " actual ratio=" + actual
                + " expected=" + expected).isTrue();
    }

    /**
     * One subset of the BorderLayout regions at a time: every branch of {@link WorkingAreaRegionLayout}'s tree builder
     * (strips with and without the row, three columns, two columns without a centre, a single region) is measured for
     * position, usable bounds, the exact node ids/orientations and the RATIO defaults - not passed by an equality of
     * two arbitrary orders.
     */
    private void assertSubsetLayout(final WorkingAreaLocation... regions) throws Exception {
        final List<Placement> placements = new ArrayList<>();
        for (final WorkingAreaLocation region : regions) {
            placements.add(placed(region.name(), region));
        }
        final Map<String, RegionBounds> bounds = arrange(placements.toArray(new Placement[0]));
        Assertions.assertThat(bounds).as("one bound per region in " + Arrays.asList(regions))
                .hasSize(regions.length);
        assertUsableBounds(bounds);
        final SplitDockStation station = (SplitDockStation) workingArea.getStation();
        final int[] stationSize = DockingTestMeasurements.stationSize(station);
        final int stationW = stationSize[0];
        final int stationH = stationSize[1];
        Assertions.assertThat(stationW).as("station width measured").isPositive();
        Assertions.assertThat(stationH).as("station height measured").isPositive();
        Assertions.assertThat(DockingTestMeasurements.leafGroups(station)).as("leaves for " + Arrays.asList(regions))
                .hasSize(regions.length);
        assertRowAlignmentAndPositions(bounds);
        assertSubsetWidths(bounds, stationW);
        assertSubsetHeights(bounds, stationH);
        assertSubsetNodes(station, bounds);
    }

    private static void assertUsableBounds(final Map<String, RegionBounds> bounds) {
        for (final RegionBounds measured : bounds.values()) {
            Assertions.assertThat(measured.width).as("usable width " + measured)
                    .isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
            Assertions.assertThat(measured.height).as("usable height " + measured)
                    .isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
        }
    }

    private static RegionBounds rowAnchor(final Map<String, RegionBounds> bounds) {
        for (final String region : new String[] { "West", "Center", "East" }) {
            final RegionBounds candidate = bounds.get(region);
            if (candidate != null) {
                return candidate;
            }
        }
        return null;
    }

    private static void assertRowAlignmentAndPositions(final Map<String, RegionBounds> bounds) {
        final RegionBounds anchor = rowAnchor(bounds);
        if (anchor == null) {
            return;
        }
        for (final String region : new String[] { "West", "Center", "East" }) {
            final RegionBounds candidate = bounds.get(region);
            if (candidate != null) {
                Assertions.assertThat(candidate.y).as("row members share one top edge " + candidate + " vs " + anchor)
                        .isCloseTo(anchor.y, org.assertj.core.api.Assertions.within(1));
                Assertions.assertThat(candidate.height).as("row members share one height " + candidate + " vs " + anchor)
                        .isCloseTo(anchor.height, org.assertj.core.api.Assertions.within(1));
            }
        }
        final RegionBounds west = bounds.get("West");
        final RegionBounds center = bounds.get("Center");
        final RegionBounds east = bounds.get("East");
        if (west != null && center != null) {
            Assertions.assertThat(west.x).as("west is left of centre").isLessThan(center.x);
        }
        if (center != null && east != null) {
            Assertions.assertThat(center.x).as("centre is left of east").isLessThan(east.x);
        }
        if (west != null && east != null) {
            Assertions.assertThat(west.x).as("west is left of east").isLessThan(east.x);
        }
    }

    private static void assertSubsetWidths(final Map<String, RegionBounds> bounds, final int stationW) {
        final RegionBounds west = bounds.get("West");
        final RegionBounds center = bounds.get("Center");
        final RegionBounds east = bounds.get("East");
        final RegionBounds north = bounds.get("North");
        final RegionBounds south = bounds.get("South");
        if (north != null) {
            Assertions.assertThat(north.width).as("north spans the full width")
                    .isGreaterThanOrEqualTo(stationW - 16);
        }
        if (south != null) {
            Assertions.assertThat(south.width).as("south spans the full width")
                    .isGreaterThanOrEqualTo(stationW - 16);
        }
        if (center != null) {
            final double westShare = west == null ? 0.0 : WorkingAreaLocation.RATIO_WEST;
            final double eastShare = east == null ? 0.0 : WorkingAreaLocation.RATIO_EAST;
            assertRatio(center.boxWidth() / (double) stationW, 1.0 - westShare - eastShare, "centre width share");
            if (west != null) {
                assertRatio(west.boxWidth() / (double) stationW, WorkingAreaLocation.RATIO_WEST, "west width share");
            }
            if (east != null) {
                assertRatio(east.boxWidth() / (double) stationW, WorkingAreaLocation.RATIO_EAST, "east width share");
            }
        } else if (west != null && east != null) {
            final double total = WorkingAreaLocation.RATIO_WEST + WorkingAreaLocation.RATIO_EAST;
            assertRatio(west.boxWidth() / (double) stationW, WorkingAreaLocation.RATIO_WEST / total,
                    "west width share without centre");
            assertRatio(east.boxWidth() / (double) stationW, WorkingAreaLocation.RATIO_EAST / total,
                    "east width share without centre");
        }
        if (rowAnchor(bounds) == null && bounds.size() == 1) {
            final RegionBounds single = bounds.values().iterator().next();
            Assertions.assertThat(single.boxWidth()).as("single region fills the width")
                    .isGreaterThanOrEqualTo(stationW - 16);
        }
    }

    private static void assertSubsetHeights(final Map<String, RegionBounds> bounds, final int stationH) {
        final RegionBounds anchor = rowAnchor(bounds);
        final RegionBounds north = bounds.get("North");
        final RegionBounds south = bounds.get("South");
        if (anchor != null) {
            if (north != null) {
                Assertions.assertThat(north.y).as("north is above the row").isLessThan(anchor.y);
                assertRatio(north.boxHeight() / (double) stationH, WorkingAreaLocation.RATIO_NORTH,
                        "north height share");
            }
            if (south != null) {
                Assertions.assertThat(south.y).as("south is below the row").isGreaterThan(anchor.y);
                assertRatio(south.boxHeight() / (double) stationH, WorkingAreaLocation.RATIO_SOUTH,
                        "south height share");
            }
            final double northShare = north == null ? 0.0 : WorkingAreaLocation.RATIO_NORTH;
            final double southShare = south == null ? 0.0 : WorkingAreaLocation.RATIO_SOUTH;
            assertRatio(anchor.boxHeight() / (double) stationH, 1.0 - northShare - southShare, "row height share");
        } else if (north != null && south != null) {
            Assertions.assertThat(north.y).as("north is above south").isLessThan(south.y);
            final double total = WorkingAreaLocation.RATIO_NORTH + WorkingAreaLocation.RATIO_SOUTH;
            assertRatio(north.boxHeight() / (double) stationH, WorkingAreaLocation.RATIO_NORTH / total,
                    "north height share without row");
            assertRatio(south.boxHeight() / (double) stationH, WorkingAreaLocation.RATIO_SOUTH / total,
                    "south height share without row");
        } else {
            final RegionBounds single = bounds.values().iterator().next();
            Assertions.assertThat(single.boxHeight()).as("single region fills the height")
                    .isGreaterThanOrEqualTo(stationH - 16);
        }
    }

    private static void assertSubsetNodes(final SplitDockStation station, final Map<String, RegionBounds> bounds) {
        assertVerticalNodes(station, bounds);
        assertRowNodes(station, bounds);
        assertOnlyExpectedNodeIds(station, bounds);
    }

    private static void assertVerticalNodes(final SplitDockStation station, final Map<String, RegionBounds> bounds) {
        final boolean row = rowAnchor(bounds) != null;
        final boolean hasNorth = bounds.containsKey("North");
        final boolean hasSouth = bounds.containsKey("South");
        if (row) {
            if (hasNorth && hasSouth) {
                assertNode(station, WorkingAreaLocation.NODE_NORTH, Orientation.VERTICAL,
                        WorkingAreaLocation.RATIO_NORTH);
                assertNode(station, WorkingAreaLocation.NODE_SOUTH, Orientation.VERTICAL,
                        (1.0 - WorkingAreaLocation.RATIO_NORTH - WorkingAreaLocation.RATIO_SOUTH)
                                / (1.0 - WorkingAreaLocation.RATIO_NORTH));
            } else if (hasNorth) {
                assertNode(station, WorkingAreaLocation.NODE_NORTH, Orientation.VERTICAL,
                        WorkingAreaLocation.RATIO_NORTH);
            } else if (hasSouth) {
                assertNode(station, WorkingAreaLocation.NODE_SOUTH, Orientation.VERTICAL,
                        1.0 - WorkingAreaLocation.RATIO_SOUTH);
            }
        } else if (hasNorth && hasSouth) {
            assertNode(station, WorkingAreaLocation.NODE_NORTH, Orientation.VERTICAL,
                    WorkingAreaLocation.RATIO_NORTH
                            / (WorkingAreaLocation.RATIO_NORTH + WorkingAreaLocation.RATIO_SOUTH));
        }
    }

    private static void assertRowNodes(final SplitDockStation station, final Map<String, RegionBounds> bounds) {
        final boolean hasWest = bounds.containsKey("West");
        final boolean hasCenter = bounds.containsKey("Center");
        final boolean hasEast = bounds.containsKey("East");
        if (hasCenter && hasWest && hasEast) {
            assertNode(station, WorkingAreaLocation.NODE_WEST, Orientation.HORIZONTAL,
                    WorkingAreaLocation.RATIO_WEST);
            assertNode(station, WorkingAreaLocation.NODE_EAST, Orientation.HORIZONTAL,
                    (1.0 - WorkingAreaLocation.RATIO_WEST - WorkingAreaLocation.RATIO_EAST)
                            / (1.0 - WorkingAreaLocation.RATIO_WEST));
        } else if (hasCenter && hasEast) {
            assertNode(station, WorkingAreaLocation.NODE_EAST, Orientation.HORIZONTAL,
                    1.0 - WorkingAreaLocation.RATIO_EAST);
        } else if (hasCenter && hasWest) {
            assertNode(station, WorkingAreaLocation.NODE_WEST, Orientation.HORIZONTAL,
                    WorkingAreaLocation.RATIO_WEST);
        } else if (hasWest && hasEast) {
            assertNode(station, WorkingAreaLocation.NODE_WEST, Orientation.HORIZONTAL,
                    WorkingAreaLocation.RATIO_WEST
                            / (WorkingAreaLocation.RATIO_WEST + WorkingAreaLocation.RATIO_EAST));
        }
    }

    private static void assertOnlyExpectedNodeIds(final SplitDockStation station,
            final Map<String, RegionBounds> bounds) {
        final List<Long> actualIds = new ArrayList<>(DockingTestMeasurements.nodeDividers(station).keySet());
        Collections.sort(actualIds);
        final List<Long> expectedIds = new ArrayList<>();
        final boolean row = rowAnchor(bounds) != null;
        final boolean hasNorth = bounds.containsKey("North");
        final boolean hasSouth = bounds.containsKey("South");
        final boolean hasWest = bounds.containsKey("West");
        final boolean hasCenter = bounds.containsKey("Center");
        final boolean hasEast = bounds.containsKey("East");
        if (row) {
            if (hasNorth) {
                expectedIds.add(WorkingAreaLocation.NODE_NORTH);
            }
            if (hasSouth) {
                expectedIds.add(WorkingAreaLocation.NODE_SOUTH);
            }
            if (hasCenter && hasWest && hasEast) {
                expectedIds.add(WorkingAreaLocation.NODE_WEST);
                expectedIds.add(WorkingAreaLocation.NODE_EAST);
            } else if (hasCenter && hasEast) {
                expectedIds.add(WorkingAreaLocation.NODE_EAST);
            } else if (hasCenter && hasWest) {
                expectedIds.add(WorkingAreaLocation.NODE_WEST);
            } else if (hasWest && hasEast) {
                expectedIds.add(WorkingAreaLocation.NODE_WEST);
            }
        } else if (hasNorth && hasSouth) {
            expectedIds.add(WorkingAreaLocation.NODE_NORTH);
        }
        Collections.sort(expectedIds);
        Assertions.assertThat(actualIds).as("split node ids for " + bounds.keySet()).isEqualTo(expectedIds);
    }

    @Test
    public void everyRegionSubsetFollowsTheBorderLayoutConstants() throws Exception {
        final List<WorkingAreaLocation[]> subsets = Arrays.asList(
                new WorkingAreaLocation[] { WorkingAreaLocation.Center },
                new WorkingAreaLocation[] { WorkingAreaLocation.West, WorkingAreaLocation.Center },
                new WorkingAreaLocation[] { WorkingAreaLocation.Center, WorkingAreaLocation.East },
                new WorkingAreaLocation[] { WorkingAreaLocation.West, WorkingAreaLocation.Center,
                        WorkingAreaLocation.East },
                new WorkingAreaLocation[] { WorkingAreaLocation.West, WorkingAreaLocation.East },
                new WorkingAreaLocation[] { WorkingAreaLocation.North, WorkingAreaLocation.Center },
                new WorkingAreaLocation[] { WorkingAreaLocation.Center, WorkingAreaLocation.South },
                new WorkingAreaLocation[] { WorkingAreaLocation.North, WorkingAreaLocation.Center,
                        WorkingAreaLocation.South },
                new WorkingAreaLocation[] { WorkingAreaLocation.North, WorkingAreaLocation.South },
                new WorkingAreaLocation[] { WorkingAreaLocation.North },
                new WorkingAreaLocation[] { WorkingAreaLocation.West },
                new WorkingAreaLocation[] { WorkingAreaLocation.East },
                new WorkingAreaLocation[] { WorkingAreaLocation.South });
        for (final WorkingAreaLocation[] subset : subsets) {
            assertSubsetLayout(subset);
        }
    }

    /**
     * A user who drags the divider and then opens another region view must keep the moved ratio: the composer reads
     * the divider currently in effect from the canonical split node before replacing the station tree.
     */
    @Test
    public void aUserMovedDividerSurvivesTheNextComposition() throws Exception {
        show(Arrays.asList(placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East), placed("POI", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South),
                placed("TradeAlerts", WorkingAreaLocation.South)));
        final Map<String, RegionBounds> baseline = measure();
        final SplitDockStation station = (SplitDockStation) workingArea.getStation();
        EventDispatchThreadUtil.invokeAndWait(() -> {
            final Node eastSplit = DockingTestMeasurements.nodeById(station, WorkingAreaLocation.NODE_EAST);
            Assertions.assertThat(eastSplit).as("canonical east split exists").isNotNull();
            eastSplit.setDivider(0.55);
            station.updateBounds();
        });
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        final Map<String, RegionBounds> moved = measure();
        Assertions.assertThat(moved.get("chart").width).as("the moved divider narrowed the centre column"
                + describe(moved)).isLessThan(baseline.get("chart").width);
        Assertions.assertThat(moved.get("POI-Orders").width).as("and widened the east column" + describe(moved))
                .isGreaterThan(baseline.get("POI-Orders").width);

        showAdditional(placed("lateEast", WorkingAreaLocation.East));
        final Map<String, RegionBounds> after = measure();
        Assertions.assertThat(after.get("chart").width).as("the centre keeps the moved width after composition"
                + describe(after)).isCloseTo(moved.get("chart").width, org.assertj.core.api.Assertions.within(4));
        Assertions.assertThat(after.get("POI-Orders").width).as("the east keeps the moved width after composition"
                + describe(after)).isCloseTo(moved.get("POI-Orders").width, org.assertj.core.api.Assertions.within(4));
        final Node eastSplit = DockingTestMeasurements.nodeById(station, WorkingAreaLocation.NODE_EAST);
        Assertions.assertThat(eastSplit).as("east split persisted").isNotNull();
        Assertions.assertThat(Doubles.abs(eastSplit.getDivider() - 0.55)).as("the moved divider 0.55 survived, got "
                + eastSplit.getDivider()).isLessThan(0.02);
        Assertions.assertThat(DockingTestMeasurements.leafGroups(station)).as("lateEast joined the east leaf tabs")
                .contains(List.of("POI", "POI-Orders", "lateEast"));
    }

    /**
     * A composition must not switch every OTHER region back to its first sorted tab: each region leaf's current front
     * dockable (the nested station's selected tab) is preserved, not only the globally focused view.
     */
    @Test
    public void aCompositionKeepsEachRegionsSelectedTab() throws Exception {
        show(Arrays.asList(placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East), placed("POI", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South),
                placed("TradeAlerts", WorkingAreaLocation.South)));
        final ContentPaneDockable tradeAlerts = dockable("TradeAlerts");
        final ContentPaneDockable positionManager = dockable("PositionManager");
        final SplitDockStation station = (SplitDockStation) workingArea.getStation();
        EventDispatchThreadUtil.invokeAndWait(() -> {
            Assertions.assertThat(DockingTestMeasurements.selectTab(station, positionManager.intern(),
                    tradeAlerts.intern())).as("selected TradeAlerts as the south leaf's tab").isTrue();
            Assertions.assertThat(DockingTestMeasurements.frontDockableId(station, tradeAlerts.intern())).isEqualTo(
                    "TradeAlerts");
        });
        //any later region arrival triggers a composition; the south leaf's selected tab must stay TradeAlerts, not
        //jump back to PositionManager - the first id-sorted tab, which is what reporting no selection would pick
        showAdditional(placed("lateEastTab", WorkingAreaLocation.East));
        Assertions.assertThat(DockingTestMeasurements.frontDockableId(station, tradeAlerts.intern()))
                .as("south's selected tab survives the composition").isEqualTo("TradeAlerts");
    }

    /**
     * A minimized view lives in another station and stays there. It must not be collected as a region tree leaf by the
     * next composition (dropTree would drag it out of the minimize area and back into the working area).
     */
    @Test
    public void aMinimizedViewIsNotPulledBackIntoTheRegionTree() throws Exception {
        show(Arrays.asList(placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East), placed("POI", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South),
                placed("TradeAlerts", WorkingAreaLocation.South)));
        final ContentPaneDockable chart = dockable("chart");
        final SplitDockStation station = (SplitDockStation) workingArea.getStation();
        EventDispatchThreadUtil.invokeAndWait(() -> chart.setExtendedMode(ExtendedMode.MINIMIZED));
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        Assertions.assertThat(chart.getExtendedMode()).as("chart is minimized").isEqualTo(ExtendedMode.MINIMIZED);
        Assertions.assertThat(DockingTestMeasurements.leafContaining(station, chart.intern()))
                .as("a minimized view is not in the split tree").isNull();

        showAdditional(placed("lateSouthMin", WorkingAreaLocation.South));
        Assertions.assertThat(chart.getExtendedMode()).as("still minimized after the composition")
                .isEqualTo(ExtendedMode.MINIMIZED);
        Assertions.assertThat(DockingTestMeasurements.leafContaining(station, chart.intern()))
                .as("composition did not drag the minimized view back into the tree").isNull();
        Assertions.assertThat(DockingTestMeasurements.leafGroups(station)).as("south leaf holds every normalized view")
                .hasSize(2).contains(List.of("POI", "POI-Orders"),
                        List.of("PositionManager", "TradeAlerts", "lateSouthMin"));
    }

    /**
     * The other exclusion branch: a working area holding a dockable that is not a ContentPaneDockable is not ours to
     * compose, and must be left exactly as the framework placed it.
     */
    @Test
    public void aWorkingAreaWithAForeignDockableIsLeftUntouched() throws Exception {
        show(List.of(placed("chart", WorkingAreaLocation.Center)));
        final DefaultSingleCDockable foreign = EventDispatchThreadUtil.invokeAndWait(() -> {
            final DefaultSingleCDockable created = new DefaultSingleCDockable("foreign", null, "Foreign", new JPanel());
            workingArea.add(created);
            created.setLocation(new CWorkingAreaLocation(workingArea));
            created.setVisible(true);
            return created;
        });
        Assertions.assertThat(foreign.isVisible()).as("the foreign dockable is shown").isTrue();
        final Map<String, RegionBounds> beforeAttempt = measure();
        final boolean composed = EventDispatchThreadUtil.invokeAndWait(() -> WorkingAreaRegionLayout.compose(workingArea));
        Assertions.assertThat(composed).as("composition refuses an area with a foreign dockable").isFalse();
        Assertions.assertThat(foreign.isVisible()).as("the foreign dockable stays shown").isTrue();
        Assertions.assertThat(beforeAttempt.get("chart")).as("the region view is untouched")
                .isEqualTo(measure().get("chart"));
        EventDispatchThreadUtil.invokeAndWait(() -> control.removeDockable(foreign));
    }

}
