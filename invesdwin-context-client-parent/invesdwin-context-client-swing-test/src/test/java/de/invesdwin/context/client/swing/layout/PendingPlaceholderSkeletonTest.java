package de.invesdwin.context.client.swing.layout;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.concurrent.NotThreadSafe;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.TestModel;
import de.invesdwin.context.client.swing.TestModelView;
import de.invesdwin.context.client.swing.TestRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.guiservice.PendingRegion;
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
 * Two binding rules, and both are pinned here. A restored layout pre-creates a placeholder per id the file recorded, and
 * a real view whose {@code getId()} equals it is ADOPTED into that place by {@code AView.replaceView} - the two names
 * agree, so the identity carries over. A first-start declaration has no id to agree with (a product's view ids are
 * model-derived composites that cannot be known before the view exists); there the view announces
 * {@code AView.getPlaceholderKey()}, and the placeholder reserved under that name is DISPLACED - closed, with the view added
 * under its own id - because adopting would move the view under the prefixed id and the next restore would refuse it.
 * A view that announces neither keeps the region rule. In a run log a bridge that is missing and a preview that never
 * matched look identical, which is why each path gets its own cell.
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

    /**
     * A view built the way the trading products build theirs: no dockable id of its own (the framework generates it
     * from the model, so it cannot be known before the view exists), but it knows the application-level name its own
     * product reserved a space under.
     */
    @NotThreadSafe
    private static final class PlaceholderKeyTestModelView extends TestModelView {

        private final String placeholderKey;
        private final String modelId;

        private PlaceholderKeyTestModelView(final String modelId, final String placeholderKey) {
            super(new TestModel(modelId));
            this.modelId = modelId;
            this.placeholderKey = placeholderKey;
        }

        @Override
        public String getId() {
            //a composite, exactly as a product builds one: it can never equal the name the application reserved, which
            //is the whole reason the key bridge exists. Non-blank because a persistent layout needs a stable id.
            return getClass().getSimpleName() + " - " + getModel().getClass().getSimpleName() + " - " + modelId;
        }

        @Override
        public String getPlaceholderKey() {
            return placeholderKey;
        }

    }

    private static long area(final String size) {
        final int[] parsed = DockingTestMeasurements.parse(size);
        return (long) parsed[0] * parsed[1];
    }

    private PersistentLayoutManager layoutManager() {
        return GuiService.get().getPersistentLayoutManager();
    }

    /**
     * The same three regions, declared the way an application declares them: bare names plus locations. The platform
     * composes the placeholder ids, so a test (or a product) that spelled "pending:" itself would be holding a copy of a
     * rule that breaks silently.
     */
    private static List<PendingRegion> pendingSkeleton() {
        return List.of(new PendingRegion("chart", WorkingAreaLocation.Center),
                new PendingRegion("orderDetails", WorkingAreaLocation.East),
                new PendingRegion("positionManager", WorkingAreaLocation.South));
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
     * Two sources can put placeholders on the screen: a saved layout (which names real dockable ids) and the
     * application's preliminary regions (which cannot). They must not both act on the same start - the second would
     * double up the regions the first already prepared, and a view that has already arrived needs nothing at all.
     */
    @Test
    public void thePreliminarySkeletonOnlyAppliesWhileTheAreaIsFree() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(pendingSkeleton()));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("an empty area takes the declared regions").containsExactlyInAnyOrder(
                        PlaceholderView.placeholderId("chart"), PlaceholderView.placeholderId("orderDetails"),
                        PlaceholderView.placeholderId("positionManager"));
        assertRegionsAreReal(PlaceholderView.placeholderId("chart"), PlaceholderView.placeholderId("orderDetails"),
                PlaceholderView.placeholderId("positionManager"));

        startFromAnEmptyStation();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(pendingSkeleton()));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("a view is already open, so the preliminary skeleton must stand down").isEmpty();

        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().prepareSkeletonIfAreaIsFree(List.of()));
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
     * use before the view exists. Such a placeholder has to leave the moment a real view fills its region: otherwise it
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
                .as("the east placeholder is gone, the south one is still pending").containsExactly("pending:south");
        Assertions.assertThat(view("pending:east")).as("closed, not merely hidden").isNull();

        final File layoutFile = File.createTempFile("client-swing-region-placeholder", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists()).as("one region is still pending, so nothing is written").isFalse();
            contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
            Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the last placeholder filled").isEmpty();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.length())
                    .as("with the skeleton filled, the arrangement is worth writing").isPositive();
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * The arrival half of the bridge, and the reason it exists. Two spaces are reserved in one region; the view that
     * arrives announces the key of one of them, so that placeholder gives way to it - and the placeholder waiting for the
     * other view must still be standing in afterwards. Without the key lookup the arriving view matches nothing and the
     * region rule wipes BOTH: that is how a per-chart preview lost its sibling charts the moment the first chart opened.
     */
    @Test
    public void aViewAnnouncingItsPlaceholderKeyDisplacesOnlyItsOwnSpace() throws Exception {
        startFromAnEmptyStation();
        final List<String> placed = EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("Position Manager", WorkingAreaLocation.South, 2000),
                        new PendingRegion("Trade Alerts", WorkingAreaLocation.South, 3000))));
        Assertions.assertThat(placed).as("both spaces reserved").containsExactly(
                PlaceholderView.placeholderId("Position Manager"), PlaceholderView.placeholderId("Trade Alerts"));
        final AView<?, ?> placeholder = view(PlaceholderView.placeholderId("Position Manager"));
        Assertions.assertThat(placeholder).as("the placeholder is on screen before the view arrives").isNotNull();

        final PlaceholderKeyTestModelView arriving = new PlaceholderKeyTestModelView("model:pm", "Position Manager");
        contentPane.showView(arriving, WorkingAreaLocation.South, false);

        Assertions.assertThat(Boolean.valueOf(contentPane.containsView(arriving))).as("the view is open").isTrue();
        Assertions.assertThat(view(PlaceholderView.placeholderId("Position Manager")))
                .as("its own placeholder is closed, not merely hidden").isNull();
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the sibling placeholder survives the arrival")
                .containsExactly(PlaceholderView.placeholderId("Trade Alerts"));
        //geometry read against the sibling, not against a pixel budget: the arriving view and the placeholder that is
        //still waiting share one leaf, so they have the same bounds. That is the proof the view landed where its space
        //was reserved rather than somewhere else in the frame.
        final Map<String, String> bounds = DockingTestMeasurements.sizesOf(view(
                PlaceholderView.placeholderId("Trade Alerts")), arriving);
        Assertions.assertThat(bounds).as("both dockables measured").hasSize(2);
        final int[] sibling = DockingTestMeasurements.parse(bounds.get(PlaceholderView.placeholderId("Trade Alerts")));
        final int[] mine = DockingTestMeasurements.parse(bounds.get(arriving.getId()));
        Assertions.assertThat(mine[0]).as("one leaf, same width" + DockingTestMeasurements.describe(bounds))
                .isCloseTo(sibling[0], org.assertj.core.api.Assertions.within(1));
        Assertions.assertThat(mine[1]).as("one leaf, same height" + DockingTestMeasurements.describe(bounds))
                .isCloseTo(sibling[1], org.assertj.core.api.Assertions.within(1));
        //the identity law, stated where it is decided: the view is still itself in the tree
        Assertions.assertThat(arriving.getDockableUniqueId())
                .as("displacement keeps the arriving view's own dockable id - adopt the placeholder's id instead and the"
                        + " layout file records a prefixed name that the next restore refuses as a ghost")
                .isEqualTo(arriving.getId());
    }

    /**
     * The consequence of that identity rule, end to end: the view that displaced a reserved space is saved under its
     * own name, and the next start restores that slot - while the placeholder it displaced stays refused, which is the
     * ghost rule still doing its job.
     */
    @Test
    public void aViewThatDisplacedItsPlaceholderIsStillRestoredAsARealSlot() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("Position Manager", WorkingAreaLocation.South, 2000))));
        final PlaceholderKeyTestModelView arriving = new PlaceholderKeyTestModelView("model:roundtrip", "Position Manager");
        contentPane.showView(arriving, WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the reserved space is filled").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-bridge-roundtrip", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists()).as("a session with nothing pending does write").isTrue();
            Assertions.assertThat(Files.readFileToString(layoutFile)).contains(arriving.getId());

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile,
                    PersistentLayoutManager.placeholderIdsOf(
                            List.of(new PendingRegion("Position Manager", WorkingAreaLocation.South)))));
            final AView<?, ?> restored = view(arriving.getId());
            Assertions.assertThat(restored).as("the view's own id comes back as a reserved slot").isNotNull();
            Assertions.assertThat(Boolean.valueOf(restored instanceof PlaceholderView))
                    .as("it is a placeholder waiting for that view, named by the view's id - not by the prefix")
                    .isTrue();
            Assertions.assertThat(view(PlaceholderView.placeholderId("Position Manager")))
                    .as("the name it displaced never comes back").isNull();
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The negative of the same rule, because a bridge that matches everything is a bridge that binds nothing: a view
     * that announces no key at all has nothing to adopt, so its region's placeholders give way as they always did.
     */
    @Test
    public void aViewThatAnnouncesNoPlaceholderKeyStillDisplacesItsRegionsPlaceholders() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("Position Manager", WorkingAreaLocation.South, 2000),
                        new PendingRegion("Trade Alerts", WorkingAreaLocation.South, 3000))));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("two spaces reserved in one region").hasSize(2);

        contentPane.showView(new IdKeepingTestModelView("somethingElse"), WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("no key announced, so the region gives way as before").isEmpty();
    }

    /**
     * Declared order is tab order, so the platform sorts before it places. The input is deliberately out of order, and
     * the two equal priorities are deliberately in a declared sequence: the sort is stable, which is what lets an
     * application put two views of one region in an intended order without inventing a number per view.
     */
    @Test
    public void pendingRegionsArePlacedInPriorityOrderAndTiesKeepTheDeclaredSequence() throws Exception {
        startFromAnEmptyStation();
        final List<String> placed = EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("alerts", WorkingAreaLocation.East, 3000),
                        new PendingRegion("positionManager", WorkingAreaLocation.East, 2000),
                        new PendingRegion("southFirst", WorkingAreaLocation.South, 1000),
                        new PendingRegion("southSecond", WorkingAreaLocation.South, 1000),
                        //a space with no name and one with no region are both undeclarable; skipping them is what keeps
                        //a half-built supplier from putting a placeholder in the centre by accident
                        new PendingRegion(null, WorkingAreaLocation.East, 5),
                        new PendingRegion("noLocation", null, 5))));
        Assertions.assertThat(placed).as("lowest priority first, a tie keeps the declared sequence, nothing placed"
                + " without a key or a region")
                .containsExactly(PlaceholderView.placeholderId("southFirst"), PlaceholderView.placeholderId("southSecond"),
                        PlaceholderView.placeholderId("positionManager"), PlaceholderView.placeholderId("alerts"));
    }

    /**
     * The declaration routes are re-asked - a strategy registers, a chart model is created, a layout is applied - so the
     * same space is declared more than once per session. A space that already has a placeholder waiting must not get a
     * second one; the answer this pass returns is empty, which is how the caller can say so in one line instead of the
     * platform printing one per registration.
     */
    @Test
    public void redeclaringAPendingRegionNeverStacksASecondPlaceholderOnTheSameSpace() throws Exception {
        startFromAnEmptyStation();
        final List<PendingRegion> regions = List.of(new PendingRegion("chart", WorkingAreaLocation.Center),
                new PendingRegion("details", WorkingAreaLocation.East));
        final List<String> firstPass = EventDispatchThreadUtil.invokeAndWait(
                () -> layoutManager().declarePendingRegions(regions));
        final List<String> secondPass = EventDispatchThreadUtil.invokeAndWait(
                () -> layoutManager().declarePendingRegions(regions));
        Assertions.assertThat(firstPass).as("the first pass places both").hasSize(2);
        Assertions.assertThat(secondPass).as("the re-ask places nothing - both spaces already stand in").isEmpty();
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("one placeholder per space, not two")
                .containsExactlyInAnyOrder(PlaceholderView.placeholderId("chart"), PlaceholderView.placeholderId("details"));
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
     * The placeholders must not cost the user their layout - the defect the live two-start witness exposed. With a
     * first-start skeleton in place, the real views arrive into a layout that has already collapsed into full-width
     * rows: the centre takes everything and the other regions fall to a tab-height strip. Measured offline against the
     * app's own sequence (one centre, two east, two south): with placeholders first the four non-central views end up
     * `1006x0`, without them the same five views measure 700x450 / 296x450 / 1006x175. Placing before removing the
     * placeholder changes nothing; re-asserting the region of the affected view changes nothing; re-applying the
     * programmed regions once restores the baseline exactly.
     * <p>
     * The cell therefore measures a baseline in the same JVM and demands the same areas through the placeholder path,
     * which is what pins {@code ContentPane.reapplyRegionsIfSkeletonMode} - and it drains the EDT first, because the
     * repair is coalesced into one pass per cycle.
     */
    @Test
    public void placeholdersDoNotCollapseTheRegionsTheyPlaceholderFor() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final Map<String, String> baseline = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(baseline).as("five views placed with no placeholders in the way").hasSize(5);

        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> placeholders = ILockCollectionFactory.getInstance(false).newLinkedMap();
        placeholders.put("pending:chart", WorkingAreaLocation.Center);
        placeholders.put("pending:details", WorkingAreaLocation.East);
        placeholders.put("pending:manager", WorkingAreaLocation.South);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(placeholders));
        showAppViews();
        //the repair runs on the EDT after the views have been placed; an empty wait flushes that queue
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());

        final Map<String, String> throughPlaceholders = DockingTestMeasurements.sizesOf(view("chart"),
                view("orderDetails"), view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(throughPlaceholders).as("the same five views, arriving over placeholders").hasSize(5);
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(throughPlaceholders.get(id)))
                    .as("[" + id + "] keeps the area it would have without placeholders (without " + baseline.get(id)
                            + ", with " + throughPlaceholders.get(id) + ")")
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
        final Map<String, IWorkingAreaLocation> placeholders = ILockCollectionFactory.getInstance(false).newLinkedMap();
        placeholders.put(PlaceholderView.PLACEHOLDER_PREFIX + "c", WorkingAreaLocation.Center);
        placeholders.put(PlaceholderView.PLACEHOLDER_PREFIX + "e", WorkingAreaLocation.East);
        placeholders.put(PlaceholderView.PLACEHOLDER_PREFIX + "s", WorkingAreaLocation.South);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(placeholders));
        contentPane.showView(new IdKeepingTestModelView("zCentre"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("aEast"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("bSouth"), WorkingAreaLocation.South, false);
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());

        final Map<String, String> repaired = DockingTestMeasurements.sizesOf(view("zCentre"), view("aEast"),
                view("bSouth"));
        Assertions.assertThat(repaired).as("the same three views arriving over placeholders").hasSize(3);
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(repaired.get(id)))
                    .as("[" + id + "] repaired to the baseline area regardless of id order (without "
                            + baseline.get(id) + ", with placeholders " + repaired.get(id) + ")")
                    .isCloseTo(areaOf(baseline.get(id)), org.assertj.core.api.Assertions.within(40_000L));
        }
    }

    /**
     * The half the first version of the refusal missed. It was fed from {@code getPendingRegions()} (then named {@code getPreliminaryRegions()}), which only
     * one application in this stack overrides - the trading app declares its placeholders dynamically
     * ({@code TradingPendingRegionSkeleton} -> {@code preparePlaceholders}), and those ids therefore never reach the
     * restore call as a declared set. Refusing by the shared {@code pending:} prefix covers both routes; this cell
     * restores with an EMPTY declared set and still demands the ghosts stay out.
     */
    @Test
    public void aPrefixedPlaceholderIsRefusedEvenWhenNoDeclaredSetNamesIt() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> placeholders = ILockCollectionFactory.getInstance(false).newLinkedMap();
        placeholders.put(PlaceholderView.PLACEHOLDER_PREFIX + "chart", WorkingAreaLocation.Center);
        placeholders.put(PlaceholderView.PLACEHOLDER_PREFIX + "details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(placeholders));
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("both placeholders displaced").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-prefix-refusal", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(Files.readFileToString(layoutFile).contains(PlaceholderView.PLACEHOLDER_PREFIX))
                    .as("the saved file does carry the placeholder records").isTrue();
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            //the single-argument form: an empty declared set, exactly what the trading route's start looks like
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("prefixed ids are refused on their own, and the real views still get their slots")
                    .contains("chart", "orderDetails")
                    .doesNotContain(PlaceholderView.PLACEHOLDER_PREFIX + "chart",
                            PlaceholderView.PLACEHOLDER_PREFIX + "details");
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * What a reserved space says to the person using the application. It used to print its own internal id
     * ({@code Placeholder: pending:chart}) into an editable {@code JTextArea} that could take focus; it now names the
     * thing that will arrive there, on a component that cannot hold a caret. The binding key is untouched - the dockable
     * id stays exactly what was declared - so this is presentation only, and that is what makes it safe to pin.
     */
    @Test
    public void aPlaceholderNamesWhatWillArriveRatherThanItsOwnId() throws Exception {
        Assertions.assertThat(PlaceholderView.displayName(PlaceholderView.PLACEHOLDER_PREFIX + "chart"))
                .as("a single word is capitalised, prefix gone").isEqualTo("Chart");
        Assertions.assertThat(PlaceholderView.displayName(PlaceholderView.PLACEHOLDER_PREFIX + "Order Details"))
                .as("a phrase id is already the phrase - an application that declares the arriving view's title reads"
                        + " that title on screen with no extra plumbing")
                .isEqualTo("Order Details");
        Assertions.assertThat(PlaceholderView.displayName(PlaceholderView.PLACEHOLDER_PREFIX + "orderDetails"))
                .as("a camel-case id becomes two words").isEqualTo("Order Details");
        Assertions.assertThat(PlaceholderView.displayName(PlaceholderView.PLACEHOLDER_PREFIX + "Position-Manager"))
                .as("a dash is a word boundary").isEqualTo("Position Manager");
        Assertions.assertThat(PlaceholderView.displayName("TradeAlertsView"))
                .as("an id without the prefix is still humanised").isEqualTo("Trade Alerts View");

        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> declared = ILockCollectionFactory.getInstance(false).newLinkedMap();
        declared.put(PlaceholderView.PLACEHOLDER_PREFIX + "details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(declared));
        final PlaceholderView placeholder = (PlaceholderView) view(PlaceholderView.PLACEHOLDER_PREFIX + "details");
        Assertions.assertThat(placeholder).as("the placeholder is still bound by its declared id").isNotNull();
        Assertions.assertThat(placeholder.getDockableUniqueId())
                .as("presentation does not change the binding key").isEqualTo(PlaceholderView.PLACEHOLDER_PREFIX + "details");
        Assertions.assertThat(placeholder.getTitle()).as("the tab reads a name").isEqualTo("Details");

        final javax.swing.JPanel panel = placeholder.getComponent();
        Assertions.assertThat(panel.isFocusable()).as("a reserved space must not take focus").isFalse();
        final java.util.List<String> texts = new java.util.ArrayList<>();
        collectText(panel, texts);
        Assertions.assertThat(texts).as("the space names what will arrive, and prints no internal id")
                .containsExactly("Details", "waiting for this view");
        Assertions.assertThat(String.join(" ", texts)).doesNotContain(PlaceholderView.PLACEHOLDER_PREFIX);

        //both words are written in the same ink. The caption used to be painted in Label.disabledForeground, which on
        //this theme renders near-white on the station's own panel colour - it read as a disabled control, and in the
        //live frames it was simply not legible. Quietness comes from size, italic and the glyph, not from faded text.
        final java.util.List<javax.swing.JLabel> words = new java.util.ArrayList<>();
        collectLabelsOfType(placeholder.getComponent(), words);
        Assertions.assertThat(Integer.valueOf(words.size())).as("the name and the caption are both text labels")
                .isGreaterThanOrEqualTo(Integer.valueOf(2));
        for (final javax.swing.JLabel word : words) {
            Assertions.assertThat(word.getForeground())
                    .as("[" + word.getText() + "] is drawn in the theme's text colour, not a faded one")
                    .isEqualTo(javax.swing.UIManager.getColor("Label.foreground"));
        }
    }

    private void collectText(final java.awt.Container container, final java.util.List<String> into) {
        for (final java.awt.Component c : container.getComponents()) {
            if (c instanceof javax.swing.JLabel) {
                //the glyph is a label with an icon and no text; the census here is about WORDS, so a blank label is
                //not a finding - skipping it is what keeps "prints no internal id" a statement about the text
                final String text = ((javax.swing.JLabel) c).getText();
                if (text != null && !text.isEmpty()) {
                    into.add(text);
                }
            } else if (c instanceof javax.swing.text.JTextComponent) {
                Assertions.assertThat(((javax.swing.text.JTextComponent) c).isEditable())
                        .as("a placeholder must not be an editable field").isFalse();
                Assertions.assertThat(c.isFocusable()).as("and must not hold the caret").isFalse();
                into.add(((javax.swing.text.JTextComponent) c).getText());
            }
            if (c instanceof java.awt.Container) {
                collectText((java.awt.Container) c, into);
            }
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
        Assertions.assertThat(contentPane.hasOpenViews()).as("the placeholder was still placed").isTrue();
        Assertions.assertThat(contentPane.isSkeletonMode())
                .as("but the repair is not licensed over views that are already on screen").isFalse();
    }

    /**
     * The other bound: the licence lives exactly as long as the placeholders it was armed for, so a view the user opens
     * later in the session cannot reset the dividers they have moved since the start finished.
     */
    @Test
    public void theLicenceExpiresWithThePlaceholdersItWasArmedFor() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> placeholders = ILockCollectionFactory.getInstance(false).newLinkedMap();
        placeholders.put("pending:chart", WorkingAreaLocation.Center);
        placeholders.put("pending:details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(placeholders));
        Assertions.assertThat(contentPane.isSkeletonMode()).as("licensed while it stands in").isTrue();

        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        Assertions.assertThat(contentPane.isSkeletonMode())
                .as("still licensed while a placeholder remains - the batch is not drained").isTrue();

        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the last placeholder is gone").isEmpty();
        Assertions.assertThat(contentPane.isSkeletonMode())
                .as("and with it the licence - a later manual open must not re-flatten the layout").isFalse();
    }

    /**
     * The ghost the live witness caught, and the law that closes it. A placeholder the real view displaced is closed, but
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
    public void restoreRefusesSlotsWhoseIdIsOneOfTheApplicationsOwnPlaceholders() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> placeholders = ILockCollectionFactory.getInstance(false).newLinkedMap();
        placeholders.put("ghost:center", WorkingAreaLocation.Center);
        placeholders.put("ghost:east", WorkingAreaLocation.East);
        placeholders.put("ghost:south", WorkingAreaLocation.South);
        //the low-level route, on purpose: this cell is about ids a FILE recorded, and the PendingRegion route composes
        //its own ids - going through it would test the composition instead of the refusal
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(placeholders));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("three placeholders open")
                .containsOnly("ghost:center", "ghost:east", "ghost:south");

        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("every placeholder displaced").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-ghost-restore", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String xml = Files.readFileToString(layoutFile);
            //the precondition, asserted rather than assumed: the framework did keep the records, which is what makes
            //the read-side refusal necessary
            Assertions.assertThat(xml.contains("ghost:")).as("the saved file does carry the placeholder records").isTrue();

            //negative control first: without the declared ids, restore reopens exactly the ghosts the witness showed
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            //asserted per id, never by size: this suite runs in one JVM and other cells leave their own placeholders
            //open, so an absolute count says nothing about what THIS restore did
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("an unfiltered restore reopens exactly the ghosts the live witness saw")
                    .contains("ghost:center", "ghost:east", "ghost:south");

            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile, placeholders.keySet()));
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("with the application's own placeholder ids named, those slots are refused")
                    .doesNotContain("ghost:center", "ghost:east", "ghost:south");
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("and the real views still get the slots the file recorded for them")
                    .contains("chart", "orderDetails", "positionManager");
            for (final String ghost : new String[] { "ghost:center", "ghost:east", "ghost:south" }) {
                Assertions.assertThat(view(ghost)).as("[" + ghost + "] never reopened").isNull();
            }

            //pinned, not fixed: the refusal is at the read, so the next save writes the ghost records straight back
            //into the file. A session that restores and saves therefore carries them forever, and only the read
            //keeps them off the screen. Removing them from the framework's own persistence tree was tried (XML
            //surgery on the backup records) and reverted, because it deleted the wrong nodes - so this is a named
            //residual, and this is what makes it testable rather than folklore.
            //the views have to be shown first: a session whose restored slots are still placeholders is exactly the
            //half-loaded state the save guard refuses, so a second save here would write nothing at all.
            contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
            contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
            contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
            Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the restored slots have been adopted")
                    .doesNotContain("chart", "orderDetails", "positionManager");
            //the save guard is global, and other cells in this JVM leave their own placeholders open, so this cell closes
            //whatever is still standing in before it asks for a second save. Snapshot first: the loop mutates the very
            //collection the accessor builds.
            final String[] leftovers = contentPane.getOpenPlaceholderIds().toArray(new String[0]);
            for (final String leftover : leftovers) {
                final AView<?, ?> placeholder = view(leftover);
                if (placeholder != null) {
                    contentPane.removeView(placeholder);
                }
            }
            Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("no placeholder is left in the way of a save")
                    .isEmpty();

            final File secondSave = File.createTempFile("client-swing-ghost-reaccumulated", ".xml");
            Assertions.assertThat(secondSave.delete()).isTrue();
            try {
                EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(secondSave));
                Assertions.assertThat(Boolean.valueOf(secondSave.exists()))
                        .as("the refused-restore session did write a layout").isTrue();
                Assertions.assertThat(Files.readFileToString(secondSave).contains("ghost:"))
                        .as("the refused placeholder records are still re-written by the next save")
                        .isTrue();
            } finally {
                secondSave.delete();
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
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("no placeholder is involved here").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-closed-keeps-slot", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String xml = Files.readFileToString(layoutFile);
            Assertions.assertThat(xml).as("the view the user closed keeps its place in the file, because the prune"
                    + " drops only placeholders this session declared").contains("dock.single.orderDetails");
            Assertions.assertThat(xml).as("and the open one is there too").contains("dock.single.chart");
        } finally {
            layoutFile.delete();
        }
    }


    /**
     * The other half of the licence: a session that came from a saved layout never arms the region repair, so an
     * arrangement tuned by hand stays tuned when the real views bind to their restored slots. Everything so far pinned
     * the first-start case; this is the offline half of the live claim, built with the instrument a live run also has -
     * the file - because the framework reads a hand-edited {@code divider} back as the node's divider.
     * <p>
     * What this cell does NOT pin, stated because an arm showed it: forcing the repair licence inside
     * {@code reapplyRegionsIfSkeletonMode()} leaves it green, because a restored session never reaches that method - the
     * arriving views are adopted by id and displace no placeholder, and the repair only fires after a displacement. So the
     * mutation-sensitive half of "a restored session is never repaired" is the arm-time {@code hasOpenViews()} guard,
     * pinned by {@link #aSessionThatAlreadyHasViewsOpenIsNeverLicensed()}; what this cell owns is the composite: a
     * hand-tuned file, restored, adopted, and still hand-tuned afterwards.
     */
    @Test
    public void aHandTunedRestoredLayoutIsNotFlattenedWhenTheViewsArrive() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final Map<String, String> programmed = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("positionManager"));

        final File layoutFile = File.createTempFile("client-swing-handtuned", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String saved = Files.readFileToString(layoutFile);
            //derived from the file rather than assumed: every wide split in this layout is moved by hand, and the cell
            //aborts if there was no such attribute to move
            final Pattern pattern = Pattern.compile("divider=\"([0-9.]+)\"");
            final Matcher matcher = pattern.matcher(saved);
            final StringBuffer edited = new StringBuffer(saved.length());
            int moved = 0;
            while (matcher.find()) {
                if (Double.parseDouble(matcher.group(1)) > 0.5D) {
                    matcher.appendReplacement(edited, "divider=\"0.3\"");
                    moved++;
                }
            }
            matcher.appendTail(edited);
            Assertions.assertThat(Integer.valueOf(moved)).as("the saved layout has a wide split to move")
                    .isGreaterThan(Integer.valueOf(0));
            Assertions.assertThat(Files.writeStringToFileIfDifferent(layoutFile, edited.toString()))
                    .as("the hand edit reaches the file").isTrue();

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            Assertions.assertThat(contentPane.isSkeletonMode())
                    .as("a restored session is never licensed for the region repair").isFalse();
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("the restored slots are held until the views carrying their ids arrive")
                    .contains("chart", "orderDetails", "positionManager");
            final Map<String, String> restored = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                    view("positionManager"));
            //the edit must be visible before the arrival means anything: if a restored layout measured the programmed
            //geometry anyway, the next assertion would be comparing two identical things
            long biggestMove = 0;
            for (final String id : programmed.keySet()) {
                final long now = areaOf(restored.get(id));
                final long before = areaOf(programmed.get(id));
                final long delta = now >= before ? now - before : before - now;
                if (delta > biggestMove) {
                    biggestMove = delta;
                }
            }
            Assertions.assertThat(Long.valueOf(biggestMove))
                    .as("the hand-tuned geometry differs from the programmed one by more than the settle tolerance")
                    .isGreaterThan(Long.valueOf(SETTLE_AREA_TOLERANCE_PX2));

            showAppViews();
            EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
            final Map<String, String> afterArrival = DockingTestMeasurements.sizesOf(view("chart"),
                    view("orderDetails"), view("positionManager"));
            for (final String id : programmed.keySet()) {
                Assertions.assertThat(areaOf(afterArrival.get(id)))
                        .as("[" + id + "] keeps the geometry the file recorded - restored " + restored.get(id)
                                + ", after arrival " + afterArrival.get(id) + ", programmed " + programmed.get(id))
                        .isCloseTo(areaOf(restored.get(id)),
                                org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
            }
        } finally {
            layoutFile.delete();
        }
    }
    /**
     * The placeholder's hover text is the channel for the whole phrase: the visible label is deliberately short, so the
     * tab tooltip and the hover text of the space itself carry the full reservation - what it is held for, when it
     * opens, and the internal id a support question needs. Asserted on both surfaces, because the tab tooltip goes
     * through the framework ({@code ContentPaneView} feeds {@code setTitleToolTip}) and the panel tooltip is set
     * directly, and only the second one is visible in this fixture.
     */
    @Test
    public void thePlaceholderSaysWhatItReservesOnHover() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> declared = ILockCollectionFactory.getInstance(false).newLinkedMap();
        declared.put(PlaceholderView.PLACEHOLDER_PREFIX + "Order Details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(declared));
        final PlaceholderView placeholder = (PlaceholderView) view(PlaceholderView.PLACEHOLDER_PREFIX + "Order Details");
        Assertions.assertThat(placeholder).as("the phrase-id placeholder is open").isNotNull();

        final String description = placeholder.getDescription();
        Assertions.assertThat(description).as("the reservation sentence names the arriving view and its own id")
                .contains("Order Details").contains(PlaceholderView.PLACEHOLDER_PREFIX + "Order Details");
        Assertions.assertThat(description).as("and it does not fall back to the dead resource-bundle key")
                .doesNotContain("View.description");

        final String panelToolTip = placeholder.getComponent().getToolTipText();
        Assertions.assertThat(panelToolTip).as("the reserved space itself answers the same question").isNotNull();
        Assertions.assertThat(panelToolTip).as("house tooltip markup wraps the same sentence")
                .contains("Order Details");

        //the framework channel, asserted where it lands rather than in a screenshot: a live grab of a hover cannot tell
        //the tab tooltip from the panel tooltip when both carry the same sentence, and the pointer sits on the boundary.
        Assertions.assertThat(placeholder.getDockable()).as("the placeholder has a dockable to hang the tooltip on").isNotNull();
        //the fork the build resolves (1.1.3p1) has no public CDockable interface, so the cast goes through the
        //application-side dockable class the content pane actually creates
        Assertions.assertThat(((de.invesdwin.context.client.swing.frame.content.ContentPaneDockable) placeholder
                .getDockable()).getTitleToolTip())
                .as("setTitleToolTip really was fed - the value the framework hands to the tab")
                .isEqualTo(description);
        Assertions.assertThat(description.split("\\n").length)
                .as("one line: the framework path calls setToolTipText verbatim, and Swing ignores newlines there")
                .isEqualTo(1);
    }

    /**
     * The reserved space is marked, not just labelled: a quiet outline glyph above the words, so the frame reads as
     * "kept for something" at a glance. Asserted as a census of the label chain - one glyph label carrying an icon and
     * no text, ahead of the two labels that carry text - because that ordering is the thing asked for, and a cell that
     * only counted components would pass with the glyph at the bottom.
     */
    @Test
    public void theReservedSpaceIsMarkedWithAGlyphAboveItsWords() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> declared = ILockCollectionFactory.getInstance(false).newLinkedMap();
        declared.put(PlaceholderView.PLACEHOLDER_PREFIX + "chart", WorkingAreaLocation.Center);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(declared));
        final PlaceholderView placeholder = (PlaceholderView) view(PlaceholderView.PLACEHOLDER_PREFIX + "chart");
        Assertions.assertThat(placeholder).as("the placeholder is open").isNotNull();

        final java.util.List<String> shapes = new java.util.ArrayList<>();
        collectLabels(placeholder.getComponent(), shapes);
        Assertions.assertThat(shapes).as("glyph, then the two words - in that order")
                .containsExactly("[icon]", "Chart", "waiting for this view");

        Assertions.assertThat(placeholder.getIcon()).as("the tab carries the same mark").isNotNull();
        Assertions.assertThat(Integer.valueOf(placeholder.getIcon().getIconWidth()))
                .as("and it is scaled, not the raw 256 px export").isBetween(16, 64);
    }

    private void collectLabels(final java.awt.Container container, final java.util.List<String> into) {
        for (final java.awt.Component c : container.getComponents()) {
            if (c instanceof javax.swing.JLabel) {
                final javax.swing.JLabel label = (javax.swing.JLabel) c;
                final String text = label.getText();
                if (label.getIcon() != null) {
                    Assertions.assertThat(text).as("the glyph label carries no text").isNullOrEmpty();
                    Assertions.assertThat(Boolean.valueOf(label.isFocusable()))
                            .as("and never takes focus").isFalse();
                    into.add("[icon]");
                } else if (text != null && !text.isEmpty()) {
                    into.add(text);
                }
            }
            if (c instanceof java.awt.Container) {
                collectLabels((java.awt.Container) c, into);
            }
        }
    }

    private void collectLabelsOfType(final java.awt.Container container,
            final java.util.List<javax.swing.JLabel> into) {
        for (final java.awt.Component c : container.getComponents()) {
            if (c instanceof javax.swing.JLabel && ((javax.swing.JLabel) c).getIcon() == null) {
                into.add((javax.swing.JLabel) c);
            }
            if (c instanceof java.awt.Container) {
                collectLabelsOfType((java.awt.Container) c, into);
            }
        }
    }

    /**
     * The lookup a registration site uses when it wants to know whether its space is already previewed. Three rules,
     * all of them load-bearing: the id bridge the declaration routes build, the region as a fallback (because a real
     * view's dockable id is a model-derived composite that can never equal a placeholder id), and the negative case that
     * keeps this from opening something into a region the user is already using for real views.
     */
    @Test
    public void aRegistrationCanAskWhetherItsSpaceIsAlreadyPreviewed() throws Exception {
        startFromAnEmptyStation();
        final Map<String, IWorkingAreaLocation> declared = ILockCollectionFactory.getInstance(false).newLinkedMap();
        declared.put(PlaceholderView.PLACEHOLDER_PREFIX + "Order Details", WorkingAreaLocation.East);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(declared));

        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(PlaceholderView.PLACEHOLDER_PREFIX + "Order Details",
                WorkingAreaLocation.East)))
                .as("the id bridge the declaration route uses answers the question directly").isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(PlaceholderView.PLACEHOLDER_PREFIX + "Whatever",
                WorkingAreaLocation.East)))
                .as("and the region answers it even when the id does not match, which is the normal case for a real view")
                .isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(PlaceholderView.PLACEHOLDER_PREFIX + "Whatever",
                WorkingAreaLocation.South)))
                .as("but never for a region nothing is standing in for").isFalse();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(null, WorkingAreaLocation.East)))
                .as("a null id asks by region only - the chart case, whose name is configuration data").isTrue();

        //and once the region holds a real view, the question must answer no: a second arriving view is not a preview to
        //fill, and opening on this rule must not turn into opening on every registration forever
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the placeholder was displaced by the arriving view").doesNotContain(
                        PlaceholderView.PLACEHOLDER_PREFIX + "Order Details");
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(PlaceholderView.PLACEHOLDER_PREFIX + "Whatever",
                WorkingAreaLocation.East)))
                .as("no placeholder left in that region").isFalse();
    }

}
