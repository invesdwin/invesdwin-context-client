package de.invesdwin.context.client.swing.layout;

import java.io.File;
import java.util.Map;
import java.util.concurrent.Callable;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JMenuItem;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.TestModel;
import de.invesdwin.context.client.swing.TestModelView;
import de.invesdwin.context.client.swing.TestRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookManager;
import de.invesdwin.context.client.swing.api.guiservice.NamedLayouts;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.api.view.listener.ViewListenerSupport;
import de.invesdwin.context.client.swing.frame.RichApplicationProperties;
import de.invesdwin.context.client.swing.frame.content.ContentPaneView;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.test.FrameFixtureStub;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.time.date.millis.FDateMillis;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import jakarta.inject.Inject;

/**
 * Saving, restoring and resetting the arrangement through the application's own beans: the real {@code ContentPane},
 * the real {@code PersistentLayoutManager}, and the geometry read back from the dockables the framework laid out.
 * <p>
 * The case that mattered is restore while the views have not arrived yet. Strategy initialisation is non-blocking, so at
 * the moment a layout is restored the views it names are usually not registered, and the framework's default answer to
 * an unknown dockable is to purge its slot ({@code CControl.shouldStore} with {@code PURGE}) - which is how "the layout
 * was restored" and "the layout is empty" can both be true in one start. {@code MissingCDockableStrategy.STORE} keeps
 * the region open and a {@code PlaceholderView} per named id gives it something to bind to; when the real view arrives,
 * {@code ContentPane.showView} finds it by id and {@code AView.replaceView} adopts the placeholder's dockable, so the
 * view lands in the region the file recorded rather than the region it asks for.
 * <p>
 * Bounds are read from the dockable objects the cells placed, never from a lookup by id: the dockable id of a view is
 * generated unless the application saves and restores layouts, and a lookup that silently finds nothing makes every map
 * comparison below pass on two empty maps. Each cell therefore asserts the map is the size it expects before comparing
 * it to anything.
 */
@NotThreadSafe
public class WorkingAreaLayoutPersistenceTest extends ATest {

    /**
     * A restored layout is compared by area, not by exact bounds: dividers settle over passes.
     */
    private static final long SETTLE_AREA_TOLERANCE_PX2 = 40_000L;

    /**
     * The directory this suite's layout files live in. Layout persistence keeps ONE directory per application id, so
     * the cells below - which plant, list, overwrite and sweep named layout files - would otherwise be doing that in
     * the same directory a manual run of this test application uses: each run would see files it never created, and
     * two runs (a suite and a hand-run test, or two suites on one box) would delete each other's. Pointing persistence
     * at a directory that belongs to this JVM alone removes the collision; production never sets the override.
     */
    private static File suiteStorageDirectory;

    @Inject
    private ContentPane contentPane;
    @Inject
    private ContentPaneView contentPaneView;
    @Inject
    private FrameFixtureStub frameFixtureStub;

    @Override
    public void tearDownOnce() throws Exception {
        super.tearDownOnce();
        RichApplicationProperties.setStorageDirectoryForTest(null);
        Files.deleteQuietly(suiteStorageDirectory);
        suiteStorageDirectory = null;
    }

    @Override
    public void setUpContext(final ITestContextSetup ctx) throws Exception {
        //before super.setUpContext: the application's startup hook installs the layout autosave while the context is
        //loading, and that timer must not be armed against the shared installation directory either
        suiteStorageDirectory = new File(Files.getTempDirectory(),
                "layout-persistence-" + Long.toString(FDateMillis.nowMillis()));
        Files.forceMkdir(suiteStorageDirectory);
        RichApplicationProperties.setStorageDirectoryForTest(suiteStorageDirectory);
        super.setUpContext(ctx);
        ctx.activateBean(TestRichApplication.class);
    }

    /**
     * A view with a stable id. Without one the dockable id is a generated sequence, so a saved layout names a dockable
     * that no later view can match and restore has nothing to rebind. {@code DockableIdGenerator.newId} keeps
     * {@code view.getId()} when it is set, which is why the id - not the save/restore flag - is what matters here.
     */
    @NotThreadSafe
    private static final class IdKeepingTestModelView extends TestModelView {

        private final String id;
        private final String explicitTitle;

        private IdKeepingTestModelView(final String id) {
            this(id, null);
        }

        private IdKeepingTestModelView(final String id, final String explicitTitle) {
            super(new TestModel(id));
            this.id = id;
            this.explicitTitle = explicitTitle;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public String getTitle() {
            return explicitTitle != null ? explicitTitle : super.getTitle();
        }

    }

    private static int widthOf(final String size) {
        return Integer.parseInt(size.substring(0, size.indexOf('x')));
    }

    private static int heightOf(final String size) {
        return Integer.parseInt(size.substring(size.indexOf('x') + 1));
    }

    private static long areaOf(final String size) {
        final int x = size.indexOf('x');
        return Long.parseLong(size.substring(0, x)) * Long.parseLong(size.substring(x + 1));
    }

    @Test
    public void theSuiteWritesToItsOwnLayoutDirectory() {
        //the isolation itself, pinned as a behaviour: every layout path this class exercises resolves inside the
        //fixture's directory, and that directory starts empty - so no cell can be reading a file another run planted.
        final File layoutFile = PersistentLayoutManager.getLayoutFile();
        Assertions.assertThat(layoutFile).as("this run resolves a storage directory at all").isNotNull();
        Assertions.assertThat(layoutFile.getParentFile()).as("the default layout file is in the fixture directory")
                .isEqualTo(suiteStorageDirectory);
        Assertions.assertThat(NamedLayouts.getDirectory()).as("so are the named layouts").isEqualTo(suiteStorageDirectory);
        Assertions.assertThat(NamedLayouts.getFile("Desk A").getParentFile())
                .as("and a name resolves inside it without touching anything else").isEqualTo(suiteStorageDirectory);
        Assertions.assertThat(NamedLayouts.listNames()).as("a fresh run's directory holds no layouts").isEmpty();
        //and the refusal of a directory-less run is a decision, not an accident of the ambient application state:
        //new File(null, name) would be a path under the current working directory
        Assertions.assertThat(PersistentLayoutManager.newLayoutFile(null))
                .as("no storage directory means no layout file").isNull();
        Assertions.assertThat(PersistentLayoutManager.newLayoutFile(suiteStorageDirectory).getName())
                .as("with one, the file is inside it").isEqualTo("layout.xml");
    }

    private PersistentLayoutManager layoutManager() {
        return GuiService.get().getPersistentLayoutManager();
    }

