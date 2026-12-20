package de.invesdwin.context.client.swing.layout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.TestModel;
import de.invesdwin.context.client.swing.TestModelView;
import de.invesdwin.context.client.swing.TestRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.content.ContentPaneDockable;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.time.date.millis.FDateMillis;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import jakarta.inject.Inject;

/**
 * The slots a restored layout leaves standing until their views arrive. A saved file names dockables this session has
 * not opened yet; {@code restoreLayout} puts a {@link PlaceholderView} under each id first so the framework keeps the
 * slot and geometry the file recorded, and a view arriving under the same id adopts that placeholder rather than closing
 * it and asking for its location again.
 * <p>
 * A restored slot is never a half-built preview: it is the arrangement the user saved, so it never blocks a save. A
 * running session that applies a layout drops the slots its fill pass did not claim, while a start keeps them until the
 * views arrive. The composer owns every fresh start, so the only placeholders in production are the ones a file named.
 */
@NotThreadSafe
public class RestoredPlaceholderTest extends ATest {

    /** The same tolerance the save/restore cells use: a restored region settles its dividers. */
    private static final long SETTLE_AREA_TOLERANCE_PX2 = 40_000L;

    @Inject
    private ContentPane contentPane;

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
     * A view whose dockable id is a composite of the view class and its model, built the way the trading products build
     * theirs. The composite is produced by a static taking the model, so a restored slot can match the view by the same
     * id the view itself carries.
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

    private PersistentLayoutManager layoutManager() {
        return GuiService.get().getPersistentLayoutManager();
    }

    private void startFromAnEmptyStation() throws Exception {
        EventDispatchThreadUtil.invokeAndWait(() -> {
            contentPane.reset();
            contentPane.reapplyRegions();
        });
    }

    private AView<?, ?> view(final String id) {
        return contentPane.findView(id);
    }

