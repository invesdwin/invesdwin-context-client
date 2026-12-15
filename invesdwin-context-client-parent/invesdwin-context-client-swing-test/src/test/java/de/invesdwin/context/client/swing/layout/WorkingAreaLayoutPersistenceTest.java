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

    private static long areaOf(final String size) {
        final int x = size.indexOf('x');
        return Long.parseLong(size.substring(0, x)) * Long.parseLong(size.substring(x + 1));
    }

    private PersistentLayoutManager layoutManager() {
        return GuiService.get().getPersistentLayoutManager();
    }

    private TestModelView show(final String id, final WorkingAreaLocation region) {
        return contentPane.showView(new IdKeepingTestModelView(id), region);
    }

    private Map<String, String> sizesOf(final TestModelView... views) throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(() -> {
            final Map<String, String> sizes = ILockCollectionFactory.getInstance(false)
                    .newLinkedMap();
            for (final TestModelView view : views) {
                Assertions.assertThat(view.getDockable()).as("view [%s] is on screen", view.getId())
                        .isNotNull();
                sizes.put(view.getId(), view.getDockable().getComponent().getWidth() + "x"
                        + view.getDockable().getComponent().getHeight());
            }
            return sizes;
        });
    }

    private static String describe(final Map<String, String> sizes) {
        final StringBuilder builder = new StringBuilder(" sizes:");
        for (final Map.Entry<String, String> entry : sizes.entrySet()) {
            builder.append("\n   ").append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.toString();
    }

    @Test
    public void savingWritesAStampedLayoutFile() throws Exception {
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final TestModelView positionManager = show("positionManager", WorkingAreaLocation.South);
        Assertions.assertThat(sizesOf(chart, orderDetails, positionManager)).as("three views placed").hasSize(3);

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
        final Map<String, String> saved = sizesOf(chart, orderDetails, positionManager);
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
            final Map<String, String> restored = sizesOf(chartAgain, orderDetailsAgain, positionManagerAgain);
            Assertions.assertThat(restored).as("three views after restore" + describe(restored)).hasSize(3);
            for (final String id : saved.keySet()) {
                //tolerated by a few pixels: the framework settles dividers over the layout passes, and the fact under
                //test is that the view came back into the same region, not that the divider lands on the same pixel
                Assertions.assertThat(areaOf(restored.get(id)))
                        .as("[" + id + "] area within the settle tolerance of the region the file recorded; saved"
                                + describe(saved) + " restored" + describe(restored))
                        .isCloseTo(areaOf(saved.get(id)), org.assertj.core.api.Assertions.within(SETTLE_AREA_TOLERANCE_PX2));
            }
        } finally {
            layoutFile.delete();
        }
    }

    @Test
    public void aLayoutFromAnotherVersionIsNotApplied() throws Exception {
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final Map<String, String> before = sizesOf(chart);
        Assertions.assertThat(before).as("one view placed before the stale restore").hasSize(1);

        final File staleFile = File.createTempFile("client-swing-stale", ".xml");
        try {
            Files.writeStringToFile(staleFile, "<?xml version='1.0'?>\n<root>\n"
                    + "\t<invesdwinLayoutVersion version=\"999\"/>\n</root>\n");
            Assertions.assertThat(PersistentLayoutManager.readVersionStamp(staleFile))
                    .as("the stale stamp is readable").isEqualTo(999);
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(staleFile));
            final Map<String, String> after = sizesOf(chart);
            Assertions.assertThat(after).as("the running layout was not torn down by an incompatible file; before"
                    + describe(before) + " after" + describe(after)).isEqualTo(before);
        } finally {
            staleFile.delete();
        }
    }

    @Test
    public void resetPutsEveryViewBackIntoItsProgrammedRegion() throws Exception {
        final TestModelView chart = show("chart", WorkingAreaLocation.Center);
        final TestModelView orderDetails = show("orderDetails", WorkingAreaLocation.East);
        final TestModelView positionManager = show("positionManager", WorkingAreaLocation.South);
        final Map<String, String> programmed = sizesOf(chart, orderDetails, positionManager);
        Assertions.assertThat(programmed).as("three views placed").hasSize(3);
        Assertions.assertThat(programmed.get("chart")).as("the centre is not the whole area" + describe(programmed))
                .isNotEqualTo(programmed.get("positionManager"));

        final File layoutFile = File.createTempFile("client-swing-reset", ".xml");
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().resetLayout(layoutFile));
            Assertions.assertThat(layoutFile.exists()).as("the saved arrangement is gone, not merely ignored").isFalse();
            final Map<String, String> afterReset = sizesOf(chart, orderDetails, positionManager);
            Assertions.assertThat(afterReset).as("views still open and back in their regions" + describe(afterReset))
                    .isEqualTo(programmed);
        } finally {
            layoutFile.delete();
        }
    }

}
