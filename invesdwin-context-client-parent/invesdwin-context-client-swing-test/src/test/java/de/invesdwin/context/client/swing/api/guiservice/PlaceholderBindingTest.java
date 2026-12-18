package de.invesdwin.context.client.swing.api.guiservice;

import java.io.File;
import java.util.Map;
import java.util.Set;

import javax.annotation.concurrent.NotThreadSafe;

import org.junit.jupiter.api.Test;

import bibliothek.util.Path;
import de.invesdwin.context.client.swing.TestModel;
import de.invesdwin.context.client.swing.TestModelView;
import de.invesdwin.context.client.swing.TestRichApplication;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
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
 * The two seams a placeholder binding can fail at: the id the layout file names, and the bookkeeping when a real view
 * adopts a placeholder. Both were found while reviewing the early-UI work and both are fixed here.
 * <p>
 * The ids the application's views use are model-derived composites ({@code "ChartView - <chart model>"}), and the
 * framework escapes a dot inside a path segment as {@code \.} ({@code Path.encodeSegment}). Reading the id as "the part
 * after the last dot" therefore returns a fragment of the id whenever the id contains one - a placeholder that no view
 * can ever bind to, which on an early-UI start also means a layout that is never saved again.
 * <p>
 * The second failure is invisible from the outside: {@code AView.replaceView} hands its dockable to the arriving view and
 * nulls the placeholder's, so anything that asks the placeholder for its unique id AFTER that call reads null and
 * removes nothing from the class-indexed view map. The placeholder stays registered for the rest of the session.
 */
@NotThreadSafe
public class PlaceholderBindingTest extends ATest {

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

    private void startFromAnEmptyStation() throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            contentPane.reset();
            contentPane.reapplyRegions();
        });
    }

    @Test
    public void aViewIdContainingDotsIsReadBackIntact() throws Exception {
        //the id shape the trading app really produces, encoded exactly the way the framework encodes it
        final String viewId = "ChartView - FDAX.F2026.Germany";
        final String encoded = Path.encodeSegment(viewId);
        Assertions.assertThat(encoded).as("the framework escapes the dots of a dotted id").contains("\\.");

        final File layoutFile = File.createTempFile("client-swing-dotted-id", ".xml");
        try {
            Files.writeStringToFile(layoutFile, "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                    + "<control>\n\t<placeholder>dock." + "single." + encoded + "</placeholder>\n</control>\n");
            final Set<String> ids = PersistentLayoutManager.extractPlaceholders(layoutFile);
            Assertions.assertThat(ids).as("the id the file names, read back whole").containsExactly(viewId);
        } finally {
            layoutFile.delete();
        }
    }

    @Test
    public void anAdoptedPlaceholderLeavesTheClassIndex() throws Exception {
        startFromAnEmptyStation();
        final String viewId = "OrderDetails - F.DAX.2026";
        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.showView(new PlaceholderView(viewId),
                WorkingAreaLocation.East, false));
        final Map<String, AView<?, ?>> placeholders = contentPane.openViewsByClass(PlaceholderView.class);
        Assertions.assertThat(placeholders).as("the placeholder is registered").containsKey(viewId);

        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.showView(new IdKeepingTestModelView(viewId),
                WorkingAreaLocation.Center, false));

        Assertions.assertThat(contentPane.findView(viewId)).as("the real view took the placeholder's slot").isNotNull();
        Assertions.assertThat(contentPane.openViewsByClass(PlaceholderView.class))
                .as("and the placeholder is gone from the class index too - the id has to be read before replaceView"
                        + " nulls the placeholder's dockable, or the removal deletes nothing").isEmpty();
    }


    /**
     * The set {@code extractPlaceholders} returns is not a local: {@code restoreLayout} assigns it straight to
     * {@code restoredPlaceholderIds}, where both declaration routes write and the EDT reads it. A single-threaded
     * cell cannot see a race, but it CAN see which factory produced the one set that becomes shared state - the
     * unsafe factory was reachable again on every restore until the 18.12 fix (audit panel). The cell lives in this
     * package because the seam is package-visible on purpose.
     */
    @Test
    public void theRestoreHandsItsBookToTheThreadSafeFactory() throws Exception {
        final File layoutFile = File.createTempFile("placeholder-book-factory", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            Assertions.assertThat(Files.writeStringToFileIfDifferent(layoutFile,
                    "<layout><placeholder>dock.single.bookShapeTest</placeholder></layout>"))
                    .as("the test layout is written").isTrue();
            final Set<String> ids = PersistentLayoutManager.extractPlaceholders(layoutFile);
            Assertions.assertThat(ids).as("the file's placeholder is read back").contains("bookShapeTest");
            Assertions.assertThat(ids.getClass())
                    .as("this set becomes the live provenance book - it must be the safe factory's kind")
                    .isEqualTo(ILockCollectionFactory.getInstance(true).newLinkedSet().getClass());
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }
}