    private void showAppViews() {
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("strategyDetails"), WorkingAreaLocation.East, false);
        contentPane.showView(new IdKeepingTestModelView("positionManager"), WorkingAreaLocation.South, false);
        contentPane.showView(new IdKeepingTestModelView("alerts"), WorkingAreaLocation.South, false);
    }

    private void assertSlotOpen(final String id) throws Exception {
        final boolean[] slotOpen = new boolean[1];
        EventDispatchThreadUtil.invokeAndWait(() -> {
            slotOpen[0] = contentPane.findView(id) instanceof PlaceholderView;
        });
        Assertions.assertThat(Boolean.valueOf(slotOpen[0])).as("[" + id + "] stands in as a restored slot").isTrue();
    }

    private void assertNoSlot(final String... ids) throws Exception {
        for (final String id : ids) {
            final boolean[] slotOpen = new boolean[1];
            EventDispatchThreadUtil.invokeAndWait(() -> {
                slotOpen[0] = contentPane.findView(id) instanceof PlaceholderView;
            });
            Assertions.assertThat(Boolean.valueOf(slotOpen[0])).as("[" + id + "] is not standing as a slot").isFalse();
        }
    }

    private static long areaOf(final String size) {
        final int x = size.indexOf('x');
        return Long.parseLong(size.substring(0, x)) * Long.parseLong(size.substring(x + 1));
    }

    @Test
    public void aRestoreCreatesASlotForEveryIdTheFileNames() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File layoutFile = File.createTempFile("client-swing-restore-slots", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            for (final String id : List.of("chart", "orderDetails", "strategyDetails", "positionManager", "alerts")) {
                assertSlotOpen(id);
            }
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * A running-session cleanup waits off the EDT for its fill passes. If a second layout is restored while that wait
     * is in progress, the stale cleanup must not drain the newer restore's slots: the generation it was armed for is
     * no longer current. Without this guard the first apply's coordinator drops the second restore's slots, which a
     * start is supposed to keep for its arriving views.
     */
    @Test
    public void aSecondRestoreIsNotDrainedByTheFirstRestoresLateCleanup() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File first = File.createTempFile("client-swing-restore-first", ".xml");
        Assertions.assertThat(Boolean.valueOf(first.delete())).isTrue();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(first));

        startFromAnEmptyStation();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);
        contentPane.showView(new IdKeepingTestModelView("orderDetails"), WorkingAreaLocation.East, false);
        final File second = File.createTempFile("client-swing-restore-second", ".xml");
        Assertions.assertThat(Boolean.valueOf(second.delete())).isTrue();
        EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(second));

        startFromAnEmptyStation();
        contentPane.showView(new IdKeepingTestModelView("chart"), WorkingAreaLocation.Center, false);

        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicBoolean blockFirstPass = new AtomicBoolean(true);
        layoutManager().addLayoutAppliedListener(() -> {
            if (blockFirstPass.getAndSet(false)) {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(first));
            Assertions.assertThat(Boolean.valueOf(entered.await(5, TimeUnit.SECONDS)))
                    .as("the first apply's fill pass is held so its cleanup cannot finish yet").isTrue();

            //a second layout is restored while the first apply's cleanup waits: this is a start, so its slots must stay
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(second));
            assertSlotOpen("chart");
            assertSlotOpen("orderDetails");

            release.countDown();
            final long deadline = FDateMillis.nowMillis() + 5000L;
            boolean alive = true;
            while (alive && FDateMillis.nowMillis() < deadline) {
                alive = false;
                for (final Thread thread : Thread.getAllStackTraces().keySet()) {
                    if ("layout-apply-drop".equals(thread.getName()) && thread.isAlive()) {
                        alive = true;
                        break;
                    }
                }
                if (alive) {
                    Thread.sleep(20);
                }
            }
            Assertions.assertThat(Boolean.valueOf(alive)).as("the stale cleanup coordinator finished").isFalse();
            //its late EDT cleanup ran and saw the newer restore generation: the newer slots are still standing
            assertSlotOpen("chart");
            assertSlotOpen("orderDetails");
        } finally {
            release.countDown();
            Files.deleteQuietly(first);
            Files.deleteQuietly(second);
        }
    }

    /**
     * A view arrives under an id the file recorded and takes over that very slot: the placeholder's dockable object is
     * handed over intact - split node, leaf and tab position with it - and the slot's chrome becomes the arriving view's.
     * The sibling slot the file also recorded stays standing for its own view.
     */
    @Test
    public void aViewWithARestoredSlotsIdAdoptsItsSlotWhereItStands() throws Exception {
        startFromAnEmptyStation();
        final String mine = IdDeclaredAheadTestModelView.idFor("model:pm");
        final String sibling = IdDeclaredAheadTestModelView.idFor("model:alerts");
        contentPane.showView(new IdDeclaredAheadTestModelView("model:pm"), WorkingAreaLocation.South, false);
        contentPane.showView(new IdDeclaredAheadTestModelView("model:alerts"), WorkingAreaLocation.South, false);

        final File layoutFile = File.createTempFile("client-swing-restore-adopt", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));

            final PlaceholderView placeholder = (PlaceholderView) view(mine);
            Assertions.assertThat(placeholder).as("[" + mine + "] stands in as a restored slot").isNotNull();
            Assertions.assertThat(Boolean.valueOf(view(sibling) instanceof PlaceholderView))
                    .as("[" + sibling + "] stands in too").isTrue();

            final ContentPaneDockable reserved = (ContentPaneDockable) placeholder.getDockable();
            final String reservedTitle = reserved.getTitleText();
            final String reservedToolTip = reserved.getTitleToolTip();
            final String expectedReservedTitle = PlaceholderView.capForTab(PlaceholderView.displayName(mine));
            Assertions.assertThat(reservedTitle).as("the restored slot shows its humanised id until the view arrives")
                    .isEqualTo(expectedReservedTitle);
            Assertions.assertThat(reservedToolTip).as("and its hover text describes the reservation")
                    .isEqualTo(placeholder.getDescription());
            Assertions.assertThat(Boolean.valueOf(reserved.getTitleIcon() != null))
                    .as("the placeholder stamps its own quiet glyph").isTrue();

            final IdDeclaredAheadTestModelView arriving = new IdDeclaredAheadTestModelView("model:pm");
            contentPane.showView(arriving, WorkingAreaLocation.South, false);

            Assertions.assertThat(Boolean.valueOf(contentPane.containsView(arriving))).as("the view is open").isTrue();
            Assertions.assertThat(view(mine))
                    .as("the space is still open - it is now filled by the view itself, not closed and re-added")
                    .isSameAs(arriving);
            Assertions.assertThat(Boolean.valueOf(view(sibling) instanceof PlaceholderView))
                    .as("the sibling slot survives the arrival").isTrue();
            assertNoSlot(mine);

            //geometry read against the sibling placeholder: the arriving view and the placeholder that is still waiting
            //share one leaf, so they have the same bounds. That is the proof it landed where its slot stood.
            final Map<String, String> bounds = DockingTestMeasurements.sizesOf(view(sibling), arriving);
            Assertions.assertThat(bounds).as("both dockables measured").hasSize(2);
            final int[] siblingSize = DockingTestMeasurements.parse(bounds.get(sibling));
            final int[] mineSize = DockingTestMeasurements.parse(bounds.get(mine));
            Assertions.assertThat(mineSize[0]).as("one leaf, same width" + DockingTestMeasurements.describe(bounds))
                    .isCloseTo(siblingSize[0], org.assertj.core.api.Assertions.within(1));
            Assertions.assertThat(mineSize[1]).as("one leaf, same height" + DockingTestMeasurements.describe(bounds))
                    .isCloseTo(siblingSize[1], org.assertj.core.api.Assertions.within(1));

            //the identity law: the adopted dockable answers to the VIEW's id, so the next save records a name the next
            //start can rebind, and the SAME dockable object carries the slot's split node, leaf and tab position
            Assertions.assertThat(arriving.getDockableUniqueId()).as("the arriving view's own dockable id")
                    .isEqualTo(arriving.getId());
            Assertions.assertThat(arriving.getDockable())
                    .as("the placeholder's dockable object itself was handed over - adoption, not close and re-add")
                    .isSameAs(reserved);

            //the chrome moved with it: a filled space must stop advertising the reservation
            final ContentPaneDockable adopted = (ContentPaneDockable) arriving.getDockable();
            final String expectedTitle = arriving.getTitle() != null ? arriving.getTitle() : adopted.getUniqueId();
            Assertions.assertThat(adopted.getTitleText()).as("the tab text comes from the arriving view now")
                    .isEqualTo(expectedTitle);
            Assertions.assertThat(adopted.getTitleText()).as("and is no longer the placeholder's title")
                    .isNotEqualTo(reservedTitle);
            Assertions.assertThat(adopted.getTitleToolTip()).as("the hover text moved too")
                    .isNotEqualTo(reservedToolTip);
            Assertions.assertThat(adopted.getTitleIcon()).as("the reservation glyph is gone with the reservation")
                    .isSameAs(arriving.getIcon());
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * A restored slot belongs to the file and to the view id it names - a different view arriving in the same region must
     * not wipe it. Closing the other slots would mean a view arriving later could no longer adopt the place the file
     * recorded for it.
     */
    @Test
    public void aViewWithNoMatchingSlotLeavesRestoredSlotsStanding() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File layoutFile = File.createTempFile("client-swing-restore-unmatched", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));

            contentPane.showView(new IdKeepingTestModelView("stranger"), WorkingAreaLocation.East, false);
            Assertions.assertThat(view("stranger")).as("the unmatched view opened").isNotNull();
            Assertions.assertThat(Boolean.valueOf(view("stranger") instanceof PlaceholderView))
                    .as("it is a real view, not a slot").isFalse();
            for (final String id : List.of("chart", "orderDetails", "strategyDetails", "positionManager", "alerts")) {
                assertSlotOpen(id);
            }
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The presentation rules of a placeholder: the tab shows a humanised, tab-safe form of the id, the binding key stays
     * the raw id {@code showView} matches on, and the body names what will arrive without leaking a composite id.
     */
    @Test
    public void aPlaceholderHumanisesItsIdAndBindsByItsId() throws Exception {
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

        final PlaceholderView placeholder = new PlaceholderView("orderDetails");
        Assertions.assertThat(placeholder.getId()).as("the raw id is the binding key").isEqualTo("orderDetails");
        Assertions.assertThat(placeholder.getDockableUniqueId()).as("presentation does not change the binding key")
                .isEqualTo("orderDetails");
        Assertions.assertThat(placeholder.getTitle()).as("the tab reads the humanised form").isEqualTo("Order Details");

        final JPanel panel = placeholder.getComponent();
        Assertions.assertThat(Boolean.valueOf(panel.isFocusable())).as("a reserved space must not take focus").isFalse();
        final List<String> texts = new ArrayList<>();
        collectText(panel, texts);
        Assertions.assertThat(texts).as("the space names what will arrive, and prints no internal composite")
                .containsExactly("Order Details", "waiting for this view");

        //both words are written in the same ink: quietness comes from size, italic and the glyph, not from faded text
        final List<JLabel> words = new ArrayList<>();
        collectLabelsOfType(placeholder.getComponent(), words);
        Assertions.assertThat(Integer.valueOf(words.size())).as("the name and the caption are both text labels")
                .isGreaterThanOrEqualTo(Integer.valueOf(2));
        for (final JLabel word : words) {
            Assertions.assertThat(word.getForeground())
                    .as("[" + word.getText() + "] is drawn in the theme's text colour, not a faded one")
                    .isEqualTo(UIManager.getColor("Label.foreground"));
        }
    }

    private void collectText(final java.awt.Container container, final List<String> into) {
        for (final java.awt.Component c : container.getComponents()) {
            if (c instanceof JLabel) {
                final String text = ((JLabel) c).getText();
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

    private void collectLabelsOfType(final java.awt.Container container, final List<JLabel> into) {
        for (final java.awt.Component c : container.getComponents()) {
            if (c instanceof JLabel && ((JLabel) c).getIcon() == null) {
                into.add((JLabel) c);
            }
            if (c instanceof java.awt.Container) {
                collectLabelsOfType((java.awt.Container) c, into);
            }
        }
    }

    /**
     * Restored slots ARE the arrangement, not an incomplete frame: a session that restores a file and has registered
     * nothing yet must still be able to save what is on screen. There is no save guard counting open placeholders any
     * more, so this pins that the ordinary save passes straight through.
     */
    @Test
    public void aRestoredSlotNeverBlocksASave() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final File written = File.createTempFile("client-swing-restored-save", ".xml");
        Assertions.assertThat(Boolean.valueOf(written.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(written));
            Assertions.assertThat(Boolean.valueOf(written.isFile())).as("baseline save lands").isTrue();

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(written));
            assertSlotOpen("chart");
            final File again = File.createTempFile("client-swing-restored-save-again", ".xml");
            Assertions.assertThat(Boolean.valueOf(again.delete())).isTrue();
            try {
                EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(again));
                Assertions.assertThat(Boolean.valueOf(again.isFile()))
                        .as("a frame whose placeholders all came from the file is the arrangement").isTrue();
                Assertions.assertThat(again.length()).as("and it re-emits them at a comparable size")
                        .isGreaterThan(Integer.valueOf(1000));
            } finally {
                Files.deleteQuietly(again);
            }
        } finally {
            Files.deleteQuietly(written);
        }
    }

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
        Assertions.assertThat(view("orderDetails")).as("the closed view is gone").isNull();
        assertNoSlot("chart", "orderDetails");

        final File layoutFile = File.createTempFile("client-swing-closed-keeps-slot", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().saveLayout(layoutFile));
            final String xml = Files.readFileToString(layoutFile);
            Assertions.assertThat(xml).as("the view the user closed keeps its place in the file")
                    .contains("dock.single.orderDetails");
            Assertions.assertThat(xml).as("and the open one is there too").contains("dock.single.chart");
        } finally {
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * A hand-tuned restored layout stays exactly as tuned when its real views arrive: they bind to the slots the file
     * recorded, so the arrangement the user saved is never flattened back into the programmed geometry. The file is
     * edited through the framework's own {@code divider} attribute, because the framework reads that back as the node's
     * divider.
     */
    @Test
    public void aHandTunedRestoredLayoutIsNotFlattenedWhenTheViewsArrive() throws Exception {
        startFromAnEmptyStation();
        showAppViews();
        final Map<String, String> programmed = DockingTestMeasurements.sizesOf(view("chart"), view("orderDetails"),
                view("positionManager"));

        final File layoutFile = File.createTempFile("client-swing-handtuned", ".xml");
        Assertions.assertThat(Boolean.valueOf(layoutFile.delete())).isTrue();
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
            Assertions.assertThat(Boolean.valueOf(Files.writeStringToFileIfDifferent(layoutFile, edited.toString())))
                    .as("the hand edit reaches the file").isTrue();

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(layoutFile));
            for (final String id : List.of("chart", "orderDetails", "positionManager")) {
                assertSlotOpen(id);
            }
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
            Files.deleteQuietly(layoutFile);
        }
    }

    /**
     * The placeholder's hover text is the channel for the whole phrase: the visible label is deliberately short, so the
     * tab tooltip and the hover text of the space itself carry the full reservation - what it is held for and the
     * internal id a support question needs. Asserted on both surfaces, because the tab tooltip goes through the
     * framework ({@code ContentPaneView} feeds {@code setTitleToolTip}) and the panel tooltip is set directly.
     */
    @Test
    public void thePlaceholderSaysWhatItReservesOnHover() throws Exception {
        startFromAnEmptyStation();
        final String compositeId = "PointsOfInterestView - OrderDetailsPointsOfInterest - main - INV_PeakSearch - IB";
        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.showView(new PlaceholderView(compositeId),
                WorkingAreaLocation.East, false));
        final PlaceholderView placeholder = (PlaceholderView) view(compositeId);
        Assertions.assertThat(placeholder).as("the placeholder is open").isNotNull();

        final String description = placeholder.getDescription();
        Assertions.assertThat(description).as("the reservation sentence names the humanised label and the id a"
                + " support question needs").contains("Order Details").contains(compositeId);
        Assertions.assertThat(description).as("and it does not fall back to the dead resource-bundle key")
                .doesNotContain("View.description");

        final String panelToolTip = placeholder.getComponent().getToolTipText();
        Assertions.assertThat(panelToolTip).as("the reserved space itself answers the same question").isNotNull();
        Assertions.assertThat(panelToolTip).as("house tooltip markup wraps the same sentence")
                .contains("Order Details");

        Assertions.assertThat(placeholder.getDockable()).as("the placeholder has a dockable to hang the tooltip on")
                .isNotNull();
        Assertions.assertThat(((ContentPaneDockable) placeholder.getDockable()).getTitleToolTip())
                .as("setTitleToolTip really was fed - the value the framework hands to the tab").isEqualTo(description);
        Assertions.assertThat(Integer.valueOf(description.split("\\n").length))
                .as("one line: the framework path calls setToolTipText verbatim, and Swing ignores newlines there")
                .isEqualTo(Integer.valueOf(1));
    }

    /**
     * The reserved space is marked, not just labelled: a quiet outline glyph above the words, so the frame reads as
     * "kept for something" at a glance. Asserted as a census of the label chain - one glyph label carrying an icon and
     * no text, ahead of the two labels that carry text.
     */
    @Test
    public void theReservedSpaceIsMarkedWithAGlyphAboveItsWords() throws Exception {
        startFromAnEmptyStation();
        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.showView(new PlaceholderView("chart"),
                WorkingAreaLocation.Center, false));
        final PlaceholderView placeholder = (PlaceholderView) view("chart");
        Assertions.assertThat(placeholder).as("the placeholder is open").isNotNull();

        final List<String> shapes = new ArrayList<>();
        collectLabels(placeholder.getComponent(), shapes);
        Assertions.assertThat(shapes).as("glyph, then the two words - in that order")
                .containsExactly("[icon]", "Chart", "waiting for this view");

        Assertions.assertThat(placeholder.getIcon()).as("the tab carries the same mark").isNotNull();
        Assertions.assertThat(Integer.valueOf(placeholder.getIcon().getIconWidth()))
                .as("and it is scaled, not the raw 256 px export").isBetween(Integer.valueOf(16), Integer.valueOf(64));
    }

    private void collectLabels(final java.awt.Container container, final List<String> into) {
        for (final java.awt.Component c : container.getComponents()) {
            if (c instanceof JLabel) {
                final JLabel label = (JLabel) c;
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

    /**
     * The lookup a registration site uses when it wants to know whether its space is already standing as a restored
     * slot. Three rules: the planned id itself (the identity {@code showView} adopts on), the region as a fallback (a
     * slot restored from a file can carry an id this session has not planned yet), and the negative case once a real
     * view fills that region.
     */
    @Test
    public void aRegistrationCanAskWhetherItsSpaceIsAlreadyStandingIn() throws Exception {
        startFromAnEmptyStation();
        final String planned = "PointsOfInterestView - OrderDetailsPointsOfInterest - main - INV_X - IB";
        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.showView(new PlaceholderView(planned),
                WorkingAreaLocation.East, false));

        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(planned, WorkingAreaLocation.East)))
                .as("the planned id answers the question directly").isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(planned, WorkingAreaLocation.South)))
                .as("the planned id answers directly even when asked for another region - only the region fallback"
                        + " would miss this slot").isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor("somethingElse", WorkingAreaLocation.East)))
                .as("and the region answers it even when the id does not match, which is the case for a slot the file"
                        + " recorded under another session's id").isTrue();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor("somethingElse", WorkingAreaLocation.South)))
                .as("but never for a region nothing is standing in for").isFalse();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(null, WorkingAreaLocation.East)))
                .as("a null id asks by region only").isTrue();

        //once the region holds the real view that owns this slot, the question must answer no: a second registration has
        //no restored slot to fill, and opening on this rule must not turn into opening on every registration forever
        contentPane.showView(new IdKeepingTestModelView(planned), WorkingAreaLocation.East, false);
        Assertions.assertThat(Boolean.valueOf(view(planned) instanceof PlaceholderView))
                .as("the real view adopted the slot").isFalse();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor("somethingElse", WorkingAreaLocation.East)))
                .as("no placeholder left in that region").isFalse();
        Assertions.assertThat(Boolean.valueOf(contentPane.hasPlaceholderFor(planned, WorkingAreaLocation.East)))
                .as("not even for the filled id").isFalse();
    }

    /**
     * The retired-spelling migration, end to end. {@code pending:…} ids were written by this library's old placeholder
     * naming; no build since can produce one, so a slot in that spelling can never be claimed. {@code restoreLayout}
     * forgets those records before the framework reads them: the next ordinary save drops them, and the store file
     * itself is never rewritten off the save path. The seed is injected into a framework-written file (production shape:
     * the current session never saw the ghost). The keeper id pins the scoping: a real composite whose colon sits
     * mid-id keeps everything untouched.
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
                    "\n\t\t\t\t\t\t<child key=\"single pending:ghost\" location=\"true\" root=\"ContentPaneView\">"
                            + "\n\t\t\t\t\t\t\t<location>\n\t\t\t\t\t\t\t\t<property factory=\"SplitDockPlaceholderProperty\">"
                            + "\n\t\t\t\t\t\t\t\t\t<placeholder>dock.single.pending\\:ghost</placeholder>\n\t\t\t\t\t\t\t\t\t<backup-path>"
                            + "\n\t\t\t\t\t\t\t\t\t\t<node id=\"90001\" location=\"TOP\" size=\"0.7\"/>"
                            + "\n\t\t\t\t\t\t\t\t\t\t<node id=\"90002\" location=\"LEFT\" size=\"0.7\"/>"
                            + "\n\t\t\t\t\t\t\t\t\t\t<leaf id=\"90003\"/>\n\t\t\t\t\t\t\t\t\t</backup-path>"
                            + "\n\t\t\t\t\t\t\t\t</property>\n\t\t\t\t\t\t\t</location>\n\t\t\t\t\t\t</child>");
            Assertions.assertThat(Boolean.valueOf(Files.writeStringToFileIfDifferent(seeded, edited.toString())))
                    .as("the ghost generation is injected into the framework's own file").isTrue();
            Assertions.assertThat(Files.readFileToString(seeded))
                    .contains("single pending:ghost", "dock.single.pending\\:ghost");

            startFromAnEmptyStation();
            EventDispatchThreadUtil.invokeAndWait(() -> layoutManager().restoreLayout(seeded));
            Assertions.assertThat(Boolean.valueOf(view("pending:ghost") instanceof PlaceholderView))
                    .as("the ghost is never pre-created as a slot for this session").isFalse();
            assertSlotOpen("chart");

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
        //collapsed the stacked leaf to an ~18 px sliver although the file recorded a 0.30 split - a tab is sized by its
        //title, so the tab caps and the body wraps instead of clipping.
        final String composite = "TradingChartView - ChartViewImpl - Support Reverse ( FIVE MINS) - INV_PerformanceTraderInnerStrategy"
                + " - AVirtualDelegateBroker[AVirtualDelegateBroker[IBTRADES_HistoricalVirtualRun_PT:TESIBIQ_1:DEFAULT]]";
        final String humanised = PlaceholderView.displayName(composite);
        Assertions.assertThat(humanised.length()).as("the probe string really is tab-collapsing").isGreaterThan(120);
        Assertions.assertThat(PlaceholderView.capForTab(humanised))
                .as("tab title bounded, with the ellipsis saying the rest exists")
                .hasSize(PlaceholderView.TAB_TITLE_MAX_CHARS)
                .endsWith("…");
        Assertions.assertThat(PlaceholderView.capForTab("Trade Alerts")).isEqualTo("Trade Alerts");
        Assertions.assertThat(PlaceholderView.bodyText("Trade Alerts")).as("short names stay plain text")
                .isEqualTo("Trade Alerts");
        final String body = PlaceholderView.bodyText(humanised);
        Assertions.assertThat(body).as("the full name stays readable in the body, not clipped at the panel edge")
                .startsWith("<html").contains(humanised);
        final PlaceholderView space = new PlaceholderView(composite);
        Assertions.assertThat(space.getDockableUniqueId()).as("the binding key stays the raw composite id")
                .isEqualTo(composite);
        Assertions.assertThat(space.getTitle()).isEqualTo(PlaceholderView.capForTab(humanised));
        Assertions.assertThat(space.getDescription()).as("hover text keeps the whole id on purpose")
                .contains(composite);

        //the call site, not just the helper: the frame the placeholder builds must carry the wrapped label. AView's
        //component is built on the EDT through initComponent; the label walk happens after.
        final java.awt.Container panel = space.getComponent();
        final List<JLabel> labels = new ArrayList<>();
        final java.util.Deque<java.awt.Container> stack = new java.util.ArrayDeque<>();
        stack.push(panel);
        while (!stack.isEmpty()) {
            final java.awt.Container cur = stack.pop();
            for (final java.awt.Component child : cur.getComponents()) {
                if (child instanceof java.awt.Container) {
                    stack.push((java.awt.Container) child);
                }
                if (child instanceof JLabel) {
                    labels.add((JLabel) child);
                }
            }
        }
        boolean wrappedBodyFound = false;
        for (final JLabel label : labels) {
            final String text = String.valueOf(label.getText());
            if (text.startsWith("<html") && text.contains(humanised)) {
                wrappedBodyFound = true;
            }
        }
        Assertions.assertThat(Boolean.valueOf(wrappedBodyFound)).as("the body label goes through bodyText, not the raw name")
                .isTrue();

        //the rendered bound: the html width attribute gives exactly 320 px (the CSS style form rendered 416 px)
        int renderedWidth = -1;
        for (final JLabel label : labels) {
            final String text = String.valueOf(label.getText());
            if (text.startsWith("<html") && text.contains(humanised)) {
                renderedWidth = label.getPreferredSize().width;
            }
        }
        Assertions.assertThat(Integer.valueOf(renderedWidth)).as("the wrapped body is bounded to its 320 px column")
                .isGreaterThan(Integer.valueOf(0)).isLessThanOrEqualTo(Integer.valueOf(340));
        //html entities: tag-like < and & in a label/id are escaped before the markup wraps them
        final String taggy = PlaceholderView.bodyText("x<y&zabcdefghijklmnopqrstuvwxyz0123456789");
        Assertions.assertThat(taggy).as("escaped before wrapping").startsWith("<html")
                .doesNotContain("<y").contains("x&lt;y&amp;z");
        final PlaceholderView tags = new PlaceholderView("id<x>&tag");
        Assertions.assertThat(tags.getId()).as("the binding key is the raw id with angle brackets and ampersand")
                .isEqualTo("id<x>&tag");
        Assertions.assertThat(tags.getDescription()).as("the tooltip is html-ified downstream - escape at the source")
                .doesNotContain("<x>").doesNotContain("&tag").contains("&lt;x&gt;").contains("&amp;tag");
    }

}
