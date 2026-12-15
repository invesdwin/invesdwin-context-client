package de.invesdwin.context.client.swing.layout;

import java.io.File;
import java.util.Map;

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
import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.test.FrameFixtureStub;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import jakarta.inject.Inject;

/**
 * The skeleton an early frame is shown with: one placeholder per view that has not arrived yet, each in the region that
 * view will open in, and a saved layout that never records the skeleton.
 * <p>
 * This is the first-start case. When a layout file exists, {@code restoreLayout} already gives every named dockable a
 * placeholder and keeps its slot open; when none exists, an early frame would otherwise be an empty grey area for the
 * whole of initialisation - which is what made the early-UI idea look wrong in the first place, since the frame with
 * nothing in it tells the user less than the splash screen did.
 * <p>
 * The binding rule is the id: {@link PlaceholderView#getDockableUniqueId()} is the view id, and a real view whose
 * {@code getId()} matches is adopted into the placeholder's place by {@code AView.replaceView}. A view that declares no
 * id gets a generated one and can never be rebinded, which is why these cells use id-declaring views and why the
 * application's own views declare ids too.
 */
@NotThreadSafe
public class PendingPlaceholderSkeletonTest extends ATest {

    /** The same tolerance the save/restore cells use: a restored or re-placed region settles its dividers. */
    private static final long SETTLE_AREA_TOLERANCE_PX2 = 40_000L;


    @Inject
    private ContentPane contentPane;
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

    private static long area(final String size) {
        final int[] parsed = DockingTestMeasurements.parse(size);
        return (long) parsed[0] * parsed[1];
    }

    private PersistentLayoutManager layoutManager() {
        return GuiService.get().getPersistentLayoutManager();
    }

    private static Map<String, IWorkingAreaLocation> skeleton() {
        final Map<String, IWorkingAreaLocation> pending = ILockCollectionFactory.getInstance(false).newLinkedMap();
        pending.put("chart", WorkingAreaLocation.Center);
        pending.put("orderDetails", WorkingAreaLocation.East);
        pending.put("positionManager", WorkingAreaLocation.South);
        return pending;
    }

