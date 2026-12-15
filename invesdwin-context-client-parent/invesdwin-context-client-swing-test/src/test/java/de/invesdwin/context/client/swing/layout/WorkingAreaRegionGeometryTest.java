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

import bibliothek.gui.dock.common.CControl;
import bibliothek.gui.dock.common.CGrid;
import bibliothek.gui.dock.common.CWorkingArea;
import bibliothek.gui.dock.common.SingleCDockable;
import de.invesdwin.context.client.swing.frame.content.ContentPaneDockable;
import de.invesdwin.context.client.swing.frame.content.CustomTheme;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.collections.Arrays;
import de.invesdwin.util.lang.Files;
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

        private final int width;
        private final int height;
        private final int tabStripWidth;
        private final int tabStripHeight;

        private RegionBounds(final int width, final int height, final int tabStripWidth, final int tabStripHeight) {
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
            return bounds.width == width && bounds.height == height;
        }

        @Override
        public int hashCode() {
            return width * 31 + height;
        }

        @Override
        public String toString() {
            return width + "x" + height + (tabStripWidth > 0 ? " tabs=" + tabStripWidth + "x" + tabStripHeight : "");
        }

    }

    private Map<String, RegionBounds> measure() throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(() -> {
            packAndValidate();
            final Map<String, RegionBounds> bounds = ILockCollectionFactory.getInstance(false).newLinkedMap();
            for (final SingleCDockable dockable : dockables) {
                final Component content = ((ContentPaneDockable) dockable).getComponent();
                final Component tabStrip = tabStripOf(content);
                bounds.put(dockable.getUniqueId(),
                        new RegionBounds(content.getWidth(), content.getHeight(),
                                tabStrip == null ? 0 : tabStrip.getWidth(), tabStrip == null ? 0 : tabStrip.getHeight()));
            }
            return bounds;
        });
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
                dockable.requestFocus();
            }
        });
        final Map<String, RegionBounds> bounds = measure();
        Assertions.assertThat(bounds.get("TradeAlerts")).as("both views of South in one leaf" + describe(bounds))
                .isEqualTo(bounds.get("PositionManager"));
    }

    @Test
    public void regionsDoNotDependOnTheOrderViewsOpenIn() throws Exception {
        //non-blocking strategy initialisation made this order dynamic; it must not change the arrangement
        final Map<String, RegionBounds> first = arrange(placed("PositionManager", WorkingAreaLocation.South),
                placed("POI-Orders", WorkingAreaLocation.East), placed("chart", WorkingAreaLocation.Center),
                placed("TradeAlerts", WorkingAreaLocation.South), placed("POI", WorkingAreaLocation.East));
        final Map<String, RegionBounds> second = arrange(placed("POI", WorkingAreaLocation.East),
                placed("TradeAlerts", WorkingAreaLocation.South), placed("chart", WorkingAreaLocation.Center),
                placed("POI-Orders", WorkingAreaLocation.East),
                placed("PositionManager", WorkingAreaLocation.South));
        final List<String> firstIds = new ArrayList<>(first.keySet());
        final List<String> secondIds = new ArrayList<>(second.keySet());
        firstIds.sort(String::compareTo);
        secondIds.sort(String::compareTo);
        Assertions.assertThat(secondIds).as("same regions present" + describe(second)).isEqualTo(firstIds);
        for (final String id : firstIds) {
            Assertions.assertThat(second.get(id)).as("[" + id + "] must not depend on the opening order; first"
                    + describe(first) + " second" + describe(second)).isEqualTo(first.get(id));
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

}
