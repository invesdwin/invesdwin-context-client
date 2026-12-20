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
import de.invesdwin.context.client.swing.frame.content.ContentPaneDockable;
import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.test.FrameFixtureStub;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.lang.Files;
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
 * One binding rule, pinned from both ends. A placeholder's id IS the dockable id the arriving view carries - whether the
 * declaration came from the file ({@code restoreLayout} pre-creates one per recorded id) or from a pending region the
 * application produced from the same formula the view uses for {@code getId()}. Arrival therefore ADOPTS the space by
 * {@code AView.replaceView}: the view keeps the placeholder's split node, leaf and tab position, and it stays itself in
 * the tree.
 * <p>
 * Two laws bound it. A view that matches nothing by id falls back to the region rule - every placeholder in its region
 * gives way - because a leftover placeholder blocks every later save. And a slot that no arriving view claims is closed
 * by {@code ContentPane.pruneUnclaimedPlaceholders} once the application's registration pass knows the ids this session
 * will produce; a file cannot decide that, because at restore time no strategy or connection has registered yet.
 * <p>
 * In a run log a declaration that does not match, a preview that was never declared, and a prune that removed the wrong
 * slot all look like "the layout is not what I expected", which is why each path gets its own cell.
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
     * A view built the way the trading products build theirs - a dockable id that is a composite of the view class and
     * its model - and the law the whole declaration route rests on: that composite is produced by a STATIC taking the
     * model, so it can be named before the view exists. {@code ChartView.idFor}, {@code PointsOfInterestView.idFor} and
     * {@code PositionManagerView.idFor} are the product copies of this shape; the cell below pins that the two ends agree.
     */
    @NotThreadSafe
    private static final class IdDeclaredAheadTestModelView extends TestModelView {

        private final String modelId;

        private IdDeclaredAheadTestModelView(final String modelId) {
            super(new TestModel(modelId));
            this.modelId = modelId;
        }

        public static String idFor(final String modelId) {
            return IdDeclaredAheadTestModelView.class.getSimpleName() + " - " + TestModel.class.getSimpleName() + " - "
                    + modelId;
        }

        @Override
        public String getId() {
            return idFor(modelId);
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
     * The same three regions, declared as a product declares them: an id the arriving view will itself carry, plus the
     * region it opens in. An application never composes anything else - there is nothing else to compose.
     */
    private static List<PendingRegion> skeleton() {
        return List.of(new PendingRegion("chart", WorkingAreaLocation.Center),
                new PendingRegion("orderDetails", WorkingAreaLocation.East),
                new PendingRegion("positionManager", WorkingAreaLocation.South));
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
     * A placeholder named for a view that is not the one arriving has to leave the moment the region fills: otherwise it
     * sits there for the rest of the session, and while any placeholder is open no layout is saved at all. A placeholder
     * that a view DOES match by id takes the other path and is adopted, not removed - which is the normal case, and this
     * cell is the fallback.
     */
    @Test
    public void aDeclaredPlaceholderLeavesAsSoonAsItsRegionIsFilled() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion("eastForSomeoneElse", WorkingAreaLocation.East),
                        new PendingRegion("southForSomeoneElse", WorkingAreaLocation.South))));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("two regions stand in").hasSize(2);

        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the east placeholder is gone, the south one is still pending")
                .containsExactly("southForSomeoneElse");
        Assertions.assertThat(view("eastForSomeoneElse")).as("closed, not merely hidden").isNull();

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
     * The identity law the declaration route depends on, pinned where both ends are visible: the id a declaration names
     * and the id the view carries are produced by ONE static. A product that lets those two drift gets a preview nothing
     * ever fills - and the prune law then closes it, so the symptom is "the layout lost a panel", not a failure.
     */
    @Test
    public void aDeclaredIdIsTheIdTheViewItselfCarries() throws Exception {
        final IdDeclaredAheadTestModelView view = new IdDeclaredAheadTestModelView("model:x");
        Assertions.assertThat(view.getId())
                .as("the view's dockable id is the static's answer, not a second copy of the formula")
                .isEqualTo(IdDeclaredAheadTestModelView.idFor("model:x"));
        Assertions.assertThat(IdDeclaredAheadTestModelView.idFor("model:x"))
                .as("and it is a composite a product could not have guessed by hand")
                .startsWith("IdDeclaredAheadTestModelView - ");
    }

    /**
     * The arrival half, and the reason the declaration names a real id. Two spaces are reserved in one region; the view
     * that arrives carries the id of one of them, so it ADOPTS that space - and the placeholder waiting for the other
     * view must still be standing in afterwards. Without the id match the arriving view binds to nothing and the region
     * rule wipes BOTH: that is how a per-chart preview lost its sibling charts the moment the first chart opened.
     */
    @Test
    public void aViewDeclaredByItsOwnIdIsAdoptedWhereItsSpaceStood() throws Exception {
        startFromAnEmptyStation();
        final String mine = IdDeclaredAheadTestModelView.idFor("model:pm");
        final String sibling = IdDeclaredAheadTestModelView.idFor("model:alerts");
        final List<String> placed = EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion(mine, "Position Manager", WorkingAreaLocation.South, 2000),
                        new PendingRegion(sibling, "Trade Alerts", WorkingAreaLocation.South, 3000))));
        Assertions.assertThat(placed).as("both spaces reserved by their real ids").containsExactly(mine, sibling);
        final AView<?, ?> placeholder = view(mine);
        Assertions.assertThat(Boolean.valueOf(placeholder instanceof PlaceholderView))
                .as("the placeholder is on screen before the view arrives").isTrue();

        //what the framework stamped for the placeholder, so the restamp after adoption is a measured change and not
        //an assumption: the tab text, the hover text and the quiet glyph all belong to the reservation.
        final ContentPaneDockable reserved = (ContentPaneDockable) placeholder.getDockable();
        final String reservedTitle = reserved.getTitleText();
        final String reservedToolTip = reserved.getTitleToolTip();
        Assertions.assertThat(reservedTitle).as("the placeholder's tab shows its label, not the raw id")
                .isEqualTo("Position Manager");
        Assertions.assertThat(Boolean.valueOf(reserved.getTitleIcon() != null))
                .as("the placeholder stamps its own quiet glyph").isTrue();

        final IdDeclaredAheadTestModelView arriving = new IdDeclaredAheadTestModelView("model:pm");
        contentPane.showView(arriving, WorkingAreaLocation.South, false);

        Assertions.assertThat(Boolean.valueOf(contentPane.containsView(arriving))).as("the view is open").isTrue();
        Assertions.assertThat(view(mine))
                .as("the space is still open - it is now filled by the view itself, not closed and re-added")
                .isSameAs(arriving);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the sibling placeholder survives the arrival").containsExactly(sibling);
        //geometry read against the sibling, not against a pixel budget: the arriving view and the placeholder that is
        //still waiting share one leaf, so they have the same bounds. That is the proof the view landed where its space
        //was reserved rather than somewhere else in the frame.
        final Map<String, String> bounds = DockingTestMeasurements.sizesOf(view(sibling), arriving);
        Assertions.assertThat(bounds).as("both dockables measured").hasSize(2);
        final int[] siblingSize = DockingTestMeasurements.parse(bounds.get(sibling));
        final int[] mineSize = DockingTestMeasurements.parse(bounds.get(mine));
        Assertions.assertThat(mineSize[0]).as("one leaf, same width" + DockingTestMeasurements.describe(bounds))
                .isCloseTo(siblingSize[0], org.assertj.core.api.Assertions.within(1));
        Assertions.assertThat(mineSize[1]).as("one leaf, same height" + DockingTestMeasurements.describe(bounds))
                .isCloseTo(siblingSize[1], org.assertj.core.api.Assertions.within(1));
        //the identity law, stated where it is decided: the adopted dockable answers to the VIEW's id, so the layout file
        //records a name the next start can rebind - which is what made the invented prefix unnecessary
        Assertions.assertThat(arriving.getDockableUniqueId())
                .as("adoption keeps the arriving view's own dockable id")
                .isEqualTo(arriving.getId());
        //The claim the narrower mutation needs: not that a dockable with this id exists afterwards (a close-then-add
        //gives one too), but that it is the SAME object the placeholder held. That is what carries the split node, the
        //leaf and the tab position, and nothing else in the suite pins it.
        //the placeholder's OWN dockable, captured before the arrival: getDockable() on the handed-over placeholder
        //re-creates one (AView nulls its field in replaceView), so re-reading it here would compare against a fresh
        //object and the assertion would prove nothing.
        Assertions.assertThat(arriving.getDockable())
                .as("the placeholder's dockable object itself was handed over - adoption, not close and re-add")
                .isSameAs(reserved);
        //...and the chrome moved with it: a filled space must stop advertising the reservation.
        final ContentPaneDockable adopted = (ContentPaneDockable) arriving.getDockable();
        final String expectedTitle = arriving.getTitle() != null ? arriving.getTitle() : adopted.getUniqueId();
        Assertions.assertThat(adopted.getTitleText()).as("the tab text comes from the arriving view now")
                .isEqualTo(expectedTitle);
        Assertions.assertThat(adopted.getTitleText()).as("and is no longer the placeholder's label")
                .isNotEqualTo(reservedTitle);
        Assertions.assertThat(adopted.getTitleToolTip()).as("the hover text moved too")
                .isNotEqualTo(reservedToolTip);
        Assertions.assertThat(adopted.getTitleIcon()).as("the reservation glyph is gone with the reservation")
                .isSameAs(arriving.getIcon());
    }

    /**
     * The consequence of that identity rule, end to end: the view that filled a reserved space is saved under its own
     * id, and the next start restores that very slot as a placeholder waiting for it. Under a declared name the round
     * trip needed a refusal rule to keep the invented id out of the frame; with ids there is nothing invented to refuse.
     */
    @Test
    public void anAdoptedViewIsSavedUnderItsOwnIdAndComesBackAsASlot() throws Exception {
        startFromAnEmptyStation();
        final String mine = IdDeclaredAheadTestModelView.idFor("model:roundtrip");
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion(mine, "Position Manager", WorkingAreaLocation.South, 2000))));
        final IdDeclaredAheadTestModelView arriving = new IdDeclaredAheadTestModelView("model:roundtrip");
        contentPane.showView(arriving, WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the reserved space is filled").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-id-roundtrip", ".xml");
        Assertions.assertThat(layoutFile.delete()).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists()).as("a session with nothing pending does write").isTrue();
            Assertions.assertThat(Files.readFileToString(layoutFile)).contains(mine);

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            final AView<?, ?> restored = view(mine);
            Assertions.assertThat(restored).as("the view's id comes back as a reserved slot").isNotNull();
            Assertions.assertThat(Boolean.valueOf(restored instanceof PlaceholderView))
                    .as("it is a placeholder waiting for that view, named by the view's own id").isTrue();
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The negative of the binding rule, because a rule that matches everything binds nothing: a view whose id nothing
     * reserved has nothing to adopt, so its region's placeholders give way as they always did.
     */
    @Test
    public void aViewNothingWasDeclaredForStillDisplacesItsRegionsPlaceholders() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion(IdDeclaredAheadTestModelView.idFor("model:pm"),
                        WorkingAreaLocation.South, 2000),
                        new PendingRegion(IdDeclaredAheadTestModelView.idFor("model:alerts"),
                                WorkingAreaLocation.South, 3000))));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("two spaces reserved in one region").hasSize(2);

        contentPane.showView(new IdKeepingTestModelView("somethingElse"), WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("nothing matches that id, so the region gives way as before").isEmpty();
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
                .containsExactly("southFirst", "southSecond", "positionManager", "alerts");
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
                .as("one placeholder per space, not two").containsExactlyInAnyOrder("chart", "details");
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
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion("chart", WorkingAreaLocation.Center),
                        new PendingRegion("details", WorkingAreaLocation.East),
                        new PendingRegion("manager", WorkingAreaLocation.South))));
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
    private static long absoluteDelta(final long a, final long b) {
        return a >= b ? a - b : b - a;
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
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion("c", WorkingAreaLocation.Center),
                        new PendingRegion("e", WorkingAreaLocation.East),
                        new PendingRegion("s", WorkingAreaLocation.South))));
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
     * A placeholder id is a real dockable id, and a real dockable id is an internal composite
     * ({@code TradingChartView - ChartViewImpl - main - INV_PeakSearch - IB}). So the declaration carries a label for
     * presentation, and the id stays the binding key untouched. This is presentation only, which is what makes it safe to
     * pin - and the fallback matters too: a restored layout has no label, since the file records ids alone, so those
     * spaces must still read as words rather than as the composite.
     */
    @Test
    public void aPlaceholderShowsItsLabelAndBindsByItsId() throws Exception {
        Assertions.assertThat(PlaceholderView.displayName("chart")).as("a single word is capitalised").isEqualTo("Chart");
        Assertions.assertThat(PlaceholderView.displayName("Order Details"))
                .as("a phrase stays a phrase").isEqualTo("Order Details");
        Assertions.assertThat(PlaceholderView.displayName("orderDetails"))
                .as("a camel-case id becomes two words").isEqualTo("Order Details");
        Assertions.assertThat(PlaceholderView.displayName("Position-Manager"))
                .as("a dash is a word boundary").isEqualTo("Position Manager");
        Assertions.assertThat(PlaceholderView.displayName("TradingChartView - ChartViewImpl - main"))
                .as("a composite id is still readable - the humanised form is the fallback, not an error")
                .isEqualTo("Trading Chart View Chart View Impl Main");

        final String compositeId = "PointsOfInterestView - OrderDetailsPointsOfInterest - main - INV_PeakSearch - IB";
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion(compositeId, "Order Details", WorkingAreaLocation.East))));
        final PlaceholderView placeholder = (PlaceholderView) view(compositeId);
        Assertions.assertThat(placeholder).as("the placeholder is bound by the arriving view's id").isNotNull();
        Assertions.assertThat(placeholder.getDockableUniqueId())
                .as("presentation does not change the binding key").isEqualTo(compositeId);
        Assertions.assertThat(placeholder.getTitle()).as("the tab reads the label").isEqualTo("Order Details");

        final javax.swing.JPanel panel = placeholder.getComponent();
        Assertions.assertThat(panel.isFocusable()).as("a reserved space must not take focus").isFalse();
        final java.util.List<String> texts = new java.util.ArrayList<>();
        collectText(panel, texts);
        Assertions.assertThat(texts).as("the space names what will arrive, and prints no internal composite")
                .containsExactly("Order Details", "waiting for this view");
        Assertions.assertThat(String.join(" ", texts)).doesNotContain("PointsOfInterestView");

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

        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager()
                .preparePlaceholders(List.of(new PendingRegion("late", WorkingAreaLocation.East))));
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
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion("chart", WorkingAreaLocation.Center),
                        new PendingRegion("details", WorkingAreaLocation.East))));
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
     * The experiment the "the walk may also close a restored slot" follow-on hinges on: does closing a placeholder
     * that came from a saved file cost the geometry the file recorded? {@code MissingCDockableStrategy.STORE} says
     * the location stays stored for a missing dockable - the very mechanism that made a displaced placeholder's
     * record reappear in every later file - so a dockable arriving later under the same id should take its place
     * back. Measured against a hand-moved divider, never against the programmed default: if the two agree, the
     * assertion proves nothing.
     */
    @Test
    public void aPrunedRestoredSlotGivesItsRecordedPlaceBackWhenTheViewArrives() throws Exception {
        startFromAnEmptyStation();
        //a layout the fixture itself wrote, with the east column made deliberately narrow by hand
        showAppViews();
        final File layoutFile = File.createTempFile("client-swing-pruned-restore", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String saved = Files.readFileToString(layoutFile);
            final Pattern pattern = Pattern.compile("divider=\"([0-9.]+)\"");
            final Matcher matcher = pattern.matcher(saved);
            final StringBuffer edited = new StringBuffer(saved.length());
            int moved = 0;
            while (matcher.find()) {
                if (Double.parseDouble(matcher.group(1)) > 0.5D) {
                    matcher.appendReplacement(edited, "divider=\"0.2\"");
                    moved++;
                }
            }
            matcher.appendTail(edited);
            Assertions.assertThat(Integer.valueOf(moved)).as("the saved layout has a wide split to move")
                    .isGreaterThan(Integer.valueOf(0));
            Assertions.assertThat(Files.writeStringToFileIfDifferent(layoutFile, edited.toString()))
                    .as("the hand edit reaches the file").isTrue();

            //what the programmed region alone gives this panel: without this baseline the comparison below could
            //be measuring the hand edit against itself, and "it came back where the file put it" would prove
            //nothing at all
            startFromAnEmptyStation();
            contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
            contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
            final Map<String, String> programmed = DockingTestMeasurements.sizesOf(view("orderDetails"),
                    view("chart"));
            final long programmedArea = areaOf(programmed.get("orderDetails"));

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            final AView<?, ?> slot = view("orderDetails");
            Assertions.assertThat(Boolean.valueOf(slot instanceof PlaceholderView))
                    .as("the restored slot waits as a placeholder").isTrue();
            final Map<String, String> asSlot = DockingTestMeasurements.sizesOf(view("orderDetails"),
                    view("chart"));
            Assertions.assertThat(asSlot).as("the hand-tuned geometry is on screen before anything is pruned")
                    .hasSize(2);
            Assertions.assertThat(Long.valueOf(absoluteDelta(areaOf(asSlot.get("orderDetails")),
                    programmedArea)))
                    .as("the recorded slot is measurably unlike the programmed placement (file "
                            + asSlot.get("orderDetails") + ", programmed " + programmed.get("orderDetails") + ")")
                    .isGreaterThan(Long.valueOf(SETTLE_AREA_TOLERANCE_PX2));

            //close it as the walk would: the slot is not in the plan, and the session owns it through the restore
            final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
            planned.add("chart");
            final java.util.Set<String> owned = ILockCollectionFactory.getInstance(false).newLinkedSet();
            owned.add("orderDetails");
            final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                    () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, owned)));
            Assertions.assertThat(dropped).as("the restored, unplanned slot closes").isEqualTo(Integer.valueOf(1));
            Assertions.assertThat(view("orderDetails")).as("it is gone from the frame").isNull();

            //and now the view that owns that id arrives - late, after the slot was closed
            contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
            EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
            final Map<String, String> afterArrival = DockingTestMeasurements.sizesOf(view("orderDetails"),
                    view("chart"));
            Assertions.assertThat(afterArrival).as("both dockables measured after the arrival").hasSize(2);
            //the claim under test: the arriving view sits where the FILE put the slot, not where the enum would
            final long slotArea = areaOf(asSlot.get("orderDetails"));
            final long arrivedArea = areaOf(afterArrival.get("orderDetails"));
            Assertions.assertThat(Long.valueOf(absoluteDelta(arrivedArea, programmedArea)))
                    .as("the arrived view did NOT simply land where the programmed enum would have put it")
                    .isGreaterThan(Long.valueOf(SETTLE_AREA_TOLERANCE_PX2));
            Assertions.assertThat(arrivedArea)
                    .as("the pruned slot's recorded place came back (slot " + asSlot.get("orderDetails")
                            + ", arrived " + afterArrival.get("orderDetails") + ")")
                    .isCloseTo(slotArea, org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The declared half of the reclaim law. The restored case has its own experiment cell; this one asks what closing
     * a preview the WALK made costs when the view arrives later, or when the session simply re-plans - because the
     * prune is only safe if the place is not lost. It is not: {@code STORE} keeps a closed dockable's location under
     * its id, so the record survives into the file and the next start restores the slot. Measured, not assumed: the
     * gate arm {@code store-purged} (the same line setting {@code PURGE} instead of {@code STORE}) turns this red.
     */
    @Test
    public void aPrunedDeclaredPreviewStillKeepsItsRecordForALateArrival() throws Exception {
        startFromAnEmptyStation();
        final String late = "PositionManagerView - Position Manager - INV_X - B[1_0]";
        final List<String> placed = EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("chart", WorkingAreaLocation.Center, 1000),
                        new PendingRegion(late, "Position Manager", WorkingAreaLocation.South, 2000))));
        Assertions.assertThat(placed).as("both spaces previewed").containsExactly("chart", late);
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);

        //the next pass no longer plans [late]; it is the walk's own preview, so the provenance filter lets it go
        final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        planned.add("chart");
        final java.util.Set<String> owned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        owned.add("chart");
        owned.add(late);
        final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, owned)));
        Assertions.assertThat(dropped).as("the stale preview closes").isEqualTo(Integer.valueOf(1));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("nothing stands in the frame any more").isEmpty();

        final File layoutFile = File.createTempFile("client-swing-pruned-declared", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(Boolean.valueOf(layoutFile.isFile()))
                    .as("with no preview open the session can persist again").isTrue();
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            Assertions.assertThat(layoutManager().getRestoredPlaceholderIds())
                    .as("the pruned preview's place came back in the file as a slot for the next start")
                    .contains(late);
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The ghost the live witness caught, and the law that closes it now that ids carry no mark. A placeholder a real
     * view displaces is closed, but the framework keeps its location stored ({@code CControl}' own javadoc on
     * {@code removeDockable} says so while {@code MissingCDockableStrategy.STORE} is in force), so the file saved at
     * exit carries those records next to the real views - and the next start reopens them as tabs nothing can fill
     * (witnessed live: the file restored "for [8] dockables" when only five names are real).
     * <p>
     * A declared id looks exactly like a real one, so the read side cannot tell them apart: at restore time no strategy
     * or connection has registered yet, and "not yet" and "never" are the same sentence from where the file is read.
     * The law therefore lives with the pass that DOES know - the application's declaration walk - and it is
     * provenance-scoped: it closes the previews it made and no longer plans, and leaves a file's slots to the views that
     * have yet to register.
     */
    @Test
    public void aPreviewTheWalkNoLongerPlansIsClosedAndTheSaveGuardClears() throws Exception {
        startFromAnEmptyStation();
        final String stale = "TradingChartView - ChartViewImpl - main - INV_OldStrategy - IB";
        final List<String> placed = EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("chart", WorkingAreaLocation.Center, 1000),
                        new PendingRegion("orderDetails", WorkingAreaLocation.East, 1000),
                        new PendingRegion(stale, WorkingAreaLocation.East, 1001))));
        Assertions.assertThat(placed).as("three previews placed").containsExactly("chart", "orderDetails", stale);

        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the two claimed previews were adopted; the stale one still stands in")
                .containsExactly(stale);

        final File blocked = File.createTempFile("client-swing-stale-blocks-save", ".xml");
        Assertions.assertThat(Boolean.valueOf(blocked.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(blocked));
            Assertions.assertThat(Boolean.valueOf(blocked.isFile()))
                    .as("one stale preview is enough to refuse every later save - which is why it has to go").isFalse();
        } finally {
            blocked.delete();
        }

        //the next pass of the walk: the strategy that owned [stale] is gone, so the plan no longer names it
        final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        planned.add("chart");
        planned.add("orderDetails");
        final java.util.Set<String> declared = ILockCollectionFactory.getInstance(false).newLinkedSet();
        declared.add("chart");
        declared.add("orderDetails");
        declared.add(stale);
        final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, declared)));
        Assertions.assertThat(dropped).as("exactly the stale preview goes").isEqualTo(Integer.valueOf(1));
        Assertions.assertThat(view(stale)).as("closed, not merely hidden").isNull();
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("nothing is pending now").isEmpty();

        final File written = File.createTempFile("client-swing-after-prune", ".xml");
        Assertions.assertThat(Boolean.valueOf(written.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(written));
            Assertions.assertThat(Boolean.valueOf(written.isFile()))
                    .as("with its own leftovers closed, the session can persist the arrangement again").isTrue();
        } finally {
            written.delete();
        }
    }

    /**
     * What a restore hands the declaration walk: the ids it pre-created, so the walk can close the ones this session
     * will not fill. Pinned apart from the prune itself, because the two halves fail differently - a lost provenance
     * set leaves stale tabs on screen and blocks saves forever, while an over-broad set closes the user's slots.
     */
    @Test
    public void aRestoreRemembersTheSlotsItPreCreated() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File layoutFile = File.createTempFile("client-swing-restored-provenance", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            final java.util.Set<String> restored = layoutManager().getRestoredPlaceholderIds();
            Assertions.assertThat(restored)
                    .as("the file's own ids, which the walk may now close when this session will not fill them")
                    .contains("chart", "orderDetails", "positionManager", "alerts", "strategyDetails");
            //the snapshot is a copy: a caller building its prune set must not be able to edit the library's record
            restored.clear();
            Assertions.assertThat(layoutManager().getRestoredPlaceholderIds())
                    .as("clearing the caller's copy does not clear the library's set").isNotEmpty();
            //and a declaration route owns only what it declared - the two provenances stay separate
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                    List.of(new PendingRegion("declaredByTheWalk", WorkingAreaLocation.North))));
            Assertions.assertThat(layoutManager().getRestoredPlaceholderIds())
                    .as("a declaration does not enter the restore's set, and the restore's set still names the"
                            + " file's own ids")
                    .doesNotContain("declaredByTheWalk").contains("chart");
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The guard's two kinds of open placeholder, separated. A preview the walk declared stands for a view that has not
     * arrived, so the frame is genuinely half-built and the save must wait. A slot the file itself restored IS the
     * arrangement: a session that restores a long-lived file and registers nothing would otherwise be unable to save
     * ever again (measured live today: restored [51] slots, every later save refused, the file frozen).
     */
    @Test
    public void aRestoredSlotNeverBlocksASaveWhileADeclaredPreviewDoes() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File written = File.createTempFile("client-swing-restored-save", ".xml");
        Assertions.assertThat(Boolean.valueOf(written.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(written));
            Assertions.assertThat(Boolean.valueOf(written.isFile())).as("baseline save lands").isTrue();

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(written));
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("the restore pre-created the file's slots as placeholders").isNotEmpty();
            final File again = File.createTempFile("client-swing-restored-save-again", ".xml");
            Assertions.assertThat(Boolean.valueOf(again.delete())).isTrue();
            try {
                EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(again));
                Assertions.assertThat(Boolean.valueOf(again.isFile()))
                        .as("a frame whose placeholders all came from the file is the arrangement, not a half-built one")
                        .isTrue();
                Assertions.assertThat(again.length()).as("and it re-emits them at a comparable size")
                        .isGreaterThan(Integer.valueOf(1000));
            } finally {
                again.delete();
            }

            //now the other provenance: a preview this session declared for a view it has not opened
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                    List.of(new PendingRegion("aPreviewOfSomethingNotArrivingYet", WorkingAreaLocation.North))));
            final File blocked = File.createTempFile("client-swing-preview-blocks-save", ".xml");
            Assertions.assertThat(Boolean.valueOf(blocked.delete())).isTrue();
            try {
                EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(blocked));
                Assertions.assertThat(Boolean.valueOf(blocked.isFile()))
                        .as("a declared preview still refuses the save - that frame is genuinely incomplete").isFalse();
            } finally {
                blocked.delete();
            }
        } finally {
            written.delete();
        }
    }

    /**
     * The library, not the application, is now the book of what a session declared: every route that places a
     * placeholder goes through {@code preparePlaceholders}, so a re-planning walk can name its own leftovers without
     * keeping a second list - which matters precisely because a listener can now reserve its own space outside the
     * walk (the lock order forbids calling the walk from inside a listener's monitor).
     */
    @Test
    public void everyDeclarationRouteRegistersItsOwnIds() throws Exception {
        startFromAnEmptyStation();
        //The book is session-wide, so a cell can never assert it is empty - another cell declared something earlier in
        //the same JVM. What is pinned is the DELTA for ids this cell owns, which is also the shape a production walk
        //sees: it asks "is this mine", not "is this book empty".
        final String byListener = "reservedByAListenerAtItsArrival.declaredCell";
        final String byWalk = "reservedByAWalk.declaredCell";
        final java.util.Set<String> before = layoutManager().getDeclaredPlaceholderIds();
        Assertions.assertThat(Boolean.valueOf(!before.contains(byListener) && !before.contains(byWalk)))
                .as("these two ids are this cell's own").isTrue();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion(byListener, "Position Manager", WorkingAreaLocation.South, 1000))));
        Assertions.assertThat(layoutManager().getDeclaredPlaceholderIds())
                .as("the low-level placer registers what it placed, whoever called it")
                .contains(byListener);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion(byWalk, "Position Manager", WorkingAreaLocation.East, 2000))));
        Assertions.assertThat(layoutManager().getDeclaredPlaceholderIds())
                .as("and so does the declaration route the walk uses")
                .contains(byWalk);
        //a declared id is reclaimable by a caller that names the declared set - which is what makes a reservation that
        //never got its view cheap rather than permanent
        final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        final java.util.Set<String> owned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        owned.addAll(layoutManager().getDeclaredPlaceholderIds());
        planned.addAll(before);   //whatever ANOTHER cell declared stays planned - this cell only claims its own
        final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, owned)));
        Assertions.assertThat(dropped).as("both previews are the session's own, and an empty plan closes them")
                .isEqualTo(Integer.valueOf(2));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("nothing this cell declared is left standing")
                .doesNotContain(byListener, byWalk);
    }

    /**
     * A restored slot arrives labelled with its own composite key, because the file records ids. The declaration that
     * knows the friendly word has to be able to fix that WITHOUT re-placing the space (which would stack a second
     * placeholder), so a re-ask restates the standing one. Pinned here because the symptom is user-visible and the
     * filter that protects against stacking is exactly what would otherwise hide the label.
     */
    @Test
    public void aReAskGivesARestoredSlotItsFriendlyLabel() throws Exception {
        //A composite id, because displayName() humanises a simple one into exactly the label a declaration would carry -
        //with "positionManager" the before/after halves of this cell would be the same string.
        final String composite = "PositionManagerView - Position Manager - INV_X - B[1_0]";
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion(composite, null, WorkingAreaLocation.South, 2000))));
        //close it as a re-plan would: this is how a placeholder reaches a layout file as a record rather than as a
        //live child, which is the state a later start restores without any friendly word to show
        final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        final java.util.Set<String> owned = layoutManager().getDeclaredPlaceholderIds();
        final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, owned)));
        Assertions.assertThat(dropped).as("the preview is the session's own, so the re-plan closes it")
                .isEqualTo(Integer.valueOf(1));
        final File layoutFile = File.createTempFile("client-swing-relabel", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            final AView<?, ?> slot = view(composite);
            Assertions.assertThat(Boolean.valueOf(slot instanceof PlaceholderView))
                    .as("the record came back as a slot waiting for its id").isTrue();
            final ContentPaneDockable slotDockable = (ContentPaneDockable) slot.getDockable();
            Assertions.assertThat(slotDockable.getTitleText())
                    .as("a restored slot carries a rendering of its id, because the file knows nothing else")
                    .isNotEqualTo("Position Manager");
            final int before = contentPane.getOpenPlaceholderIds().size();

            //the next declaration pass: it knows the word the arriving tab will carry
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                    List.of(new PendingRegion(composite, "Position Manager", WorkingAreaLocation.South, 2000))));
            Assertions.assertThat(Integer.valueOf(contentPane.getOpenPlaceholderIds().size()))
                    .as("and it did not stack a second placeholder on the standing space")
                    .isEqualTo(Integer.valueOf(before));
            Assertions.assertThat(((PlaceholderView) view(composite)).getTitle())
                    .as("the standing space took the label the declaration knows").isEqualTo("Position Manager");
            Assertions.assertThat(slotDockable.getTitleText()).as("and so did its tab")
                    .isEqualTo("Position Manager");
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }
    /**
     * The licence bound that the adoption path must not break: a batch of previews that all drain by ADOPTION leaves no
     * licence behind, so a later arrival by the fallback route cannot re-deploy the station and flatten the dividers
     * the user moved.
     */
    @Test
    public void aBatchThatDrainsByAdoptionLeavesNoRegionRepairLicence() throws Exception {
        startFromAnEmptyStation();
        final List<String> placed = EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("chart", WorkingAreaLocation.Center, 1000),
                        new PendingRegion("positionManager", "Position Manager", WorkingAreaLocation.South, 2000))));
        Assertions.assertThat(placed).as("both spaces previewed").containsExactly("chart", "positionManager");
        Assertions.assertThat(Boolean.valueOf(contentPane.isSkeletonMode()))
                .as("the batch armed the licence, as designed").isTrue();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("both reservations adopted").isEmpty();
        Assertions.assertThat(Boolean.valueOf(contentPane.isSkeletonMode()))
                .as("adoption withdraws the licence - a later fallback arrival must not re-deploy the station")
                .isFalse();
    }

    /**
     * The prune may not close a space the session is in the middle of filling. A caller that cannot name the id as
     * planned has to be able to say so - which is why the planned set, not the declared set, is the exemption.
     */
    @Test
    public void aPlannedReservationSurvivesAReclaimingPass() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(
                List.of(new PendingRegion("arrivingShortly", WorkingAreaLocation.South))));
        final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        planned.add("arrivingShortly");
        final java.util.Set<String> owned = layoutManager().getDeclaredPlaceholderIds();
        Assertions.assertThat(owned).as("the declaration registered its own id").contains("arrivingShortly");
        final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, owned)));
        Assertions.assertThat(dropped).as("planned, so it stays - this is the in-flight arrival's window")
                .isEqualTo(Integer.valueOf(0));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("still reserved").containsExactly(
                "arrivingShortly");
    }

    /**
     * The three negatives, because a prune that prunes nothing and a prune that purges the frame look identical in a
     * run log: a slot the walk never declared - which is every slot a restored layout made for a view that has not
     * registered yet - stays reserved; a re-ask that still plans everything drops nothing; and a caller that cannot name
     * both sets changes nothing at all.
     */
    @Test
    public void pruneNeverClosesASlotItDidNotDeclare() throws Exception {
        startFromAnEmptyStation();
        //three spaces, three provenances: one the walk declared and still plans, one it declared and no longer
        //plans, and one the FILE alone made - for a view this session has not registered yet, which from where the
        //prune sits looks exactly like a ghost
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion("plannedAndDeclared", WorkingAreaLocation.Center),
                        new PendingRegion("declaredButStale", WorkingAreaLocation.East),
                        new PendingRegion("fromTheFileOnly", WorkingAreaLocation.South))));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("three slots reserved")
                .containsOnly("plannedAndDeclared", "declaredButStale", "fromTheFileOnly");

        final java.util.Set<String> planned = ILockCollectionFactory.getInstance(false).newLinkedSet();
        planned.add("plannedAndDeclared");
        final java.util.Set<String> walkDeclarations = ILockCollectionFactory.getInstance(false).newLinkedSet();
        walkDeclarations.add("plannedAndDeclared");
        walkDeclarations.add("declaredButStale");
        final Integer dropped = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, walkDeclarations)));
        Assertions.assertThat(dropped)
                .as("exactly one goes: the walk's own unplanned preview. The count is the whole point - a filter" +
                        " that ignores provenance would take two")
                .isEqualTo(Integer.valueOf(1));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the planned slot stays because it is planned, and the file's slot stays because the walk never"
                        + " made it")
                .containsOnly("plannedAndDeclared", "fromTheFileOnly");
        Assertions.assertThat(view("declaredButStale")).as("the stale preview is closed, not hidden").isNull();

        Integer refused = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(null, walkDeclarations)));
        Assertions.assertThat(refused).as("no plan named is not the same as an empty plan").isZero();
        refused = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.pruneUnclaimedPlaceholders(planned, null)));
        Assertions.assertThat(refused).as("no provenance named is not the same as nothing declared").isZero();
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("the frame survives every refusal")
                .containsOnly("plannedAndDeclared", "fromTheFileOnly");

        final Integer cleared = EventDispatchThreadUtil.invokeAndWait(
                () -> Integer.valueOf(contentPane.removeOpenPlaceholders()));
        Assertions.assertThat(cleared).as("the explicit verb for closing every preview still works")
                .isEqualTo(Integer.valueOf(2));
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
        final String compositeId = "PointsOfInterestView - OrderDetailsPointsOfInterest - main - INV_PeakSearch - IB";
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(
                List.of(new PendingRegion(compositeId, "Order Details", WorkingAreaLocation.East))));
        final PlaceholderView placeholder = (PlaceholderView) view(compositeId);
        Assertions.assertThat(placeholder).as("the placeholder is open").isNotNull();

        final String description = placeholder.getDescription();
        Assertions.assertThat(description).as("the reservation sentence names the label and the id a support"
                + " question needs").contains("Order Details").contains(compositeId);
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
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager()
                .preparePlaceholders(List.of(new PendingRegion("chart", WorkingAreaLocation.Center))));
        final PlaceholderView placeholder = (PlaceholderView) view("chart");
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
     * all of them load-bearing: the planned id itself (the same identity {@code showView} adopts on), the region as a
     * fallback (because a slot restored from a file carries an id this session has not planned yet), and the negative
     * case that keeps this from opening something into a region the user is already using for real views.
     */
    @Test
    public void aRegistrationCanAskWhetherItsSpaceIsAlreadyPreviewed() throws Exception {
        startFromAnEmptyStation();
        final String planned = "PointsOfInterestView - OrderDetailsPointsOfInterest - main - INV_X - IB";
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager()
                .preparePlaceholders(List.of(new PendingRegion(planned, "Order Details", WorkingAreaLocation.East))));

        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(planned, WorkingAreaLocation.East)))
                .as("the planned id answers the question directly").isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor("somethingElse", WorkingAreaLocation.East)))
                .as("and the region answers it even when the id does not match, which is the case for a slot the file"
                        + " recorded under another session's id").isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor("somethingElse", WorkingAreaLocation.South)))
                .as("but never for a region nothing is standing in for").isFalse();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(null, WorkingAreaLocation.East)))
                .as("a null id asks by region only").isTrue();

        //and once the region holds a real view, the question must answer no: a second arriving view is not a preview to
        //fill, and opening on this rule must not turn into opening on every registration forever
        contentPane.showView(new IdKeepingTestModelView("aViewNothingReservedFor"), WorkingAreaLocation.East, false);
        Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                .as("the placeholder was displaced by the arriving view").doesNotContain(planned);
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor("somethingElse", WorkingAreaLocation.East)))
                .as("no placeholder left in that region").isFalse();
    }


    /**
     * The retired-spelling migration, end to end. {@code pending:…} ids were written by this library's old placeholder
     * naming; no build since can produce one (an id begins at a Java simple name, no colon; composites join with
     * " - "), so a slot in that spelling can never be claimed - yet the live witness measured those records cycling
     * through EVERY save of a session. {@code restoreLayout} now forgets them before the framework ever reads them:
     * the next ordinary save drops them from the store, and the store file itself is never rewritten off the save path.
     * The seed is injected into a framework-written file (production shape: the current session never saw the ghost -
     * declaring one in-test would re-seed the framework's location memory directly, which is exactly how the records
     * accumulate across generations). The keeper id pins the scoping: a real composite whose colon sits mid-id keeps
     * everything untouched.
     */
    @Test
    public void aRetiredSpellingGhostIsForgottenAndNeverComesBack() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File seeded = File.createTempFile("client-swing-retired-seed", ".xml");
        Assertions.assertThat(Boolean.valueOf(seeded.delete())).isTrue();
        final File again = File.createTempFile("client-swing-retired-after", ".xml");
        Assertions.assertThat(Boolean.valueOf(again.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(seeded));
            final StringBuilder edited = new StringBuilder(Files.readFileToString(seeded));
            final int at = edited.indexOf("<children>");
            Assertions.assertThat(Boolean.valueOf(at >= 0)).as("the framework's own file has a children block").isTrue();
            edited.insert(at + "<children>".length(),
                    "\n\t\t\t\t\t\t<child key=\"single pending:ghost\" location=\"true\" root=\"ContentPaneView\">" +
                    "\n\t\t\t\t\t\t\t<location>\n\t\t\t\t\t\t\t\t<property factory=\"SplitDockPlaceholderProperty\">" +
                    "\n\t\t\t\t\t\t\t\t\t<placeholder>dock.single.pending\\:ghost</placeholder>\n\t\t\t\t\t\t\t\t\t<backup-path>" +
                    "\n\t\t\t\t\t\t\t\t\t\t<node id=\"90001\" location=\"TOP\" size=\"0.7\"/>" +
                    "\n\t\t\t\t\t\t\t\t\t\t<node id=\"90002\" location=\"LEFT\" size=\"0.7\"/>" +
                    "\n\t\t\t\t\t\t\t\t\t\t<leaf id=\"90003\"/>\n\t\t\t\t\t\t\t\t\t</backup-path>" +
                    "\n\t\t\t\t\t\t\t\t</property>\n\t\t\t\t\t\t\t</location>\n\t\t\t\t\t\t</child>");
            Assertions.assertThat(Boolean.valueOf(Files.writeStringToFileIfDifferent(seeded, edited.toString())))
                    .as("the ghost generation is injected into the framework's own file").isTrue();
            Assertions.assertThat(Files.readFileToString(seeded))
                    .contains("single pending:ghost", "dock.single.pending\\:ghost");

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(seeded));
            Assertions.assertThat(layoutManager().getRestoredPlaceholderIds())
                    .as("the ghost is never pre-created as a slot for this session")
                    .doesNotContain("pending:ghost");

            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(again));
            final String outXml = Files.readFileToString(again);
            Assertions.assertThat(outXml).as("the framework never acquired the record, so the next save cannot re-emit it")
                    .doesNotContain("pending:ghost", "pending\\:ghost", "single pending:");
            Assertions.assertThat(outXml).as("the session's real ids still round trip")
                    .contains("chart", "positionManager", "alerts");
        } finally {
            Files.deleteQuietly(seeded);
            Files.deleteQuietly(again);
        }
    }

    @Test
    public void aCompositeSizedLabelIsCappedForTheTabAndWrappedForTheBody() throws InterruptedException {
        //measured 2026-12-19 01:1x on a colleague's live session: two east tabs carrying composite-id titles
        //collapsed the stacked leaf to an ~18 px sliver although the file recorded a 0.30 split - a tab is
        //sized by its title, so the tab caps and the body wraps instead of clipping.
        final String composite = "TradingChartView - ChartViewImpl - Support Reverse ( FIVE MINS) - INV_PerformanceTraderInnerStrategy"
                + " - AVirtualDelegateBroker[AVirtualDelegateBroker[IBTRADES_HistoricalVirtualRun_PT:TESIBIQ_1:DEFAULT]]";
        final String humanised = PlaceholderView.displayName(composite);
        Assertions.assertThat(humanised.length()).as("the probe string really is tab-collapsing").isGreaterThan(120);
        Assertions.assertThat(PlaceholderView.capForTab(humanised))
                .as("tab title bounded, with the ellipsis saying the rest exists")
                .hasSize(PlaceholderView.TAB_TITLE_MAX_CHARS)
                .endsWith("\u2026");
        Assertions.assertThat(PlaceholderView.capForTab("Trade Alerts")).isEqualTo("Trade Alerts");
        Assertions.assertThat(PlaceholderView.bodyText("Trade Alerts")).as("short names stay plain text")
                .isEqualTo("Trade Alerts");
        final String body = PlaceholderView.bodyText(humanised);
        Assertions.assertThat(body).as("the full name stays readable in the body, not clipped at the panel edge")
                .startsWith("<html").contains(humanised);
        final PlaceholderView space = new PlaceholderView(composite, humanised);
        Assertions.assertThat(space.getTitle()).isEqualTo(PlaceholderView.capForTab(humanised));
        Assertions.assertThat(space.getDescription()).as("hover text keeps the whole id on purpose")
                .contains(composite);
        //the call site, not just the helper: the frame the placeholder builds must carry the wrapped label.
        //AView.getComponent() builds through initComponent on the EDT; the label walk happens after.
        final java.awt.Container panel = space.getComponent();
        final java.util.List<javax.swing.JLabel> labels = new java.util.ArrayList<>();
        final java.util.Deque<java.awt.Container> stack = new java.util.ArrayDeque<>();
        stack.push(panel);
        while (!stack.isEmpty()) {
            final java.awt.Container cur = stack.pop();
            for (final java.awt.Component child : cur.getComponents()) {
                if (child instanceof java.awt.Container) {
                    stack.push((java.awt.Container) child);
                }
                if (child instanceof javax.swing.JLabel) {
                    labels.add((javax.swing.JLabel) child);
                }
            }
        }
        boolean wrappedBodyFound = false;
        for (final javax.swing.JLabel label : labels) {
            final String text = String.valueOf(label.getText());
            if (text.startsWith("<html") && text.contains(humanised)) {
                wrappedBodyFound = true;
            }
        }
        Assertions.assertThat(wrappedBodyFound).as("the body label goes through bodyText, not the raw name").isTrue();

        //the rendered bound: the html width attribute gives exactly 320 px (the CSS style form rendered 416 px)
        int renderedWidth = -1;
        for (final javax.swing.JLabel label : labels) {
            final String text = String.valueOf(label.getText());
            if (text.startsWith("<html") && text.contains(humanised)) {
                renderedWidth = label.getPreferredSize().width;
            }
        }
        Assertions.assertThat(renderedWidth).as("the wrapped body is bounded to its 320 px column")
                .isGreaterThan(0).isLessThanOrEqualTo(340);
        //html entities: tag-like < and & in a label/id are escaped before the markup wraps them
        final String taggy = PlaceholderView.bodyText("x<y&zabcdefghijklmnopqrstuvwxyz0123456789");
        Assertions.assertThat(taggy).as("escaped before wrapping").startsWith("<html")
                .doesNotContain("<y").contains("x&lt;y&amp;z");
        final PlaceholderView tags = new PlaceholderView("id<x>", "label&<tag>");
        Assertions.assertThat(tags.getDescription()).as("the tooltip is html-ified downstream - escape at the source")
                .doesNotContain("<tag>").contains("&lt;tag&gt;").contains("&amp;").doesNotContain("<x>");
        //restateLabel re-renders the BODY through bodyText and the tooltip through description(), from the new name
        final String renamed = "Position Manager View Position Manager INV Performance Trader Outer Strategy IBTRADES";
        EventDispatchThreadUtil.invokeAndWait(() -> {
            space.restateLabel(renamed);
        });
        boolean restatedBody = false;
        for (final javax.swing.JLabel label : labels) {
            final String text = String.valueOf(label.getText());
            if (text.startsWith("<html") && text.contains(renamed)) {
                restatedBody = true;
            }
        }
        Assertions.assertThat(restatedBody).as("restateLabel rebuilds the body label through bodyText").isTrue();
        Assertions.assertThat(space.getDescription()).as("the tooltip sentence is recomputed from the new label")
                .contains(renamed);
    }
    @Test
    public void theInitialSkeletonComposesTheProgrammedRegionsWhateverPassesTheRegistrationsArriveIn() throws Exception {
        //measured 2026-12-20: the production walk declares in SEVERAL passes - the views of the first strategy models
        //(east POIs, south position manager/alerts) before any chart listener exists, then the charts. Asked in that
        //order the framework leaves the centre taking the full width and the sides a tab-height strip (chart 1006x637,
        //the rest 1006x0 offline in this fixture) - while the chart-first baseline measures 700x450 / 296x450 / 1006x175.
        //The re-compose after each pass while the skeleton licence stands puts the programmed regions back in
        //ContentPane's canonical order (centre first, then the sides), so the initial layout no longer depends on when
        //the registrations arrive.
        startFromAnEmptyStation();
        showAppViews();
        final Map<String, String> baseline = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(baseline).as("five views placed with no placeholders in the way").hasSize(5);

        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(List.of(
                new PendingRegion("orderDetails", WorkingAreaLocation.East),
                new PendingRegion("strategyDetails", WorkingAreaLocation.East),
                new PendingRegion("positionManager", WorkingAreaLocation.South),
                new PendingRegion("alerts", WorkingAreaLocation.South))));
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(List.of(
                new PendingRegion("chart", WorkingAreaLocation.Center))));
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());

        final Map<String, String> skeleton = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(skeleton).as("the skeleton places all five spaces").hasSize(5);
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(skeleton.get(id)))
                    .as("[" + id + "] keeps the programmed area after the late pass (without " + baseline.get(id)
                            + ", with " + skeleton.get(id) + ")")
                    .isCloseTo(areaOf(baseline.get(id)), org.assertj.core.api.Assertions.within(40_000L));
        }
        showAppViews();
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());
        final Map<String, String> adopted = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(adopted.get(id)))
                    .as("[" + id + "] keeps its area through adoption (without " + baseline.get(id) + ", with "
                            + adopted.get(id) + ")")
                    .isCloseTo(areaOf(baseline.get(id)), org.assertj.core.api.Assertions.within(40_000L));
        }
    }
    @Test
    public void aBatchThatSawADisplacementAndThenDrainsByAdoptionIsRepaired() throws Exception {
        //measured live 2026-12-20 09:05: the skeleton's centre chart placeholders were displaced by a real chart whose
        //id no placeholder matched (it was opened later than the declared ones), while the four view spaces were
        //ADOPTED by identity - the batch drained with the licence withdrawing as "nothing displaced", the repair never
        //ran, and the frame stayed squished (centre full width, the side regions a tab-height strip). The drain must
        //route into the repair when a displacement was seen in the same batch.
        startFromAnEmptyStation();
        showAppViews();
        final Map<String, String> baseline = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(baseline).as("five views placed with no placeholders in the way").hasSize(5);

        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().declarePendingRegions(List.of(
                new PendingRegion("staleChart", WorkingAreaLocation.Center),
                new PendingRegion("orderDetails", WorkingAreaLocation.East),
                new PendingRegion("strategyDetails", WorkingAreaLocation.East),
                new PendingRegion("positionManager", WorkingAreaLocation.South),
                new PendingRegion("alerts", WorkingAreaLocation.South))));
        showAppViews();
        EventDispatchThreadUtil.invokeAndWait(() -> Assertions.assertThat(true).isTrue());

        final Map<String, String> repaired = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("strategyDetails"), view("positionManager"), view("alerts"));
        Assertions.assertThat(repaired).as("all five views placed").hasSize(5);
        for (final String id : baseline.keySet()) {
            Assertions.assertThat(areaOf(repaired.get(id)))
                    .as("[" + id + "] owes the repair after a mixed displacement/adoption drain (without "
                            + baseline.get(id) + ", with " + repaired.get(id) + ")")
                    .isCloseTo(areaOf(baseline.get(id)), org.assertj.core.api.Assertions.within(40_000L));
        }
    }

}