    /**
     * Every cell starts from an empty station: the fixture is one JVM, and the views another cell left open keep their
     * split nodes in the tree after they are closed - which is exactly the leftover effect the layout lane fixes, and
     * without clearing it a skeleton cell would measure the previous cell's tree instead of the skeleton.
     */
    private void startFromAnEmptyStation() throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            contentPane.reset();
            contentPane.reapplyRegions();
        });
    }

    private void prepareSkeleton() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(skeleton()));
    }

    private AView<?, ?> view(final String id) {
        return contentPane.findView(id);
    }

    /**
     * The region contract read off the skeleton itself: centre beside east in one row, south as a strip under them.
     * Asserted as structure rather than pixels, and the views are looked up by id only after checking the lookup found
     * something - a comparison of two empty maps is how these cells once passed while proving nothing.
     */
    private void assertRegionsAreReal(final String... ids) throws Exception {
        final AView<?, ?>[] views = new AView<?, ?>[ids.length];
        for (int i = 0; i < ids.length; i++) {
            views[i] = view(ids[i]);
            Assertions.assertThat(views[i]).as("[" + ids[i] + "] is open on the frame").isNotNull();
        }
        final Map<String, String> sizes = DockingTestMeasurements.sizesOf(views);
        Assertions.assertThat(sizes).as("measured " + ids.length + " views").hasSize(ids.length);
        final int[] centre = DockingTestMeasurements.parse(sizes.get(ids[0]));
        final int[] east = DockingTestMeasurements.parse(sizes.get(ids[1]));
        final int[] south = DockingTestMeasurements.parse(sizes.get(ids[2]));
        //equal within a pixel: the divider between the two columns is a ratio, and an odd station width rounds the
        //two halves differently (measured 406 against 405 at this fixture's frame size)
        Assertions.assertThat(centre[1]).as("centre and east share a row, so they are equally tall"
                + DockingTestMeasurements.describe(sizes))
                .isCloseTo(east[1], org.assertj.core.api.Assertions.within(1));
        Assertions.assertThat(centre[0]).as("the centre is a column beside the east panel, not the full width"
                + DockingTestMeasurements.describe(sizes)).isLessThan(south[0]);
        Assertions.assertThat(south[1]).as("the south region is a strip under that row"
                + DockingTestMeasurements.describe(sizes)).isLessThan(centre[1]);
        for (final int[] size : new int[][] { centre, east, south }) {
            Assertions.assertThat(size[0]).as("every placeholder region has usable width: " + size[0] + "x" + size[1])
                    .isGreaterThan(200);
        }
    }

    @Test
    public void everyPendingViewOpensAPlaceholderInItsOwnRegion() throws Exception {
        prepareSkeleton();
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("three placeholders stand in for the three views that have not arrived").containsExactlyInAnyOrder(
                        "chart", "orderDetails", "positionManager");
        assertRegionsAreReal("chart", "orderDetails", "positionManager");
    }

    /**
     * Two sources can put stand-ins on the screen: a saved layout (which names real dockable ids) and the
     * application's preliminary regions (which cannot). They must not both act on the same start - the second would
     * double up the regions the first already prepared, and a view that has already arrived needs nothing at all.
     */
    @Test
    public void thePreliminarySkeletonOnlyAppliesWhileTheAreaIsFree() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(skeleton()));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("an empty area takes the preliminary regions").containsExactlyInAnyOrder("chart", "orderDetails",
                        "positionManager");
        assertRegionsAreReal("chart", "orderDetails", "positionManager");

        startFromAnEmptyStation();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(skeleton()));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("a view is already open, so the preliminary skeleton must stand down").isEmpty();

        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(Map.of()));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("nothing declared, nothing prepared").isEmpty();
    }

    @Test
    public void theRealViewTakesThePlaceholdersRegionWhenItArrives() throws Exception {
        prepareSkeleton();
        final Map<String, String> asPlaceholder = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("positionManager"));
        Assertions.assertThat(asPlaceholder).as("skeleton measured").hasSize(3);

        //views arrive in the order the strategy produces them, not the order they were declared in
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.North, false);
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.West, false);

        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("no placeholder left").isEmpty();
        assertRegionsAreReal("chart", "orderDetails", "positionManager");
        final Map<String, String> asReal = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("positionManager"));
        //area within the settle tolerance, not exact pixels: the real view's preferred sizes move the divider a little
        //the moment it takes the placeholder's leaf (measured here 663x421 -> 652x405). What must not change is which
        //region it lands in - it asked North and West, and both stayed in the centre/east row above the south strip.
        final long placeholderArea = area(asPlaceholder.get("chart"));
        final long realArea = area(asReal.get("chart"));
        Assertions.assertThat(realArea).as("the real view landed where the placeholder stood, not where it asked (it"
                + " asked North/West):" + DockingTestMeasurements.describe(asPlaceholder) + " ->"
                + DockingTestMeasurements.describe(asReal))
                .isCloseTo(placeholderArea, org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
    }

    /**
     * The first-start skeleton is declared by region, not by id - an application cannot know the dockable id a view will
     * use before the view exists. Such a stand-in has to leave the moment a real view fills its region: otherwise it
     * sits there for the rest of the session, and while any placeholder is open no layout is saved at all. A
     * placeholder that a view DOES bind to by id takes the other path and is adopted, not removed.
     */
    @Test
    public void aDeclaredPlaceholderLeavesAsSoonAsItsRegionIsFilled() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> declared = ILockCollectionFactory.getInstance(false).newLinkedMap();
        declared.put("pending:east", WorkingAreaLocation.East);
        declared.put("pending:south", WorkingAreaLocation.South);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(declared));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("two regions stand in").hasSize(2);

        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the east stand-in is gone, the south one is still pending").containsExactly("pending:south");
        Assertions.assertThat(view("pending:east")).as("closed, not merely hidden").isNull();

        final File layoutFile = File.createTempFile("client-swing-region-placeholder", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists()).as("one region is still pending, so nothing is written").isFalse();
            contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
            Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the last stand-in filled").isEmpty();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.length())
                    .as("with the skeleton filled, the arrangement is worth writing").isPositive();
        } finally {
            layoutFile.delete();
        }
    }

    @Test
    public void aHalfLoadedStartIsNeverWrittenAsTheSavedLayout() throws Exception {
        prepareSkeleton();
        final File layoutFile = File.createTempFile("client-swing-pending-save", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists())
                    .as("placeholders were open, so the file must not be created at all - writing the skeleton would"
                            + " replace the user's arrangement on the next start").isFalse();
            Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the refused save changed nothing")
                    .hasSize(3);
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    @Test
    public void onceEveryViewHasArrivedTheLayoutIsWrittenStamped() throws Exception {
        prepareSkeleton();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("nothing pending anymore").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-after-arrival", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.length()).as("the arrangement is now worth persisting").isPositive();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(layoutFile))
                    .as("and it carries this build's layout version").isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
            final String xml = Files.readFileToString(layoutFile);
            Assertions.assertThat(xml.split("<placeholder>").length - 1)
                    .as("every real dockable is named by its id").isGreaterThanOrEqualTo(3);
            for (final String id : new String[] { "chart", "orderDetails", "positionManager" }) {
                Assertions.assertThat(xml).as("the file names the real dockable by its id, so the next start can"
                        + " rebind it before it arrives").contains("dock.single." + id);
            }
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * The stand-ins must not cost the user their layout - the defect the live two-start witness exposed. With a
     * first-start skeleton in place, the real views arrive into a layout that has already collapsed into full-width
     * rows: the centre takes everything and the other regions fall to a tab-height strip. Measured offline against the
     * app's own sequence (one centre, two east, two south): with stand-ins first the four non-central views end up
     * `1006x0`, without them the same five views measure 700x450 / 296x450 / 1006x175. Placing before removing the
     * stand-in changes nothing; re-asserting the region of the affected view changes nothing; re-applying the
     * programmed regions once restores the baseline exactly.
     * <p>
     * The cell therefore measures a baseline in the same JVM and demands the same areas through the stand-in path,
     * which is what pins {@code ContentPane.reapplyRegionsIfSkeletonMode} - and it drains the EDT first, because the
     * repair is coalesced into one pass per cycle.
     */
    @Test
    public void standInsDoNotCollapseTheRegionsTheyStandInFor() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final Map<String, String> baseline = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(baseline).as("five views placed with no stand-ins in the way").hasSize(5);

        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> standIns = ILockCollectionFactory.getInstance(false).newLinkedMap();
        standIns.put("pending:chart", WorkingAreaLocation.Center);
        standIns.put("pending:details", WorkingAreaLocation.East);
        standIns.put("pending:manager", WorkingAreaLocation.South);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(standIns));
        showAppViews();
        //the repair runs on the EDT after the views have been placed; an empty wait flushes that queue
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());

        final Map<String, String> throughStandIns = DockingTestMeasurements.sizesOf(view("chart"),
                view("orderDetails"), view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(throughStandIns).as("the same five views, arriving over stand-ins").hasSize(5);
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(throughStandIns.get(id)))
                    .as("[" + id + "] keeps the area it would have without stand-ins (without " + baseline.get(id)
                            + ", with " + throughStandIns.get(id) + ")")
                    .isCloseTo(areaOf(baseline.get(id)), org.assertj.core.api.Assertions.within(40_000L));
        }
    }

    private void showAppViews() {
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("strategyDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
        contentPane.showView(new IdKeepingTestModelView("alerts"), WorkingAreaLocation.South, false);
    }

    private static long areaOf(final String size) {
        final int x = size.indexOf('x');
        return Long.parseLong(size.substring(0, x)) * Long.parseLong(size.substring(x + 1));
    }

    /**
     * The repair must not depend on what the views are called. {@code reapplyRegions()} walks the open views, and an
     * earlier version ordered them by dockable id - which made the restored geometry a side effect of the names, as the
     * review panel predicted and a probe confirmed: with ids that sort South and East ahead of Centre, an id-ordered
     * re-apply left the layout at 1006x232 / 1006x180 / 1006x180 instead of the 700x445 / 296x445 / 1006x180 baseline.
     * The walk is now ordered by region (centre first, then the side columns, then the full-width strips) with the id
     * only as a tie-break; this cell measures both sides with deliberately hostile ids.
     */
    @Test
    public void theRepairDoesNotDependOnWhatTheViewsAreNamed() throws Exception {
        startFromAnEmptyStation();
        contentPane.showView(new IdKeepingTestModelView("zCentre"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("aEast"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("bSouth"), WorkingAreaLocation.South, false);
        final Map<String, String> baseline = DockingTestMeasurements.sizesOf(view("zCentre"), view("aEast"),
                view("bSouth"));
        Assertions.assertThat(baseline).as("baseline with alphabetically hostile ids").hasSize(3);

        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> standIns = ILockCollectionFactory.getInstance(false).newLinkedMap();
        standIns.put(PlaceholderView.STAND_IN_PREFIX + "c", WorkingAreaLocation.Center);
        standIns.put(PlaceholderView.STAND_IN_PREFIX + "e", WorkingAreaLocation.East);
        standIns.put(PlaceholderView.STAND_IN_PREFIX + "s", WorkingAreaLocation.South);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(standIns));
        contentPane.showView(new IdKeepingTestModelView("zCentre"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("aEast"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("bSouth"), WorkingAreaLocation.South, false);
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());

        final Map<String, String> repaired = DockingTestMeasurements.sizesOf(view("zCentre"), view("aEast"),
                view("bSouth"));
        Assertions.assertThat(repaired).as("the same three views arriving over stand-ins").hasSize(3);
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(repaired.get(id)))
                    .as("[" + id + "] repaired to the baseline area regardless of id order (without "
                            + baseline.get(id) + ", with stand-ins " + repaired.get(id) + ")")
                    .isCloseTo(areaOf(baseline.get(id)), org.assertj.core.api.Assertions.within(40_000L));
        }
    }

    /**
     * The half the first version of the refusal missed. It was fed from {@code getPreliminaryRegions()}, which only
     * one application in this stack overrides - the trading app declares its stand-ins dynamically
     * ({@code TradingPendingRegionSkeleton} -> {@code preparePlaceholders}), and those ids therefore never reach the
     * restore call as a declared set. Refusing by the shared {@code pending:} prefix covers both routes; this cell
     * restores with an EMPTY declared set and still demands the ghosts stay out.
     */
    @Test
    public void aPrefixedStandInIsRefusedEvenWhenNoDeclaredSetNamesIt() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> standIns = ILockCollectionFactory.getInstance(false).newLinkedMap();
        standIns.put(PlaceholderView.STAND_IN_PREFIX + "chart", WorkingAreaLocation.Center);
        standIns.put(PlaceholderView.STAND_IN_PREFIX + "details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(standIns));
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("both stand-ins displaced").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-prefix-refusal", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(Files.readFileToString(layoutFile).contains(PlaceholderView.STAND_IN_PREFIX))
                    .as("the saved file does carry the stand-in records").isTrue();
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            //the single-argument form: an empty declared set, exactly what the trading route's start looks like
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("prefixed ids are refused on their own, and the real views still get their slots")
                    .contains("chart", "orderDetails")
                    .doesNotContain(PlaceholderView.STAND_IN_PREFIX + "chart",
                            PlaceholderView.STAND_IN_PREFIX + "details");
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * The bound the review panel found missing: the repair licence must never attach to a session whose geometry is
     * already on screen. In production the dangerous route is not the static declaration (which stands down when the
     * area is busy) but the trading app's dynamic one - {@code TradingPendingRegionSkeleton.declareIfEmpty} only asks
     * whether any *placeholder* is open, so a restored session whose restored placeholders have already been adopted
     * would arm the licence and the next displacement would flatten the arrangement the file recorded.
     */
    @Test
    public void aSessionThatAlreadyHasViewsOpenIsNeverLicensed() throws Exception {
        startFromAnEmptyStation();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        Assertions.assertThat(contentPane.isSkeletonMode()).as("nothing declared yet").isFalse();

        final Map<String, IWorkingAreaLocation> late = ILockCollectionFactory.getInstance(false).newLinkedMap();
        late.put("pending:late", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(late));
        Assertions.assertThat(contentPane.hasOpenViews()).as("the stand-in was still placed").isTrue();
        Assertions.assertThat(contentPane.isSkeletonMode())
                .as("but the repair is not licensed over views that are already on screen").isFalse();
    }

    /**
     * The other bound: the licence lives exactly as long as the stand-ins it was armed for, so a view the user opens
     * later in the session cannot reset the dividers they have moved since the start finished.
     */
    @Test
    public void theLicenceExpiresWithTheStandInsItWasArmedFor() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> standIns = ILockCollectionFactory.getInstance(false).newLinkedMap();
        standIns.put("pending:chart", WorkingAreaLocation.Center);
        standIns.put("pending:details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(standIns));
        Assertions.assertThat(contentPane.isSkeletonMode()).as("licensed while it stands in").isTrue();

        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        Assertions.assertThat(contentPane.isSkeletonMode())
                .as("still licensed while a stand-in remains - the batch is not drained").isTrue();

        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the last stand-in is gone").isEmpty();
        Assertions.assertThat(contentPane.isSkeletonMode())
                .as("and with it the licence - a later manual open must not re-flatten the layout").isFalse();
    }

    /**
     * The ghost the live witness caught, and the law that closes it. A stand-in the real view displaced is closed, but
     * the framework keeps its location stored ({@code CControl}'s own javadoc on {@code removeDockable} says so while
     * {@code MissingCDockableStrategy.STORE} is in force), so the file saved at exit carries records for
     * {@code pending:chart}/{@code pending:details}/{@code pending:manager} next to the five real views - and the next
     * start reopens them as tabs nothing can fill (witnessed live at 18:41: the file restored "for [8] dockables" when
     * only five names are real).
     * <p>
     * The fix is at the read, not the write: pruning those records means editing the framework's own
     * {@code <child key=...>}/{@code <entry id=...>} persistence tree, which is easy to corrupt and hard to review.
     * The application knows which ids are its own inventions, so restore refuses them - asserted together with its
     * negative, because a filter that filters nothing looks identical to one that works.
     */
    @Test
    public void restoreRefusesSlotsWhoseIdIsOneOfTheApplicationsOwnStandIns() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> standIns = ILockCollectionFactory.getInstance(false).newLinkedMap();
        standIns.put("ghost:center", WorkingAreaLocation.Center);
        standIns.put("ghost:east", WorkingAreaLocation.East);
        standIns.put("ghost:south", WorkingAreaLocation.South);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(standIns));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("three stand-ins open")
                .containsOnly("ghost:center", "ghost:east", "ghost:south");

        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("every stand-in displaced").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-ghost-restore", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String xml = Files.readFileToString(layoutFile);
            //the precondition, asserted rather than assumed: the framework did keep the records, which is what makes
            //the read-side refusal necessary
            Assertions.assertThat(xml.contains("ghost:")).as("the saved file does carry the stand-in records").isTrue();

            //negative control first: without the declared ids, restore reopens exactly the ghosts the witness showed
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            //asserted per id, never by size: this suite runs in one JVM and other cells leave their own placeholders
            //open, so an absolute count says nothing about what THIS restore did
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("an unfiltered restore reopens exactly the ghosts the live witness saw")
                    .contains("ghost:center", "ghost:east", "ghost:south");

            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile, standIns.keySet()));
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("with the application's own stand-in ids named, those slots are refused")
                    .doesNotContain("ghost:center", "ghost:east", "ghost:south");
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("and the real views still get the slots the file recorded for them")
                    .contains("chart", "orderDetails", "positionManager");
            for (final String ghost : new String[] { "ghost:center", "ghost:east", "ghost:south" }) {
                Assertions.assertThat(view(ghost)).as("[" + ghost + "] never reopened").isNull();
            }
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * The narrow half of the same rule: a dockable the USER closed keeps its stored slot, which is how it comes back
     * where they put it. Without this control the prune above is indistinguishable from a blanket purge that would
     * quietly destroy half the point of saving.
     */
    @Test
    public void aViewTheUserClosedKeepsItsSlotInTheSavedFile() throws Exception {
        startFromAnEmptyStation();
        final TestModelView kept = contentPane.showView(new IdKeepingTestModelView("chart"),
                WorkingAreaLocation.Center, false);
        final TestModelView closed = contentPane.showView(new IdKeepingTestModelView("orderDetails"),
                WorkingAreaLocation.East, false);
        Assertions.assertThat(kept).as("centre view placed").isNotNull();
        Assertions.assertThat(closed).as("east view placed").isNotNull();
        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.removeView(closed));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("no stand-in is involved here").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-closed-keeps-slot", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String xml = Files.readFileToString(layoutFile);
            Assertions.assertThat(xml).as("the view the user closed keeps its place in the file, because the prune"
                    + " drops only stand-ins this session declared").contains("dock.single.orderDetails");
            Assertions.assertThat(xml).as("and the open one is there too").contains("dock.single.chart");
        } finally {
            layoutFile.delete();
        }
    }

}
