package de.invesdwin.context.client.swing.layout;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import javax.annotation.concurrent.NotThreadSafe;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.TestModel;
import de.invesdwin.context.client.swing.TestModelView;
import de.invesdwin.context.client.swing.TestRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.content.ContentPaneView;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.test.FrameFixtureStub;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.math.Doubles;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import jakarta.inject.Inject;

/**
 * The production path of the BorderLayout-like region contract: real views opened through
 * {@code ContentPane.showView} with no placeholder standing in for them. The arrival sequence is dynamic
 * since strategy initialisation stopped blocking, so the arrangement must be a value of the set of regions and views -
 * never of the order they happened to arrive in.
 * <p>
 * These cells drive the same code the application drives ({@code ContentPaneView.addView} ->
 * {@code WorkingAreaRegionLayout.compose}) on the fixture's frame, and assert the absolute row/strip structure: the
 * centre and east columns share one row and the south strip spans the full width under both. A comparison of two orders
 * for equality is not enough (two equally collapsed orders passed that once), so the shared baseline is asserted
 * structurally before any permutation is compared to it.
 */
@NotThreadSafe
public class RegionLayoutOrderIndependenceTest extends ATest {

    private static final List<String> IDS = List.of("chart", "orderDetails", "strategyDetails", "positionManager",
            "alerts");
    private static final List<WorkingAreaLocation> REGIONS = List.of(WorkingAreaLocation.Center, WorkingAreaLocation.East,
            WorkingAreaLocation.East, WorkingAreaLocation.South, WorkingAreaLocation.South);
    private static final int MIN_USABLE_REGION_WIDTH_PX = 200;
    private static final int MIN_USABLE_REGION_HEIGHT_PX = 100;

    @Inject
    private ContentPane contentPane;
    @Inject
    private ContentPaneView contentPaneView;
    @Inject
    private FrameFixtureStub frameFixtureStub;

    @Override
    public void setUpContext(final ITestContextSetup ctx) throws Exception {
        super.setUpContext(ctx);
        ctx.activateBean(TestRichApplication.class);
    }

    @NotThreadSafe
    private static final class IdKeepingTestModelView extends TestModelView {

        private final String id;

        private IdKeepingTestModelView(final String id) {
            super(new TestModel(id));
            this.id = id;
        }

        @Override
        public String getId() {
            return id;
        }

    }

    private PersistentLayoutManager layoutManager() {
        return GuiService.get().getPersistentLayoutManager();
    }