    /**
     * Cells that compare geometry start from a known-empty station: the suite runs in one JVM, and a previous cell's
     * views leave their split nodes in the tree once they are closed - which is the very effect the reset cells pin, so
     * reading "programmed" geometry off a dirty tree makes an unrelated cell's ordering decide the verdict.
     */
    private void startFromAnEmptyStation() throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            contentPane.reset();
            contentPane.reapplyRegions();
        });
    }

    private TestModelView show(final String id, final WorkingAreaLocation region) throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(
                (Callable<TestModelView>) () -> contentPane.showView(new IdKeepingTestModelView(id), region));
    }

    private TestModelView showTitled(final String id, final String title, final WorkingAreaLocation region)
            throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(
                (Callable<TestModelView>) () -> contentPane.showView(new IdKeepingTestModelView(id, title), region));
    }

    private boolean isSlotOpen(final String id) throws Exception {
        final boolean[] slotOpen = new boolean[1];
        EventDispatchThreadUtil.invokeAndWait(() -> {
            slotOpen[0] = contentPane.findView(id) instanceof PlaceholderView;
        });
        return slotOpen[0];
    }


    @Test
    public void savingWritesAStampedLayoutFile() throws Exception {
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final TestModelView positionManager = show("positionManager", WorkingAreaLocation.South);
        Assertions.assertThat(DockingTestMeasurements.sizesOf(chart, orderDetails, positionManager)).as("three views placed").hasSize(3);

        final File layoutFile = File.createTempFile("client-swing-save", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(layoutManager().wasLastSaveLogged())
                    .as("an explicit one-file write emits its Layout written result log").isTrue();
            Assertions.assertThat(layoutFile.length()).as("written layout size in bytes").isPositive();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(layoutFile))
                    .as("the saved file carries this build's layout version")
                    .isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
            final String xml = Files.readFileToString(layoutFile);
            Assertions.assertThat(xml.split("<placeholder>").length - 1)
                    .as("the written tree names every dockable so restore can rebind it").isGreaterThanOrEqualTo(3);
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * A restored placeholder shows the open view's saved short title instead of dumping the raw composite id, through
     * the auxiliary title map written beside the layout tree. The raw id remains the binding key and stays in the tab
     * and panel tooltip.
     */
    @Test
    public void aSavedViewTitleLabelsItsRestoredSlotInsteadOfItsRawId() throws Exception {
        startFromAnEmptyStation();
        final String chartId = "TradingChartView - ChartViewImpl - main - INV_PerformanceTraderInnerStrategy"
                + " - AVirtualDelegateBroker[AVirtualDelegateBroker[IBTRADES_HistoricalVirtualRun_PT:TESIBIQ_1:DEFAULT]]";
        final String shortTitle = "Support Reverse (FIVE_MINS)";
        showTitled(chartId, shortTitle, WorkingAreaLocation.Center);
        final File layoutFile = File.createTempFile("client-swing-saved-title", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final Map<String, String> titles = PersistentLayoutManager.extractViewTitles(layoutFile);
            Assertions.assertThat(titles).as("the save puts each open view's short title beside the tree")
                    .containsEntry(chartId, shortTitle);
            Assertions.assertThat(PlaceholderView.displayName(chartId))
                    .as("the deterministic fallback differs from the saved title, so this cell pins which one wins")
                    .isEqualTo("Main");

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            final PlaceholderView placeholder = EventDispatchThreadUtil.invokeAndWait(
                    (Callable<PlaceholderView>) () -> (PlaceholderView) contentPane.findView(chartId));
            Assertions.assertThat(placeholder).as("the saved title maps a slot for the composite id").isNotNull();
            Assertions.assertThat(placeholder.getTitle()).as("the tab reads the saved short title")
                    .isEqualTo(PlaceholderView.capForTab(shortTitle));
            Assertions.assertThat(placeholder.getDockableUniqueId()).as("the raw id remains the binding key")
                    .isEqualTo(chartId);
            Assertions.assertThat(placeholder.getDescription()).as("the tooltip keeps the short title and the raw id")
                    .contains(shortTitle).contains(chartId);
            Assertions.assertThat(placeholder.getDescription()).as("the humanised composite dump is gone")
                    .doesNotContain("Trading Chart View Chart View Impl")
                    .doesNotContain("Performance Trader Inner Strategy");

            //an autosave while the slot is still waiting must keep the friendly title instead of downgrading it to
            //the fallback or dropping the metadata before the real view arrives
            final File waitingSave = File.createTempFile("client-swing-saved-title-waiting", ".xml");
            Assertions.assertThat(Boolean.valueOf(waitingSave.delete())).isTrue();
            try {
                EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(waitingSave));
                Assertions.assertThat(PersistentLayoutManager.extractViewTitles(waitingSave).get(chartId))
                        .as("a save over a waiting placeholder keeps its saved short title")
                        .isEqualTo(shortTitle);
            } finally {
                waitingSave.delete();
            }
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * The title map crosses XML escaping unchanged: a saved title containing markup or ampersands comes back as the
     * same text and no tag survives into the Swing body label; the raw id still stays in the tooltip escaped.
     */
    @Test
    public void aSavedViewTitleRoundTripsEscapedXmlMarkup() throws Exception {
        startFromAnEmptyStation();
        final String id = "ViewWithHostileTitle";
        final String hostileTitle = "R&D <panel> & \"quote\"";
        showTitled(id, hostileTitle, WorkingAreaLocation.Center);
        final File layoutFile = File.createTempFile("client-swing-hostile-title", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            Assertions.assertThat(PersistentLayoutManager.extractViewTitles(layoutFile).get(id))
                    .as("the escaped attribute reads back as the original title").isEqualTo(hostileTitle);
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            final PlaceholderView placeholder = EventDispatchThreadUtil.invokeAndWait(
                    (Callable<PlaceholderView>) () -> (PlaceholderView) contentPane.findView(id));
            Assertions.assertThat(placeholder.getDescription()).as("the tooltip escapes markup at the source")
                    .contains("R&amp;D &lt;panel&gt;").doesNotContain("<panel>");
            Assertions.assertThat(placeholder.getTitle()).as("the tab text is the decoded human title")
                    .isEqualTo(PlaceholderView.capForTab(hostileTitle));
        } finally {
            layoutFile.delete();
        }
    }

    @Test
    public void restoreKeepsRegionsOpenForViewsThatHaveNotArrivedYet() throws Exception {
        //save one arrangement, close everything, restore BEFORE the views exist, then let the views arrive in the order
        //a non-blocking start really produces them - the region they had when saved is what they must land in
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final TestModelView positionManager = show("positionManager", WorkingAreaLocation.South);
        final Map<String, String> saved = DockingTestMeasurements.sizesOf(chart, orderDetails, positionManager);
        Assertions.assertThat(saved).as("three views placed").hasSize(3);

        final File layoutFile = File.createTempFile("client-swing-restore", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());

            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            //the restore names the views through placeholders; the views themselves arrive later, in an arbitrary order
            final TestModelView positionManagerAgain = show("positionManager", WorkingAreaLocation.South);
            final TestModelView orderDetailsAgain = show("orderDetails", WorkingAreaLocation.East);
            final TestModelView chartAgain = show("chart", WorkingAreaLocation.Center);
            final Map<String, String> restored = DockingTestMeasurements.sizesOf(chartAgain,
                    orderDetailsAgain, positionManagerAgain);
            Assertions.assertThat(restored).as("three views after restore" + DockingTestMeasurements.describe(restored)).hasSize(3);
            for (final String id : saved.keySet()) {
                //tolerated by a few pixels: the framework settles dividers over the layout passes, and the fact under
                //test is that the view came back into the same region, not that the divider lands on the same pixel
                Assertions.assertThat(areaOf(restored.get(id)))
                        .as("[" + id + "] area within the settle tolerance of the region the file recorded; saved"
                                + DockingTestMeasurements.describe(saved) + " restored" + DockingTestMeasurements.describe(restored))
                        .isCloseTo(areaOf(saved.get(id)), org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
            }
        } finally {
            layoutFile.delete();
        }
    }

    @Test
    public void aLayoutFromAnotherVersionIsNotApplied() throws Exception {
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final Map<String, String> before = DockingTestMeasurements.sizesOf(chart);
        Assertions.assertThat(before).as("one view placed before the stale restore").hasSize(1);

        final File staleFile = File.createTempFile("client-swing-stale", ".xml");
        try {
            Files.writeStringToFile(staleFile, "<?xml version='1.0'?>\n<root>\n"
                    + "\t<invesdwinLayoutVersion version=\"999\"/>\n</root>\n");
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(staleFile))
                    .as("the stale stamp is readable").isEqualTo(999);
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(staleFile));
            final Map<String, String> after = DockingTestMeasurements.sizesOf(chart);
            Assertions.assertThat(after).as("the running layout was not torn down by an incompatible file; before"
                    + DockingTestMeasurements.describe(before) + " after" + DockingTestMeasurements.describe(after)).isEqualTo(before);
        } finally {
            staleFile.delete();
        }
    }

    /**
     * Files written by the previous model version are irrelevant now: they are ignored before any view is closed
     * and the programmed regions keep owning the frame. No migration is attempted.
     */
    @Test
    public void aLayoutStampedWithThePreviousVersionIsIgnored() throws Exception {
        startFromAnEmptyStation();
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final Map<String, String> before = DockingTestMeasurements.sizesOf(chart);
        Assertions.assertThat(before).as("one view placed before the old file").hasSize(1);
        final File oldFile = File.createTempFile("client-swing-previous-version", ".xml");
        try {
            Files.writeStringToFile(oldFile, "<?xml version='1.0'?>\n<root>\n"
                    + "\t<invesdwinLayoutVersion version=\"2\"/>\n</root>\n");
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(oldFile)).as("the old stamp is readable")
                    .isEqualTo(2);
            final boolean[] restored = new boolean[1];
            EventDispatchThreadUtil.invokeAndWait(() -> restored[0] = layoutManager().restoreLayout(oldFile));
            Assertions.assertThat(Boolean.valueOf(restored[0])).as("the old layout is ignored").isFalse();
            Assertions.assertThat(Boolean.valueOf(contentPaneView.isProgrammedRegionLayout()))
                    .as("the programmed regions still own the frame").isTrue();
            Assertions.assertThat(DockingTestMeasurements.sizesOf(chart))
                    .as("the running view was not touched by the ignored file").isEqualTo(before);
        } finally {
            oldFile.delete();
        }
    }

    /**
     * The first session of an installation has no layout file to restore. The save-on-close hook used to be installed
     * behind that same check, so a first session never wrote its arrangement at all - the feature looked broken until
     * somebody pressed Ctrl+S. Pinned end to end: install the hook with no file present, place views, close the frame,
     * and the file must exist with this build's stamp.
     */
    @Test
    public void aFirstSessionStillSavesItsLayoutWhenTheFrameCloses() throws Exception {
        startFromAnEmptyStation();
        final File layoutFile = File.createTempFile("client-swing-first-session", ".xml");
        Assertions.assertThat(layoutFile.delete()).as("no layout file yet - the first-session case").isTrue();
        //a session that died mid-teardown-write leaves the staged file; installing must clear it
        final File staleStaging = new File(
                layoutFile.getAbsolutePath() + PersistentLayoutManager.STAGING_SUFFIX);
        Files.writeStringToFileIfDifferent(staleStaging, "<layout a previous session never published/>");
        //the sweep leaves a fresh staged file alone (another instance may still be writing it), so an old leftover has
        //to look old for this cell to test what it claims to test
        Assertions.assertThat(Boolean.valueOf(
                staleStaging.setLastModified(FDateMillis.nowMillis() - 120000L))).isTrue();
        Assertions.assertThat(Boolean.valueOf(staleStaging.isFile())).as("the leftover is planted").isTrue();
        try {
            show("chart", WorkingAreaLocation.Center);
            show("orderDetails", WorkingAreaLocation.East);
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().installAutoSave(layoutFile));
            Assertions.assertThat(Boolean.valueOf(staleStaging.exists()))
                    .as("installing the auto-save also cleared the staged file a dead session left behind").isFalse();
            EventDispatchThreadUtil.invokeAndWait(() -> RichApplicationHookManager.INSTANCE.triggerHideMainFrameDone());
            Assertions.assertThat(layoutFile.exists())
                    .as("closing the frame saved the arrangement of a session that started without a file").isTrue();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(layoutFile))
                    .as("and it is stamped with this build's layout version")
                    .isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
        } finally {
            layoutFile.delete();
            staleStaging.delete();
        }
    }

    /**
     * A file with no version element is read as version 0 and must NOT be applied: it comes from a build before the
     * region model was versioned, and its split-node ids (the old enum ordinals) sit in the integer space the framework
     * now fills with its own generated ids. The guard as first written accepted it, because the check read
     * "stampedVersion > 0 && != current". The file here is a real one this build wrote, with only the stamp element
     * removed - an invented tree with no placeholder elements would be refused upstream and prove nothing (that version
     * of the cell survived its own arm and was rebuilt).
     */
    @Test
    public void anUnstampedLayoutFromAnOlderBuildIsNotApplied() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        show("orderDetails", WorkingAreaLocation.East);
        final File legacyFile = File.createTempFile("client-swing-legacy-unstamped", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(legacyFile));
            Assertions.assertThat(legacyFile.length()).as("a real stamped layout was written").isPositive();
            final String stamped = Files.readFileToString(legacyFile);
            final int placeholdersInFile = stamped.split("<placeholder>").length - 1;
            Assertions.assertThat(placeholdersInFile).as("the file names both dockables").isGreaterThanOrEqualTo(2);
            final String stripped = stamped.replaceAll("<invesdwinLayoutVersion[^>]*/>", "");
            Assertions.assertThat(stripped).as("the stamp element is gone").doesNotContain("invesdwinLayoutVersion");
            Files.writeStringToFile(legacyFile, stripped);
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(legacyFile))
                    .as("an unstamped file reads as version 0").isZero();

            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reapplyRegions());
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(legacyFile));
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart")))
                    .as("the version guard refused the file before a slot was opened (placeholders in the file: "
                            + placeholdersInFile + ")").isFalse();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("orderDetails")))
                    .as("and left no slot for the second dockable either").isFalse();
        } finally {
            legacyFile.delete();
        }
    }

    /**
     * A reset is only an escape hatch if the user can reach it. Until now the layout file's path existed only inside the
     * startup hook, so nothing could offer a reset and the API had no production caller at all (measured: the only
     * callers of resetLayout were these cells). Pinned: the path is derivable, the no-argument reset removes that file,
     * and a menu entry exists and is wired.
     */
    @Test
    public void theResetIsReachableByPathAndByAMenuEntry() throws Exception {
        final File layoutFile = PersistentLayoutManager.getLayoutFile();
        Assertions.assertThat(layoutFile.getName()).as("the layout file of this installation")
                .isEqualTo(PersistentLayoutManager.LAYOUT_FILE_NAME);
        Assertions.assertThat(layoutFile.getParentFile()).as("inside the application's storage directory")
                .isEqualTo(RichApplicationProperties.getStorageDirectory());

        final String previous = layoutFile.exists() ? Files.readFileToString(layoutFile) : null;
        try {
            Files.writeStringToFile(layoutFile, "<?xml version=\"1.0\"?>\n<control/>\n");
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout());
            Assertions.assertThat(layoutFile.exists())
                    .as("resetLayout() without an argument resolves the same file and removes it").isFalse();
        } finally {
            if (previous != null) {
                Files.writeStringToFile(layoutFile, previous);
            } else {
                layoutFile.delete();
            }
        }

        //built on the event thread: this module's fixture fails any Swing component creation off the EDT
        final JMenuItem item = EventDispatchThreadUtil.invokeAndWait(
                () -> layoutManager().newResetLayoutMenuItem());
        Assertions.assertThat(item.getText()).as("the entry names what it does, with a confirmation in front of it")
                .containsIgnoringCase("reset");
        Assertions.assertThat(item.getActionListeners()).as("and it is wired").hasSize(1);
    }

    @Test
    public void resetPutsEveryViewBackIntoItsProgrammedRegion() throws Exception {
        startFromAnEmptyStation();
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final TestModelView positionManager = show("positionManager", WorkingAreaLocation.South);
        final Map<String, String> programmed = DockingTestMeasurements.sizesOf(chart, orderDetails, positionManager);
        Assertions.assertThat(programmed).as("three views placed").hasSize(3);
        Assertions.assertThat(programmed.get("chart")).as("the centre is not the whole area" + DockingTestMeasurements.describe(programmed))
                .isNotEqualTo(programmed.get("positionManager"));

        final File layoutFile = File.createTempFile("client-swing-reset", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists()).as("the saved arrangement is gone, not merely ignored").isFalse();
            final Map<String, String> afterReset = DockingTestMeasurements.sizesOf(chart, orderDetails, positionManager);
            Assertions.assertThat(afterReset).as("views still open and back in their regions" + DockingTestMeasurements.describe(afterReset))
                    .isEqualTo(programmed);
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * What a reset has to clear is the station, not only the views. Closing a view removes its dockable but the split
     * nodes it created stay in the tree, and the next placement composes against those leftovers. Measured on this box
     * with the same harness as the cells above: centre, east and south on a fresh tree are 1104x573, 468x573 and
     * 1582x228; the same three asked after an arrangement had been used and closed come out as three full-width rows
     * (1582x401, 1582x270, 1582x98), because the fresh centre ask wrapped a new node around the leftover subtree. So
     * {@code resetLayout} discards the station tree and composes the programmed regions again - and the views that
     * stay open come back at exactly the geometry the region contract promises.
     */
    @Test
    public void aResetRebuildsTheRegionsAnEarlierArrangementLeftBehind() throws Exception {
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final TestModelView positionManager = show("positionManager", WorkingAreaLocation.South);
        final Map<String, String> programmed = DockingTestMeasurements.sizesOf(chart, orderDetails, positionManager);
        Assertions.assertThat(programmed).as("three views placed").hasSize(3);

        //a second arrangement opened and closed again - its dockables go, its split nodes stay
        final TestModelView alerts = show("alerts", WorkingAreaLocation.North);
        final TestModelView journal = show("journal", WorkingAreaLocation.West);
        Assertions.assertThat(DockingTestMeasurements.sizesOf(alerts, journal)).as("two more views placed").hasSize(2);
        EventDispatchThreadUtil.invokeAndWait(() -> {
            contentPane.removeView(alerts);
            contentPane.removeView(journal);
        });

        final File layoutFile = File.createTempFile("client-swing-reset-regions", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout(layoutFile));
            final Map<String, String> afterReset = DockingTestMeasurements.sizesOf(chart, orderDetails,
                    positionManager);
            //the structure the region contract promises, spelled out instead of compared to a remembered pixel map:
            //centre beside east in one row, south as a full-width strip under them. The same three asks before this
            //reset sit in equal-width rows, which is the leftover tree composing the new asks against the old ones.
            final String centre = afterReset.get("chart");
            final String east = afterReset.get("orderDetails");
            final String south = afterReset.get("positionManager");
            Assertions.assertThat(heightOf(centre)).as("centre and east sit in one row, so they are equally tall"
                    + " (centre=" + centre + ", east=" + east + ")").isEqualTo(heightOf(east));
            Assertions.assertThat(widthOf(centre)).as("the centre is a column beside the east panel and not the full"
                    + " width (before" + DockingTestMeasurements.describe(programmed) + " after reset"
                    + DockingTestMeasurements.describe(afterReset) + " - equal widths mean the tree stacked rows)"
                    ).isLessThan(widthOf(south));
            Assertions.assertThat(heightOf(south)).as("the south region stays a strip under the row above it (south="
                    + south + ", centre=" + centre + ")").isLessThan(heightOf(centre));
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * Reset Layout loads the default arrangement, not the restored slots: it drops the placeholders the saved file
     * put in, keeps the real views that are open, and composes them back into their programmed regions.
     */
    @Test
    public void resetDropsRestoredSlotsAndKeepsRealViews() throws Exception {
        startFromAnEmptyStation();
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        Assertions.assertThat(DockingTestMeasurements.sizesOf(chart, orderDetails)).hasSize(2);
        final File layoutFile = File.createTempFile("client-swing-reset-slots", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart"))).as("the restored chart slot stands").isTrue();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("orderDetails")))
                    .as("the restored order details slot stands").isTrue();
            final TestModelView chartAgain = show("chart", WorkingAreaLocation.Center);
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart"))).as("the real chart adopted its slot")
                    .isFalse();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("orderDetails")))
                    .as("the unarrived order details slot is still a placeholder").isTrue();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout(layoutFile));
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("orderDetails")))
                    .as("reset drops the restored slot").isFalse();
            Assertions.assertThat(Boolean.valueOf(contentPane.containsView(chartAgain)))
                    .as("reset keeps the real view open").isTrue();
            Assertions.assertThat(Boolean.valueOf(contentPane.containsView(chart)))
                    .as("the previous chart instance was closed when the real view arrived").isFalse();
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * A layout load closes the pre-existing views through the content pane; close listeners can see that the close is
     * programmatic (not a user decision), while a normal removal reports the opposite.
     */
    @Test
    public void aLayoutReloadIsVisibleToCloseListeners() throws Exception {
        startFromAnEmptyStation();
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final File layoutFile = File.createTempFile("client-swing-reload-flag", ".xml");
        final boolean[] reloadingDuringClose = new boolean[1];
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            chart.registerViewListener(new ViewListenerSupport() {
                @Override
                public void onClose() {
                    reloadingDuringClose[0] = contentPane.isReloadingLayout();
                }
            });
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            Assertions.assertThat(Boolean.valueOf(reloadingDuringClose[0]))
                    .as("the close callback runs inside the layout reload window").isTrue();
            Assertions.assertThat(Boolean.valueOf(contentPane.isReloadingLayout()))
                    .as("the reload window is closed again after the load").isFalse();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart"))).as("the file slot stands").isTrue();
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * Ctrl+S is a second way the file gets written, so it has to obey the same laws as the auto-save: write the
     * arrangement atomically and report failures instead of failing quietly. The writer is reached through
     * {@code ContentPaneView.handSaveLayout} rather than by simulating a key event - the key dispatcher is an
     * anonymous listener that only the framework calls, so without that seam nothing in the suite pins which writer a
     * hand save uses.
     */
    @Test
    public void theHandSaveWritesTheStampedFileAtTheApplicationsOwnPath() throws Exception {
        startFromAnEmptyStation();
        final File layoutFile = PersistentLayoutManager.getLayoutFile();
        layoutFile.delete();
        try {
            show("handChart", WorkingAreaLocation.Center);
            show("handOrders", WorkingAreaLocation.East);
            EventDispatchThreadUtil.invokeAndWait(() -> contentPaneView.handSaveLayout());
            Assertions.assertThat(layoutFile.exists()).as("a hand save with real views open writes the file").isTrue();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(layoutFile))
                    .as("the hand-saved file carries this build's layout version")
                    .isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
            Assertions.assertThat(Files.readFileToString(layoutFile))
                    .as("the hand-saved file names the dockables").contains("dock.single.hand");
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * A terminated session used to lose its arrangement: the only writer was the hideMainFrame hook, which a SIGTERM
     * never reaches (measured live 2026-12-15 - a TERM'd demo left no layout.xml behind). This cell pins the decision
     * the teardown seam makes; that the seam is reached at JVM exit is witnessed by a live run, not by a unit cell.
     * Called from the test thread on purpose, so the bounded writer thread the hook uses is the thing under test.
     */
    @Test
    public void aTerminatedSessionStillWritesItsLayout() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        show("positionManager", WorkingAreaLocation.South);
        final File file = File.createTempFile("client-swing-teardown", ".xml");
        Assertions.assertThat(file.delete()).isTrue();
        try {
            layoutManager().saveLayoutAtShutdown(file);
            Assertions.assertThat(Boolean.valueOf(file.exists()))
                    .as("the teardown seam wrote a file for a session that is going away").isTrue();
            final String xml = Files.readFileToString(file);
            Assertions.assertThat(xml).as("with the views actually on screen").contains("dock.single.chart")
                    .contains("dock.single.positionManager");
            Assertions.assertThat(Integer.valueOf(PersistentLayoutManager.readVersionStamp(file)))
                    .as("and stamped with this build's region model")
                    .isEqualTo(Integer.valueOf(PersistentLayoutManager.LAYOUT_VERSION));
            Assertions.assertThat(PersistentLayoutManager.stagedFilesOf(file).length)
                    .as("the staged file was published, not left lying next to the target").isZero();
        } finally {
            file.delete();
        }
    }

    /**
     * The other half of the same defect: a session killed between the staged write and the atomic publish leaves
     * <code>layout.xml.teardown</code> in the application directory, and nothing on the teardown path can say so -
     * measured live 2026-12-16, a TERM'd demo logged its other house hooks but not one line from the layout seam,
     * because the logging appenders close while hooks are still running. So the leftover is reported and cleared by the
     * NEXT start, which is the only moment it is still observable.
     */
    @Test
    public void aStagedLayoutLeftBehindByADeadSessionIsClearedOnTheNextInstall() throws Exception {
        startFromAnEmptyStation();
        final File layoutFile = File.createTempFile("client-swing-stale-staging", ".xml");
        final File staging = new File(
                layoutFile.getAbsolutePath() + PersistentLayoutManager.STAGING_SUFFIX);
        //a published file of a previous session, plus the staged one that was never published
        Files.writeStringToFileIfDifferent(layoutFile, "<published layout of the previous session/>");
        Files.writeStringToFileIfDifferent(staging, "<layout a previous session never published/>");
        Assertions.assertThat(Boolean.valueOf(
                staging.setLastModified(FDateMillis.nowMillis() - 120000L))).isTrue();
        try {
            Assertions.assertThat(Boolean.valueOf(layoutManager().removeStaleStagedLayout(layoutFile)))
                    .as("the never-published tree is found").isTrue();
            Assertions.assertThat(Boolean.valueOf(staging.exists()))
                    .as("and removed - a staged file is not a layout").isFalse();
            Assertions.assertThat(Files.readFileToString(layoutFile))
                    .as("while the published file next to it is left exactly as it was")
                    .isEqualTo("<published layout of the previous session/>");
            //staged names carry a per-attempt suffix in real use, so the sweep is a prefix rule and must find this one
            final File sequenced = new File(
                    layoutFile.getAbsolutePath() + PersistentLayoutManager.STAGING_SUFFIX + ".17.12345");
            Files.writeStringToFileIfDifferent(sequenced, "<never published either/>");
            Assertions.assertThat(Boolean.valueOf(
                    sequenced.setLastModified(FDateMillis.nowMillis() - 120000L))).isTrue();
            Assertions.assertThat(Boolean.valueOf(layoutManager().removeStaleStagedLayout(layoutFile)))
                    .as("a per-attempt staged name is found too").isTrue();
            Assertions.assertThat(PersistentLayoutManager.stagedFilesOf(layoutFile).length)
                    .as("and cleared").isZero();
            sequenced.delete();
            Assertions.assertThat(Boolean.valueOf(layoutManager().removeStaleStagedLayout(layoutFile)))
                    .as("a clean directory reports nothing").isFalse();
        } finally {
            staging.delete();
            layoutFile.delete();
        }
    }


    /**
     * A named layout is a file of its own next to the automatic one, written by the same path - so every rule the
     * default file obeys (version stamp, atomic publish) applies to it unchanged, and there is no second persistence
     * route that could drift away from the first.
     */
    @Test
    public void aNamedLayoutIsAFileOfItsOwnNextToTheDefaultOne() throws Exception {
        final File named = NamedLayouts.getFile("Desk A");
        Assertions.assertThat(named).as("a usable name maps to a file").isNotNull();
        Assertions.assertThat(named.getParentFile().getAbsolutePath())
                .as("inside the application's own storage directory")
                .isEqualTo(NamedLayouts.getDirectory().getAbsolutePath());
        Assertions.assertThat(named.getName()).as("with the named-layout shape").isEqualTo("Layout-Desk A.xml");
        Assertions.assertThat(Boolean.valueOf(named.equals(PersistentLayoutManager.getLayoutFile())))
                .as("and not the default file").isFalse();
        Assertions.assertThat(Boolean.valueOf(NamedLayouts.isNamedLayoutFile(PersistentLayoutManager.getLayoutFile())))
                .as("the default file is not counted as a named one").isFalse();
    }

    /** The name comes out of a text field and goes straight into a path, so a separator is refused, not rewritten. */
    @Test
    public void aNameThatCouldReachOutsideTheApplicationDirectoryIsRefused() throws Exception {
        for (final String raw : java.util.List.of("", "   ", "..", "../evil", "a/b", "a\\b", ".", ".")) {
            Assertions.assertThat(Boolean.valueOf(NamedLayouts.getFile(raw) == null))
                    .as("[" + raw + "] is not usable as a layout name").isTrue();
        }
        Assertions.assertThat(NamedLayouts.toFileName("Night Shift")).as("a plain name survives untouched")
                .isEqualTo("Night Shift");
    }

    @Test
    public void theNamedListShowsOnlyNamedLayouts() throws Exception {
        final File directory = NamedLayouts.getDirectory();
        Assertions.assertThat(Boolean.valueOf(directory.isDirectory() || directory.mkdirs()))
                .as("the application directory is there").isTrue();
        final File first = NamedLayouts.getFile("Zeta One");
        final File second = NamedLayouts.getFile("Alpha Two");
        final File foreign = new File(directory, "notes.txt");
        final File staged = new File(second.getAbsolutePath() + PersistentLayoutManager.STAGING_SUFFIX);
        //a real leftover carries the per-attempt suffix; it must be invisible to the list too
        final File stagedSequenced = new File(
                second.getAbsolutePath() + PersistentLayoutManager.STAGING_SUFFIX + ".3.77777");
        try {
            Files.writeStringToFile(first, "<published/>");
            Files.writeStringToFile(second, "<published/>");
            Files.writeStringToFile(foreign, "<not a layout/>");
            Files.writeStringToFile(staged, "<never published/>");
            Files.writeStringToFile(stagedSequenced, "<never published either/>");
            final java.util.List<String> names = NamedLayouts.listNames();
            Assertions.assertThat(names).as("both planted names").contains("Alpha Two", "Zeta One");
            Assertions.assertThat(Boolean.valueOf(names.contains("notes")))
                    .as("a foreign file in the same directory is not listed").isFalse();
            Assertions.assertThat(Integer.valueOf(names.indexOf("Alpha Two")))
                    .as("and the list is sorted").isLessThan(Integer.valueOf(names.indexOf("Zeta One")));
            for (final String listed : names) {
                Assertions.assertThat(Boolean.valueOf(listed.contains(PersistentLayoutManager.STAGING_SUFFIX)))
                        .as("no staged sibling is listed as a layout - found [" + listed + "]").isFalse();
            }
        } finally {
            first.delete();
            second.delete();
            foreign.delete();
            staged.delete();
            stagedSequenced.delete();
        }
    }

    /**
     * A staged file can outlive the name it was staged for (the layout was deleted, or the name normalised to a
     * different spelling), so the sweep is by directory, not by guessing targets. Two halves: an old orphan goes, a
     * fresh one stays because another instance of the application may still be writing it.
     */
    @Test
    public void anOrphanStagedLayoutIsSweptWhileAFreshOneIsLeftAlone() throws Exception {
        startFromAnEmptyStation();
        final File directory = NamedLayouts.getDirectory();
        Assertions.assertThat(Boolean.valueOf(directory.isDirectory() || directory.mkdirs()))
                .as("the application directory is there").isTrue();
        final File orphan = new File(directory,
                "Layout-No Longer Here.xml" + PersistentLayoutManager.STAGING_SUFFIX + ".5.12345");
        final File fresh = new File(directory,
                "Layout-Writing Now.xml" + PersistentLayoutManager.STAGING_SUFFIX + ".6.12345");
        try {
            Files.writeStringToFile(orphan, "<never published/>");
            Files.writeStringToFile(fresh, "<being written by a sibling instance/>");
            //older than the grace window: nobody can still be holding it open for a publish
            Assertions.assertThat(Boolean.valueOf(
                    orphan.setLastModified(FDateMillis.nowMillis() - 120000L))).isTrue();
            layoutManager().removeStaleStagedLayout(PersistentLayoutManager.getLayoutFile());
            Assertions.assertThat(Boolean.valueOf(orphan.exists()))
                    .as("the orphan staged file is gone").isFalse();
            Assertions.assertThat(Boolean.valueOf(fresh.exists()))
                    .as("the fresh one is left for the instance that made it").isTrue();
        } finally {
            orphan.delete();
            fresh.delete();
        }
    }

    /**
     * Two spellings can map to one layout file: the house normaliser rewrites {@code :} (and eight others) to letters,
     * and a case-insensitive checkout folds "Desk A" onto "desk a". Neither may silently rewrite the entry the user
     * did not name.
     */
    @Test
    public void aNameThatAliasesOntoAnExistingLayoutIsRefused() throws Exception {
        //an entry whose file label is what the normaliser produces from "a:b" (':' -> 'c')
        final String first = "acb";
        final File firstFile = NamedLayouts.getFile(first);
        try {
            Files.writeStringToFile(firstFile, "<published/>");
            Assertions.assertThat(NamedLayouts.findCollidingName("a:b"))
                    .as("a name the normaliser rewrites onto an existing file collides").isEqualTo(first);
            Assertions.assertThat(NamedLayouts.findCollidingName("ACB"))
                    .as("and so does one that differs only in case (a Windows checkout makes it the same file)")
                    .isEqualTo(first);
            //the same spelling is the intended overwrite, not a collision
            Assertions.assertThat(NamedLayouts.findCollidingName(first)).as("the entry itself is not a collision")
                    .isNull();
            final boolean[] saved = new boolean[1];
            EventDispatchThreadUtil.invokeAndWait(
                    () -> saved[0] = layoutManager().saveNamedLayout("a:b", false));
            Assertions.assertThat(Boolean.valueOf(saved[0])).as("the save refused the alias").isFalse();
            Assertions.assertThat(Files.readFileToString(firstFile))
                    .as("and the existing entry is untouched").isEqualTo("<published/>");
        } finally {
            firstFile.delete();
            NamedLayouts.getFile("a:b").delete();
            NamedLayouts.getFile("ACB").delete();
        }
    }

    /** Save under a name, wipe the station, apply it: the recorded regions come back, exactly as for the default file. */
    @Test
    public void aNamedLayoutRoundTripsThroughSaveAndApply() throws Exception {
        startFromAnEmptyStation();
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final Map<String, String> saved = DockingTestMeasurements.sizesOf(chart, orderDetails);
        final String name = "Round Trip Cell";
        final File target = NamedLayouts.getFile(name);
        final boolean[] published = new boolean[1];
        final boolean[] applied = new boolean[1];
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> published[0] = layoutManager().saveNamedLayout(name, false));
            Assertions.assertThat(Boolean.valueOf(published[0])).as("the named save published").isTrue();
            Assertions.assertThat(Boolean.valueOf(target.isFile())).as("the named file is on disk").isTrue();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(target))
                    .as("stamped with this build's version like the default file")
                    .isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());
            EventDispatchThreadUtil.invokeAndWait(() -> applied[0] = layoutManager().applyNamedLayout(name, false));
            Assertions.assertThat(Boolean.valueOf(applied[0])).as("the named layout was applied").isTrue();
            final TestModelView chartAgain = show("chart", WorkingAreaLocation.Center);
            final TestModelView orderDetailsAgain = show("orderDetails", WorkingAreaLocation.East);
            final Map<String, String> restored = DockingTestMeasurements.sizesOf(chartAgain, orderDetailsAgain);
            for (final String id : saved.keySet()) {
                Assertions.assertThat(areaOf(restored.get(id)))
                        .as("[" + id + "] back in the region the named file recorded; saved"
                                + DockingTestMeasurements.describe(saved) + " restored"
                                + DockingTestMeasurements.describe(restored))
                        .isCloseTo(areaOf(saved.get(id)), org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
            }
            Assertions.assertThat(layoutManager().getCurrentNamedLayout())
                    .as("the applied layout is marked current for the submenu").isEqualTo(name);
        } finally {
            target.delete();
        }
    }

    @Test
    public void aNamedLayoutIsDeletedAndGoneFromTheList() throws Exception {
        final String name = "Delete Me Cell";
        final File target = NamedLayouts.getFile(name);
        try {
            Files.writeStringToFile(target, "<published/>");
            Assertions.assertThat(NamedLayouts.listNames()).as("planted").contains(name);
            Assertions.assertThat(Boolean.valueOf(layoutManager().deleteNamedLayout(name)))
                    .as("the verb reports the effect, not the attempt").isTrue();
            Assertions.assertThat(Boolean.valueOf(target.exists())).as("the file is gone").isFalse();
            Assertions.assertThat(NamedLayouts.listNames()).as("and so is the entry").doesNotContain(name);
            Assertions.assertThat(Boolean.valueOf(layoutManager().deleteNamedLayout(name)))
                    .as("deleting what is not there says so").isFalse();
        } finally {
            target.delete();
        }
    }

    /** The submenu is built at popup time, so what it shows is what the directory holds at that moment. */
    @Test
    public void theLayoutsSubmenuShowsTheSaveRowTheNamedEntriesAndTheReset() throws Exception {
        final String name = "Menu Cell";
        final File target = NamedLayouts.getFile(name);
        try {
            Files.writeStringToFile(target, "<published/>");
            final javax.swing.JMenu[] holder = new javax.swing.JMenu[1];
            EventDispatchThreadUtil.invokeAndWait(() -> holder[0] = layoutManager().newLayoutsMenu());
            final javax.swing.JMenu menu = holder[0];
            final java.util.List<String> titles = new java.util.ArrayList<>();
            for (final java.awt.Component component : menu.getMenuComponents()) {
                if (component instanceof javax.swing.JMenuItem) {
                    titles.add(((javax.swing.JMenuItem) component).getText());
                }
            }
            Assertions.assertThat(titles).as("save row, the named entry, the reset entry")
                    .contains("Save Current As...", name, "Reset Layout");
            Assertions.assertThat(Boolean.valueOf(titles.contains("No Layouts")))
                    .as("and no invented placeholder row when there are entries").isFalse();
        } finally {
            target.delete();
        }
    }

    /**
     * The one-writer rule: every save of one file runs on the EDT, which is what keeps two writers from sharing a
     * staging path. Pinned by the thread that actually wrote, because a pass moved back onto the pool thread would
     * otherwise survive the whole suite.
     */
    @Test
    public void theQueuedAutosaveWritesOnTheEventThread() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final File file = File.createTempFile("client-swing-autosave-thread", ".xml");
        Assertions.assertThat(Boolean.valueOf(file.delete())).isTrue();
        try {
            //the tick is what the schedule calls - exercising queueAutosavePass directly would let a tick that writes
            //on the pool thread survive the suite
            layoutManager().autosaveTick(file);
            final long deadline = FDateMillis.nowMillis() + 5000;
            while (!file.isFile() && FDateMillis.nowMillis() < deadline) {
                Thread.sleep(50);
            }
            Assertions.assertThat(Boolean.valueOf(file.isFile()))
                    .as("the queued pass reached the file").isTrue();
            Assertions.assertThat(layoutManager().getLastWriteThreadName())
                    .as("and did it on the EDT, not on the timer thread")
                    .startsWith("AWT-EventQueue");
        } finally {
            file.delete();
        }
    }

    /** Deleting the layout that is marked current has to clear the mark, not leave the menu lying. */
    @Test
    public void deletingTheCurrentNamedLayoutClearsTheMark() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final String name = "Current Mark Cell";
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveNamedLayout(name, false));
            Assertions.assertThat(layoutManager().getCurrentNamedLayout()).as("saving marks it current").isEqualTo(name);
            Assertions.assertThat(Boolean.valueOf(layoutManager().deleteNamedLayout(name)))
                    .as("the delete reports the effect").isTrue();
            Assertions.assertThat(layoutManager().getCurrentNamedLayout())
                    .as("and the mark goes with it").isNull();
        } finally {
            NamedLayouts.getFile(name).delete();
        }
    }

    /** The notify seam the fill pass hangs on: an applied layout calls it, a refused file does not. */
    @Test
    public void applyingALayoutNotifiesThePassThatFillsItsSlots() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final File file = File.createTempFile("client-swing-apply-notify", ".xml");
        final int[] calls = new int[1];
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(file));
            layoutManager().addLayoutAppliedListener(() -> calls[0]++);
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(file));
            //the pass is asynchronous by design (it must not run on the EDT), so the cell waits for it rather than
            //pretending the apply is synchronous with it
            final long deadline = FDateMillis.nowMillis() + 5000L;
            while (calls[0] == 0 && FDateMillis.nowMillis() < deadline) {
                Thread.sleep(50);
            }
            Assertions.assertThat(Integer.valueOf(calls[0])).as("an applied layout asks its fill pass").isEqualTo(1);
            final File foreign = File.createTempFile("client-swing-apply-notify-foreign", ".xml");
            try {
                Files.writeStringToFile(foreign, "<?xml version='1.0'?>\n<root>\n"
                        + "\t<invesdwinLayoutVersion version=\"999\"/>\n</root>\n");
                Assertions.assertThat(PersistentLayoutManager.readVersionStamp(foreign))
                        .as("the foreign stamp is readable").isEqualTo(999);
                EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(foreign));
                Assertions.assertThat(Integer.valueOf(calls[0]))
                        .as("a refused file does not - the pass would only fight the layout still on screen")
                        .isEqualTo(1);
            } finally {
                foreign.delete();
            }
        } finally {
            file.delete();
        }
    }

    /**
     * The apply pass must not run on the caller's thread. The listeners it calls take a strategy listener's monitor,
     * and a strategy thread can be holding that monitor while it waits for the EDT inside the annotated
     * {@code ContentPane.showView} - called inline from the EDT, that is a cycle with no timeout on either side
     * (found by review 2026-12-16 at the lines: {@code AViewStrategyListener.onTickTimeFinished} is synchronized).
     * Pinned by the thread the listener actually ran on.
     */
    @Test
    public void theApplyPassRunsOffTheEventThread() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final File file = File.createTempFile("client-swing-apply-thread", ".xml");
        final String[] ranOn = new String[1];
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(file));
            layoutManager().addLayoutAppliedListener(() -> ranOn[0] = Thread.currentThread().getName());
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(file));
            final long deadline = FDateMillis.nowMillis() + 5000;
            while (ranOn[0] == null && FDateMillis.nowMillis() < deadline) {
                Thread.sleep(50);
            }
            Assertions.assertThat(ranOn[0]).as("the registered pass ran").isNotNull();
            Assertions.assertThat(Boolean.valueOf(ranOn[0].startsWith("AWT-EventQueue")))
                    .as("and not on the EDT: the EDT must never wait on a strategy thread's monitor [" + ranOn[0] + "]")
                    .isFalse();
        } finally {
            file.delete();
        }
    }

    /**
     * A layout applied over a session whose views are already open loads its own slots instead of keeping the views
     * that were active before it: every pre-existing view and placeholder is closed first and the file's own
     * placeholders stand in their place. Pinned by absence of the old views, presence of the file's slots and their
     * saved geometry.
     */
    @Test
    public void applyingALayoutOverAnOpenSessionLoadsItsOwnSlotsInsteadOfKeepingTheViews() throws Exception {
        startFromAnEmptyStation();
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final Map<String, String> before = DockingTestMeasurements.sizesOf(chart, orderDetails);
        Assertions.assertThat(before).as("two views open before the apply").hasSize(2);
        final String name = "Over An Open Session Cell";
        final File target = NamedLayouts.getFile(name);
        final boolean[] applied = new boolean[1];
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveNamedLayout(name, false));
            EventDispatchThreadUtil.invokeAndWait(() -> applied[0] = layoutManager().applyNamedLayout(name, false));
            Assertions.assertThat(Boolean.valueOf(applied[0])).as("the apply went through").isTrue();
            final boolean[] oldOpen = new boolean[2];
            final boolean[] slotsOpen = new boolean[2];
            EventDispatchThreadUtil.invokeAndWait(() -> {
                oldOpen[0] = contentPane.containsView(chart);
                oldOpen[1] = contentPane.containsView(orderDetails);
                slotsOpen[0] = contentPane.findView("chart") instanceof PlaceholderView;
                slotsOpen[1] = contentPane.findView("orderDetails") instanceof PlaceholderView;
            });
            Assertions.assertThat(Boolean.valueOf(oldOpen[0])).as("the pre-existing chart view is closed by the load")
                    .isFalse();
            Assertions.assertThat(Boolean.valueOf(oldOpen[1]))
                    .as("the pre-existing order details view is closed by the load").isFalse();
            Assertions.assertThat(chart.getDockable()).as("the old chart no longer owns a dockable").isNull();
            Assertions.assertThat(Boolean.valueOf(slotsOpen[0])).as("the file's chart slot stands").isTrue();
            Assertions.assertThat(Boolean.valueOf(slotsOpen[1])).as("the file's order details slot stands").isTrue();
            final Map<String, String> after = DockingTestMeasurements.sizesOf(contentPane.findView("chart"),
                    contentPane.findView("orderDetails"));
            Assertions.assertThat(after).as("the loaded slots stand in the saved regions" + DockingTestMeasurements.describe(after)).hasSize(2);
            for (final String id : before.keySet()) {
                Assertions.assertThat(areaOf(after.get(id)))
                        .as("[" + id + "] slot area within the settle tolerance of the saved geometry; before"
                                + DockingTestMeasurements.describe(before) + " after"
                                + DockingTestMeasurements.describe(after))
                        .isCloseTo(areaOf(before.get(id)),
                                org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
            }
        } finally {
            target.delete();
        }
    }


    /**
     * A layout applied to a running session loads the file's own slots and keeps them for late arrivals: a view named
     * by the file that arrives afterwards adopts the slot the file recorded, with the same region as the session that
     * wrote the file, and the session can save afterwards. No cleanup drops the slots a fill pass did not claim.
     */
    @Test
    public void aViewArrivingAfterAMidSessionApplyAdoptsItsRestoredSlot() throws Exception {
        //control: the pair as one session places and saves it
        startFromAnEmptyStation();
        final TestModelView controlChart = show("chart", WorkingAreaLocation.Center);
        final TestModelView controlLate = show("positionManager", WorkingAreaLocation.South);
        final Map<String, String> controlSizes = DockingTestMeasurements.sizesOf(controlChart, controlLate);
        final long controlSouth = areaOf(controlSizes.get("positionManager"));
        Assertions.assertThat(Long.valueOf(controlSouth)).as("the control south strip has an area").isPositive();

        final File file = File.createTempFile("client-swing-apply-then-arrive", ".xml");
        final File afterApply = File.createTempFile("client-swing-apply-then-save", ".xml");
        Assertions.assertThat(Boolean.valueOf(afterApply.delete())).isTrue();
        try {
            //the file DOES record positionManager, because it was open when the arrangement was written
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(file));
            startFromAnEmptyStation();
            //a running session that has only the chart open applies it: the chart is replaced by the file's slots
            show("chart", WorkingAreaLocation.Center);
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(file));
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart")))
                    .as("the apply loads its own chart slot").isTrue();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("positionManager")))
                    .as("the apply keeps the file's south slot for its late view").isTrue();
            //the view that the file names arrives only afterwards and adopts its slot
            final TestModelView late = show("positionManager", WorkingAreaLocation.South);
            final Map<String, String> afterSizes = DockingTestMeasurements.sizesOf(late);
            final long lateSouth = areaOf(afterSizes.get("positionManager"));
            Assertions.assertThat(Long.valueOf(lateSouth))
                    .as("the view the file named, arriving after the apply, gets the same region it would have had"
                            + " in the session that wrote the file (control " + controlSouth + ", late " + lateSouth
                            + ")")
                    .isCloseTo(Long.valueOf(controlSouth),
                            org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("positionManager")))
                    .as("the late view adopted the slot, so no placeholder is left standing for it").isFalse();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayoutAtomically(afterApply, "after adoption"));
            Assertions.assertThat(Boolean.valueOf(afterApply.isFile()))
                    .as("and the session can save afterwards").isTrue();
        } finally {
            file.delete();
            afterApply.delete();
        }
    }

    /**
     * The same file, two moments: a start and a running-session apply both load the file's own slots, and the file's
     * slots stay until their views arrive. The running-session apply closes the view that was already open and puts the
     * file's slots in its place instead of keeping the pre-existing view active beside them.
     */
    @Test
    public void aRunningSessionApplyLoadsTheFileSlotsInsteadOfKeepingTheOpenView() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        show("positionManager", WorkingAreaLocation.South);
        final File file = File.createTempFile("client-swing-running-vs-start", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(file));
            EventDispatchThreadUtil.invokeAndWait(() -> contentPane.reset());

            //first: the start case, nothing open when the file is applied
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(file));
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart")))
                    .as("a start loads the chart slot").isTrue();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("positionManager")))
                    .as("both file-named slots stand open").isTrue();

            //then: the running-session case, one view already on screen when the same file is applied again
            final TestModelView chart = show("chart", WorkingAreaLocation.Center);
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart")))
                    .as("the chart took its slot back").isFalse();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("positionManager")))
                    .as("the other is still a restored slot").isTrue();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(file));
            final boolean[] chartStillOpen = new boolean[1];
            EventDispatchThreadUtil.invokeAndWait(() -> chartStillOpen[0] = contentPane.containsView(chart));
            Assertions.assertThat(Boolean.valueOf(chartStillOpen[0]))
                    .as("the pre-existing chart view is closed by the running-session load").isFalse();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("chart")))
                    .as("the file's own chart slot stands in its place").isTrue();
            Assertions.assertThat(Boolean.valueOf(isSlotOpen("positionManager")))
                    .as("the file's south slot is loaded as well").isTrue();
        } finally {
            file.delete();
        }
    }


    /**
     * The guarantee for a session that is killed: the arrangement is already on disk, at most an interval old. Pinned at
     * the pass itself (the timer is the same call), including that a second pass REPLACES the first file rather than
     * leaving the older arrangement standing.
     */
    @Test
    public void theAutosavePassRewritesWhatIsOnScreen() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final File file = File.createTempFile("client-swing-autosave", ".xml");
        Assertions.assertThat(Boolean.valueOf(file.delete())).isTrue();
        try {
            layoutManager().runAutosavePass(file);
            Assertions.assertThat(Boolean.valueOf(file.isFile())).as("a pass writes the file").isTrue();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(file))
                    .as("with this build's stamp").isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
            final String first = Files.readFileToString(file);
            Assertions.assertThat(first).as("the chart is in it").contains("dock.single.chart");
            show("orderDetails", WorkingAreaLocation.East);
            layoutManager().runAutosavePass(file);
            Assertions.assertThat(Files.readFileToString(file))
                    .as("the next pass replaces it with the newer arrangement")
                    .contains("dock.single.orderDetails").isNotEqualTo(first);
            Assertions.assertThat(PersistentLayoutManager.stagedFilesOf(file).length)
                    .as("and leaves no staged sibling").isZero();
        } finally {
            file.delete();
        }
    }

    @Test
    public void theAutosavePassSkipsAnUnchangedTargetAndPublishesOnlyRealChanges() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final File file = File.createTempFile("client-swing-autosave-skip", ".xml");
        Assertions.assertThat(Boolean.valueOf(file.delete())).isTrue();
        try {
            layoutManager().runAutosavePass(file);
            Assertions.assertThat(layoutManager().wasLastSaveLogged())
                    .as("the staged autosave write suppresses the every-interval Layout written line").isFalse();
            final String first = Files.readFileToString(file);
            final long stableStamp = 1_000_000_000_000L;
            Assertions.assertThat(Boolean.valueOf(file.setLastModified(stableStamp)))
                    .as("the target can carry a sentinel mtime").isTrue();

            //same screen, same completed staged document: the diff check leaves target bytes and mtime untouched
            layoutManager().runAutosavePass(file);
            Assertions.assertThat(Files.readFileToString(file))
                    .as("unchanged layout bytes stay identical").isEqualTo(first);
            Assertions.assertThat(Long.valueOf(file.lastModified()))
                    .as("unchanged layout is not moved/published - the sentinel mtime survives")
                    .isEqualTo(Long.valueOf(stableStamp));
            Assertions.assertThat(PersistentLayoutManager.stagedFilesOf(file).length)
                    .as("the staged sibling is cleaned even on the skip path").isZero();

            //real arrangement change still publishes and updates the target
            show("orderDetails", WorkingAreaLocation.East);
            layoutManager().runAutosavePass(file);
            Assertions.assertThat(Files.readFileToString(file))
                    .as("a changed arrangement publishes")
                    .contains("dock.single.orderDetails").isNotEqualTo(first);
            Assertions.assertThat(Long.valueOf(file.lastModified())).as("published target mtime advances")
                    .isNotEqualTo(Long.valueOf(stableStamp));
            Assertions.assertThat(PersistentLayoutManager.stagedFilesOf(file).length).isZero();
        } finally {
            file.delete();
        }
    }

    @Test
    public void thePublishedLayoutDiffComparesWholeContentInsteadOfLengthAlone() throws Exception {
        final File published = File.createTempFile("client-swing-diff-published", ".xml");
        final File staged = File.createTempFile("client-swing-diff-staged", ".xml");
        try {
            Files.writeStringToFileIfDifferent(published, "same bytes");
            Files.writeStringToFileIfDifferent(staged, "same bytes");
            Assertions.assertThat(PersistentLayoutManager.isPublishedLayoutUnchanged(published, staged))
                    .as("equal completed documents skip the publish").isTrue();

            Files.writeStringToFileIfDifferent(staged, "same bytez");
            Assertions.assertThat(PersistentLayoutManager.isPublishedLayoutUnchanged(published, staged))
                    .as("equal length still differs in content").isFalse();

            Files.writeStringToFileIfDifferent(published, "longer document");
            Assertions.assertThat(PersistentLayoutManager.isPublishedLayoutUnchanged(published, staged))
                    .as("a length difference skips the read and counts as changed").isFalse();

            published.delete();
            Assertions.assertThat(PersistentLayoutManager.isPublishedLayoutUnchanged(published, staged))
                    .as("a missing target must publish").isFalse();
        } finally {
            published.delete();
            staged.delete();
        }
    }

    @Test
    public void theShutdownSaveSkipsAnUnchangedLayoutAndPublishesAChangedArrangement() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        final File file = File.createTempFile("client-swing-teardown-diff", ".xml");
        Assertions.assertThat(Boolean.valueOf(file.delete())).isTrue();
        try {
            layoutManager().runAutosavePass(file);
            Assertions.assertThat(layoutManager().wasLastSaveLogged())
                    .as("the staged autosave write suppresses the every-interval Layout written line").isFalse();
            final String first = Files.readFileToString(file);
            final long stableStamp = 1_000_000_000_000L;
            Assertions.assertThat(Boolean.valueOf(file.setLastModified(stableStamp))).isTrue();

            layoutManager().saveLayoutAtShutdown(file);
            Assertions.assertThat(Files.readFileToString(file))
                    .as("unchanged teardown save leaves the published file untouched").isEqualTo(first);
            Assertions.assertThat(Long.valueOf(file.lastModified()))
                    .as("unchanged teardown did not move the target").isEqualTo(Long.valueOf(stableStamp));

            show("orderDetails", WorkingAreaLocation.East);
            layoutManager().saveLayoutAtShutdown(file);
            Assertions.assertThat(Files.readFileToString(file))
                    .as("changed arrangement is published by teardown")
                    .contains("dock.single.orderDetails").isNotEqualTo(first);
            Assertions.assertThat(Long.valueOf(file.lastModified())).isNotEqualTo(Long.valueOf(stableStamp));
            Assertions.assertThat(PersistentLayoutManager.stagedFilesOf(file).length).isZero();
        } finally {
            file.delete();
        }
    }

    /**
     * The house law for a periodic task: its body must contain itself, because one throw cancels the schedule for good
     * and the default handler does not report the death. Pinned as a no-throw claim on a target that cannot be
     * written - the pass reports the failure, it does not propagate it.
     */
    @Test
    public void theAutosavePassCannotCancelItselfWithAThrow() throws Exception {
        startFromAnEmptyStation();
        show("chart", WorkingAreaLocation.Center);
        //a target that fails outside saveLayout's own try/catch: getStagingFile(null) is a NullPointerException that
        //would propagate and cancel the schedule for good if the pass did not contain itself
        try {
            layoutManager().runAutosavePass(null);
            Assertions.assertThat(Boolean.valueOf(true))
                    .as("the pass returned instead of throwing, which is what would cancel the schedule").isTrue();
        } catch (final Throwable t2) {
            Assertions.fail("the periodic body must contain itself, but it propagated " + t2);
        }
        final File blocker = File.createTempFile("client-swing-autosave-blocker", ".dir");
        final File unwritable = new File(blocker.getAbsolutePath() + "/nested/layout.xml");
        try {
            layoutManager().runAutosavePass(unwritable);
            Assertions.assertThat(Boolean.valueOf(unwritable.isFile()))
                    .as("nothing was written through a parent that is a file").isFalse();
        } finally {
            blocker.delete();
        }
    }

}
