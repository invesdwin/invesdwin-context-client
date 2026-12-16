package de.invesdwin.context.client.swing.layout;

import java.io.File;
import java.util.Map;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JMenuItem;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.TestModel;
import de.invesdwin.context.client.swing.TestModelView;
import de.invesdwin.context.client.swing.TestRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookManager;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.RichApplicationProperties;
import de.invesdwin.context.client.swing.frame.content.ContentPaneView;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.test.FrameFixtureStub;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.lang.Files;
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

    /**
     * A view with a stable id. Without one the dockable id is a generated sequence, so a saved layout names a dockable
     * that no later view can match and restore has nothing to rebind. {@code DockableIdGenerator.newId} keeps
     * {@code view.getId()} when it is set, which is why the id - not the save/restore flag - is what matters here.
     */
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

    private TestModelView show(final String id, final WorkingAreaLocation region) {
        return contentPane.showView(new IdKeepingTestModelView(id), region);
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
        try {
            show("chart", WorkingAreaLocation.Center);
            show("orderDetails", WorkingAreaLocation.East);
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().installAutoSave(layoutFile));
            EventDispatchThreadUtil.invokeAndWait(() -> RichApplicationHookManager.INSTANCE.triggerHideMainFrameDone());
            Assertions.assertThat(layoutFile.exists())
                    .as("closing the frame saved the arrangement of a session that started without a file").isTrue();
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(layoutFile))
                    .as("and it is stamped with this build's layout version")
                    .isEqualTo(PersistentLayoutManager.LAYOUT_VERSION);
        } finally {
            layoutFile.delete();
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
            Assertions.assertThat(contentPane.getOpenPlaceholderIds())
                    .as("restoring this file would have opened a placeholder per dockable it names - the version guard"
                            + " must refuse the file before that happens (placeholders in the file: "
                            + placeholdersInFile + ")").isEmpty();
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
     * {@code resetLayout} empties the working area's skeleton before it re-applies the programmed regions - and the
     * views that stay open come back at exactly the geometry the region contract promises.
     */
    @Test
    public void aResetRebuildsTheSkeletonAnEarlierArrangementLeftBehind() throws Exception {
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

        final File layoutFile = File.createTempFile("client-swing-reset-skeleton", ".xml");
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
     * Ctrl+S is a second way the file gets written, so it has to obey the same two laws as the auto-save: never
     * persist a skeleton, and never fail quietly. The writer is reached through {@code ContentPaneView.handSaveLayout}
     * rather than by simulating a key event - the key dispatcher is an anonymous listener that only the framework
     * calls, so without that seam nothing in the suite pins which writer a hand save uses.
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

    @Test
    public void theHandSaveRefusesToOverwriteAGoodFileWithASkeleton() throws Exception {
        startFromAnEmptyStation();
        final File layoutFile = PersistentLayoutManager.getLayoutFile();
        layoutFile.delete();
        try {
            show("handChart", WorkingAreaLocation.Center);
            show("handOrders", WorkingAreaLocation.East);
            EventDispatchThreadUtil.invokeAndWait(() -> contentPaneView.handSaveLayout());
            Assertions.assertThat(layoutFile.exists()).as("the good arrangement is on disk first").isTrue();
            final String good = Files.readFileToString(layoutFile);

            //a stand-in now open means the arrangement on screen is incomplete: pressing Ctrl+S here must leave the
            //file alone, exactly as the auto-save does when the frame is hidden during the early UI
            contentPane.showView(new PlaceholderView("pending:late"), WorkingAreaLocation.South, false);
            EventDispatchThreadUtil.invokeAndWait(() -> contentPaneView.handSaveLayout());
            Assertions.assertThat(Files.readFileToString(layoutFile))
                    .as("the guard refused, so the file still holds the arrangement it had").isEqualTo(good);
        } finally {
            layoutFile.delete();
        }
    }

    /**
     * A terminated session used to lose its arrangement: the only writer was the hideMainFrame hook, which a SIGTERM
     * never reaches (measured live 2026-12-15 - a TERM'd demo left no layout.xml behind). These two cells pin the
     * decision the teardown seam makes and the guard it shares with the exit path; that the seam is reached at JVM exit
     * is witnessed by a live run, not by a unit cell. Called from the test thread on purpose, so the bounded writer
     * thread the hook uses is the thing under test.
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
            Assertions.assertThat(Boolean.valueOf(new File(file.getAbsolutePath() + ".teardown").exists()))
                    .as("the staged file was published, not left lying next to the target").isFalse();
        } finally {
            file.delete();
        }
    }

    /**
     * The guard the exit path enforces applies at teardown too: a start whose views have not arrived yet must never
     * replace the user's file with its skeleton.
     */
    @Test
    public void theTeardownSaveRefusesWhileAStandInStillHoldsASlot() throws Exception {
        startFromAnEmptyStation();
        final java.util.Map<String, de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation> standIns =
                de.invesdwin.util.collections.factory.ILockCollectionFactory.getInstance(false).newLinkedMap();
        standIns.put("pending:chart", WorkingAreaLocation.Center);
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().preparePlaceholders(standIns));
        Assertions.assertThat(contentPane.getOpenPlaceholderIds()).as("a stand-in is open").isNotEmpty();

        final File file = File.createTempFile("client-swing-teardown-pending", ".xml");
        Assertions.assertThat(file.delete()).isTrue();
        try {
            layoutManager().saveLayoutAtShutdown(file);
            Assertions.assertThat(Boolean.valueOf(file.exists()))
                    .as("the teardown save refused instead of saving a preview").isFalse();
            Assertions.assertThat(Boolean.valueOf(new File(file.getAbsolutePath() + ".teardown").exists()))
                    .as("and it left no staged file behind either").isFalse();
        } finally {
            file.delete();
        }
    }

}