    /**
     * Every cell starts from an empty station with the programmed regions owning the arrangement, even if an earlier
     * cell in this class restored a saved layout and so handed ownership to the file.
     */
    private void startFromAnEmptyStation() throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            contentPaneView.setProgrammedRegionLayout(true);
            contentPane.reset();
            contentPane.reapplyRegions();
        });
    }

    private void open(final List<Integer> order) throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            for (final int index : order) {
                contentPane.showView(new IdKeepingTestModelView(IDS.get(index)), REGIONS.get(index), false);
            }
        });
    }

    private void assertNoPlaceholders() throws Exception {
        for (final String id : IDS) {
            final boolean[] slotOpen = new boolean[1];
            EventDispatchThreadUtil.invokeAndWait(() -> {
                slotOpen[0] = contentPane.findView(id) instanceof PlaceholderView;
            });
            Assertions.assertThat(Boolean.valueOf(slotOpen[0])).as("[" + id + "] is not standing as a placeholder")
                    .isFalse();
        }
    }

    private Map<String, String> sizesOf(final String... ids) throws Exception {
        final AView<?, ?>[] views = new AView<?, ?>[ids.length];
        for (int i = 0; i < ids.length; i++) {
            views[i] = contentPane.findView(ids[i]);
            Assertions.assertThat(views[i]).as("[" + ids[i] + "] is open on the frame").isNotNull();
        }
        return DockingTestMeasurements.sizesOf(views);
    }

    private static int[] size(final Map<String, String> sizes, final String id) {
        final String value = sizes.get(id);
        Assertions.assertThat(value).as("[" + id + "] has a measured size" + DockingTestMeasurements.describe(sizes))
                .isNotNull();
        return DockingTestMeasurements.parse(value);
    }

    private static long areaOf(final Map<String, String> sizes, final String id) {
        final int[] measured = size(sizes, id);
        return (long) measured[0] * measured[1];
    }

    /**
     * The station tree's tab census: the same three leaves as the reference layout, each holding its region's views as
     * TABS (equal widths/heights alone cannot tell tabs from two equal sibling leaves).
     */
    private void assertCanonicalLeaves() throws Exception {
        final java.util.List<java.util.List<String>> groups = DockingTestMeasurements
                .leafGroups(contentPaneView.getWorkingArea().getStation());
        Assertions.assertThat(groups).as("three region leaves, each region's views tabbed together")
                .isEqualTo(List.of(List.of("alerts", "positionManager"), List.of("chart"),
                        List.of("orderDetails", "strategyDetails")));
    }

    /**
     * The BorderLayout row/strip contract asserted ABSOLUTELY: centre beside the east column in one row, the south strip
     * spanning the full width below them. Size relations plus the module's usable minimums are asserted, so the cell
     * does not encode one window manager's decoration sizes, while a collapsed arrangement (centre full width, sides
     * 0 px tall) fails on the height and width relations immediately.
     */
    private static void assertBorderLayoutRowAndStrip(final Map<String, String> sizes) {
        assertBorderLayoutRowAndStrip(sizes, 1);
    }

    private static void assertBorderLayoutRowAndStrip(final Map<String, String> sizes, final int rowHeightTolerancePx) {
        Assertions.assertThat(sizes).as("five region views measured" + DockingTestMeasurements.describe(sizes))
                .hasSize(5);
        final int[] centre = size(sizes, "chart");
        final int[] orderDetails = size(sizes, "orderDetails");
        final int[] strategyDetails = size(sizes, "strategyDetails");
        final int[] positionManager = size(sizes, "positionManager");
        final int[] alerts = size(sizes, "alerts");
        Assertions.assertThat(orderDetails).as("both east views share the east leaf"
                + DockingTestMeasurements.describe(sizes)).isEqualTo(strategyDetails);
        Assertions.assertThat(positionManager).as("both south views share the south strip"
                + DockingTestMeasurements.describe(sizes)).isEqualTo(alerts);
        Assertions.assertThat(centre[1]).as("centre and east share one row, so they are equally tall"
                + DockingTestMeasurements.describe(sizes))
                .isCloseTo(orderDetails[1], org.assertj.core.api.Assertions.within(rowHeightTolerancePx));
        Assertions.assertThat(positionManager[0]).as("the south strip spans the whole row width"
                + DockingTestMeasurements.describe(sizes)).isGreaterThan(centre[0] + orderDetails[0]);
        Assertions.assertThat(centre[0]).as("the centre column is wider than the east column"
                + DockingTestMeasurements.describe(sizes)).isGreaterThan(orderDetails[0]);
        Assertions.assertThat(positionManager[1]).as("the south strip is shorter than the row above it"
                + DockingTestMeasurements.describe(sizes)).isLessThan(centre[1]);
        for (final int[] measured : new int[][] { centre, orderDetails, strategyDetails, positionManager, alerts }) {
            Assertions.assertThat(measured[0]).as("every region keeps usable width in "
                    + DockingTestMeasurements.describe(sizes)).isGreaterThanOrEqualTo(MIN_USABLE_REGION_WIDTH_PX);
            Assertions.assertThat(measured[1]).as("every region keeps usable height in "
                    + DockingTestMeasurements.describe(sizes)).isGreaterThanOrEqualTo(MIN_USABLE_REGION_HEIGHT_PX);
        }
    }

    @Test
    public void viewsOpenedWithoutPlaceholdersGetTheSameBorderLayoutWhateverOrderTheyOpenIn() throws Exception {
        startFromAnEmptyStation();
        open(List.of(0, 1, 2, 3, 4));
        assertNoPlaceholders();
        final Map<String, String> baseline = sizesOf(IDS.toArray(new String[0]));
        assertBorderLayoutRowAndStrip(baseline);
        assertCanonicalLeaves();
        final List<List<Integer>> orders = List.of(
                //views-first: the order that collapsed the layout when the sides were asked before any centre existed
                List.of(3, 4, 1, 2, 0),
                //fully reversed
                List.of(4, 3, 2, 1, 0),
                //interleaved - centre in the middle, a side last
                List.of(1, 3, 0, 4, 2));
        int orderIndex = 0;
        for (final List<Integer> order : orders) {
            orderIndex++;
            startFromAnEmptyStation();
            open(order);
            assertNoPlaceholders();
            final Map<String, String> measured = sizesOf(IDS.toArray(new String[0]));
            assertBorderLayoutRowAndStrip(measured);
            assertCanonicalLeaves();
            for (final String id : IDS) {
                Assertions.assertThat(size(measured, id)).as("[" + id + "] in order " + orderIndex
                        + " equals the centre-first baseline; baseline" + DockingTestMeasurements.describe(baseline)
                        + " order " + orderIndex + DockingTestMeasurements.describe(measured))
                        .isEqualTo(size(baseline, id));
            }
        }
    }

    /**
     * A restored file is the user's arrangement; the programmed regions must not be re-composed over it by a later
     * region-addressed view. {@code resetLayout} is the explicit way back, and hands ownership to the regions again.
     */
    @Test
    public void restoringALayoutHandsOwnershipToTheFileAndResetHandsItBackToTheRegions() throws Exception {
        startFromAnEmptyStation();
        open(List.of(0, 1, 2, 3, 4));
        final File layoutFile = File.createTempFile("region-layout-ownership", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().saveLayout(layoutFile)).as("saved the opened arrangement").isTrue();
            });
            Assertions.assertThat(layoutFile.length()).as("the saved layout has content").isPositive();

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().restoreLayout(layoutFile)).as("restored the saved arrangement")
                        .isTrue();
            });
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("a restored layout owns the arrangement;"
                    + " arrivals must not re-compose the programmed regions over it").isFalse();

            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout(layoutFile));
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("Reset Layout returns ownership to the"
                    + " programmed regions").isTrue();
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * A restored arrangement owns the frame. A region-addressed view opened AFTER the restore (a fresh view, not a slot
     * the file named) must not trigger the programmatic composer over the saved tree: every restored placeholder still
     * carries the region metadata it was created under, so a composition here would group them all as centre tabs and
     * wipe the saved row/strip. The cell measures the saved arrangement before and after the late arrival and demands
     * it stay the same BorderLayout.
     */
    @Test
    public void aNewRegionViewInARestoredSessionDoesNotFlattenTheSavedArrangement() throws Exception {
        startFromAnEmptyStation();
        open(List.of(0, 1, 2, 3, 4));
        final File layoutFile = File.createTempFile("region-layout-late-arrival", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().saveLayout(layoutFile)).as("saved the opened arrangement").isTrue();
            });
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().restoreLayout(layoutFile)).as("restored the saved arrangement")
                        .isTrue();
            });
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("the file owns the arrangement")
                    .isFalse();
            final Map<String, String> before = sizesOf(IDS.toArray(new String[0]));
            assertBorderLayoutRowAndStrip(before);

            final AView<?, ?> lateView = EventDispatchThreadUtil.invokeAndWait(
                    (Callable<AView<?, ?>>) () -> contentPane.showView(new IdKeepingTestModelView("lateView"),
                            WorkingAreaLocation.East, false));
            Assertions.assertThat(lateView).as("showView returns the opened view").isNotNull();
            Assertions.assertThat(contentPane.findView("lateView")).as("the late view stays open on the frame")
                    .isSameAs(lateView);
            Assertions.assertThat(lateView.getDockable()).as("the late view has its dockable").isNotNull();
            Assertions.assertThat(DockingTestMeasurements.sizesOf(lateView).get("lateView")).as("late view measured")
                    .isNotBlank();

            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("still the file's arrangement")
                    .isFalse();
            final Map<String, String> after = sizesOf(IDS.toArray(new String[0]));
            //the raw framework ask into the restored tree nudges the row divider by a few pixels; structure and areas
            //are the claim this cell pins (a composer run would regroup every restored centre slot and wipe them)
            assertBorderLayoutRowAndStrip(after, 5);
            final java.util.List<java.util.List<String>> afterGroups = DockingTestMeasurements
                    .leafGroups(contentPaneView.getWorkingArea().getStation());
            Assertions.assertThat(afterGroups).as("the late East view joined the East leaf as a third tab")
                    .contains(List.of("lateView", "orderDetails", "strategyDetails"));
            for (final String id : IDS) {
                Assertions.assertThat(areaOf(after, id)).as("[" + id + "] keeps its saved area when the late view opens;"
                        + " before" + DockingTestMeasurements.describe(before) + " after"
                        + DockingTestMeasurements.describe(after))
                        .isCloseTo(areaOf(before, id), org.assertj.core.api.Assertions.within(40_000L));
            }
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * A second centre chart arriving in a restored session (the coordinator opens additional charts beside the first
     * one) must tab into the saved centre leaf instead of splitting it: the centre leaf carries no stable region id in
     * the saved tree, so the raw ask would open the late chart below the existing one.
     */
    @Test
    public void aLateCentreViewInARestoredSessionJoinsItsCentreLeafAsATab() throws Exception {
        startFromAnEmptyStation();
        open(List.of(0, 1, 2, 3, 4));
        final File layoutFile = File.createTempFile("region-layout-late-centre", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().saveLayout(layoutFile)).as("saved the opened arrangement").isTrue();
            });
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().restoreLayout(layoutFile)).as("restored the saved arrangement")
                        .isTrue();
            });
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("the file owns the arrangement")
                    .isFalse();
            final List<List<String>> before = DockingTestMeasurements
                    .leafGroups(contentPaneView.getWorkingArea().getStation());
            Assertions.assertThat(before).as("restored centre/east/south leaves").hasSize(3)
                    .contains(List.of("alerts", "positionManager"), List.of("chart"),
                            List.of("orderDetails", "strategyDetails"));

            final AView<?, ?> lateChart = EventDispatchThreadUtil.invokeAndWait(
                    (Callable<AView<?, ?>>) () -> contentPane.showView(new IdKeepingTestModelView("lateChart"),
                            WorkingAreaLocation.Center, false));
            Assertions.assertThat(lateChart).as("the late centre chart opened").isNotNull();
            Assertions.assertThat(contentPane.findView("lateChart")).as("still open on the frame").isSameAs(lateChart);
            Assertions.assertThat(DockingTestMeasurements.sizesOf(lateChart).get("lateChart")).as("late chart measured")
                    .isNotBlank();
            final List<List<String>> after = DockingTestMeasurements
                    .leafGroups(contentPaneView.getWorkingArea().getStation());
            Assertions.assertThat(after).as("the late centre chart tabs with the saved centre chart").hasSize(3)
                    .contains(List.of("chart", "lateChart"), List.of("alerts", "positionManager"),
                            List.of("orderDetails", "strategyDetails"));
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("still the file's arrangement")
                    .isFalse();
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * Reset Layout with no saved file to delete still hands ownership back to the programmed regions, composed with
     * their fixed RATIO defaults: a user-moved divider is discarded (unlike a re-composition on arrival), the canonical
     * BorderLayout comes back, and a later region arrival keeps composing.
     */
    @Test
    public void resetLayoutRestoresTheDefaultRegionsAndALaterArrivalStillComposes() throws Exception {
        startFromAnEmptyStation();
        open(List.of(3, 4, 1, 2, 0));
        final Map<String, String> baseline = sizesOf(IDS.toArray(new String[0]));
        assertBorderLayoutRowAndStrip(baseline);
        assertCanonicalLeaves();
        final bibliothek.gui.dock.SplitDockStation station = contentPaneView.getWorkingArea().getStation();
        EventDispatchThreadUtil.invokeAndWait(() -> {
            final bibliothek.gui.dock.station.split.Node eastNode = DockingTestMeasurements.nodeById(station,
                    WorkingAreaLocation.NODE_EAST);
            Assertions.assertThat(eastNode).as("the canonical east split node exists").isNotNull();
            eastNode.setDivider(0.55);
            station.updateBounds();
        });
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        final Map<String, String> moved = sizesOf(IDS.toArray(new String[0]));
        Assertions.assertThat(size(moved, "chart")).as("the moved divider changed the row widths"
                + DockingTestMeasurements.describe(moved)).isNotEqualTo(size(baseline, "chart"));

        final File noFile = File.createTempFile("region-reset-no-file", ".xml");
        Files.deleteQuietly(noFile);
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout(noFile));
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("Reset returns ownership to the"
                    + " programmed regions").isTrue();
            final Map<String, String> reset = sizesOf(IDS.toArray(new String[0]));
            assertBorderLayoutRowAndStrip(reset);
            assertCanonicalLeaves();
            for (final String id : IDS) {
                Assertions.assertThat(size(reset, id)).as("[" + id + "] is back on its RATIO baseline after Reset;"
                        + " baseline" + DockingTestMeasurements.describe(baseline) + " reset"
                        + DockingTestMeasurements.describe(reset)).isEqualTo(size(baseline, id));
            }
            EventDispatchThreadUtil.invokeAndWait(
                    () -> contentPane.showView(new IdKeepingTestModelView("afterReset"), WorkingAreaLocation.East,
                            false));
            Assertions.assertThat(contentPane.findView("afterReset")).as("a region arrival after Reset opens")
                    .isNotNull();
            final Map<String, String> after = sizesOf(IDS.toArray(new String[0]));
            for (final String id : IDS) {
                Assertions.assertThat(size(after, id)).as("[" + id + "] still on the canonical baseline after the late"
                        + " arrival" + DockingTestMeasurements.describe(after)).isEqualTo(size(baseline, id));
            }
        } finally {
            Files.deleteQuietly(noFile);
        }
    }

    /**
     * A divider the user moved before opening the first view of a NEW region: the production addView path captures the
     * divider BEFORE its raw framework ask can touch the canonical tree, so composing afterwards keeps the moved ratio.
     * Only a capture taken while the station tree still matches the canonical shape can be trusted (a raw interim node
     * id names another arrangement) - a composer that captured after the raw ask would fall back to 0.7 and flatten.
     */
    @Test
    public void aUserMovedDividerSurvivesANewRegionArrivalThroughTheLandingPath() throws Exception {
        startFromAnEmptyStation();
        open(List.of(0, 1, 2, 3, 4));
        final Map<String, String> baseline = sizesOf(IDS.toArray(new String[0]));
        assertBorderLayoutRowAndStrip(baseline);
        final bibliothek.gui.dock.SplitDockStation station = contentPaneView.getWorkingArea().getStation();
        EventDispatchThreadUtil.invokeAndWait(() -> {
            final bibliothek.gui.dock.station.split.Node eastNode = DockingTestMeasurements.nodeById(station,
                    WorkingAreaLocation.NODE_EAST);
            Assertions.assertThat(eastNode).as("canonical east split exists").isNotNull();
            eastNode.setDivider(0.55);
            station.updateBounds();
        });
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        final Map<String, String> moved = sizesOf(IDS.toArray(new String[0]));
        Assertions.assertThat(size(moved, "chart")).as("the moved divider changed the row widths"
                + DockingTestMeasurements.describe(moved)).isNotEqualTo(size(baseline, "chart"));

        final AView<?, ?> lateNorth = EventDispatchThreadUtil.invokeAndWait(
                (Callable<AView<?, ?>>) () -> contentPane.showView(new IdKeepingTestModelView("lateNorth"),
                        WorkingAreaLocation.North, false));
        Assertions.assertThat(lateNorth).as("the new North view opened").isNotNull();
        Assertions.assertThat(contentPane.findView("lateNorth")).as("on the frame").isSameAs(lateNorth);
        final Map<String, String> after = sizesOf(IDS.toArray(new String[0]));
        Assertions.assertThat(size(after, "chart")[0]).as("the centre keeps the moved WIDTH after the new region"
                + " arrived; moved" + DockingTestMeasurements.describe(moved) + " after"
                + DockingTestMeasurements.describe(after)).isCloseTo(size(moved, "chart")[0],
                        org.assertj.core.api.Assertions.within(4));
        final Map<Long, Double> dividers = DockingTestMeasurements.nodeDividers(station);
        Assertions.assertThat(Doubles.abs(dividers.get(Long.valueOf(WorkingAreaLocation.NODE_EAST)).doubleValue() - 0.55))
                .as("NODE_EAST divider 0.55 survived the new-region arrival, got "
                        + dividers.get(Long.valueOf(WorkingAreaLocation.NODE_EAST))).isLessThan(0.02);
        Assertions.assertThat(DockingTestMeasurements.leafGroups(station)).as("four leaves after North opened")
                .hasSize(4).contains(List.of("lateNorth"));
    }

    /**
     * A layout file that survives the version and placeholder checks but whose framework structure makes readXML fail
     * throws an unchecked exception (Bibliothek's XException). Nothing was restored, so the ownership flag must not be
     * left false: a finally block restores it for every failure mode, not only IOException.
     */
    @Test
    public void aFailedRestoreLeavesTheProgrammedRegionsOwningTheLayout() throws Exception {
        startFromAnEmptyStation();
        open(List.of(0, 1, 2, 3, 4));
        final File layoutFile = File.createTempFile("region-layout-broken-structure", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> {
                Assertions.assertThat(layoutManager().saveLayout(layoutFile)).as("saved the opened arrangement").isTrue();
            });
            final String xml = Files.readFileToString(layoutFile);
            final String broken = xml.replace("<frontend>", "<brokenFrontend>").replace("</frontend>",
                    "</brokenFrontend>");
            Assertions.assertThat(broken).as("the file carries the required frontend element to break").isNotEqualTo(xml);
            java.nio.file.Files.write(layoutFile.toPath(), broken.getBytes(java.nio.charset.StandardCharsets.UTF_8));

            startFromAnEmptyStation();
            boolean refused = false;
            try {
                refused = !EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            } catch (final RuntimeException expected) {
                //a framework XException may also surface as an unchecked failure; either way nothing was restored
                refused = true;
            }
            Assertions.assertThat(refused).as("readXML failed on the broken structure").isTrue();
            assertNoPlaceholders();
            Assertions.assertThat(contentPaneView.isProgrammedRegionLayout()).as("a failed restore leaves the"
                    + " programmed regions owning the arrangement").isTrue();
            //prove a later region arrival still composes rather than running incremental asks
            final AView<?, ?> afterFailed = EventDispatchThreadUtil.invokeAndWait(
                    (Callable<AView<?, ?>>) () -> contentPane.showView(new IdKeepingTestModelView("afterFailed"),
                            WorkingAreaLocation.East, false));
            Assertions.assertThat(afterFailed).as("a region view still opens after the failed restore").isNotNull();
            Assertions.assertThat(DockingTestMeasurements.leafGroups(contentPaneView.getWorkingArea().getStation()))
                    .as("the area was composed by the programmed regions").hasSize(1)
                    .contains(List.of("afterFailed"));
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

}
