package de.invesdwin.context.client.swing;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JTextField;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.log.Log;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.swing.EventDispatchThreadUtil;

/**
 * Which thread a binding's model read runs on: the read is the slow half (through the bean path it can reach the
 * live store, and while it runs on the event thread the whole UI is parked there), the component mutation is the
 * cheap half, and only the cheap half belongs on the event thread.
 */
@NotThreadSafe
public class BindingThreadAffinityTest extends ATest {

    private static final Log LOG = new Log(BindingThreadAffinityTest.class);

    @NotThreadSafe
    private static final class RecordingModel extends TestModel {

        private final List<String> getterThreadNames = new ArrayList<>();
        private volatile String value = "initial";
        private volatile CountDownLatch enteredLatch;
        private volatile CountDownLatch releaseLatch;

        RecordingModel() {
            super("witness");
        }

        @Override
        public String getName() {
            getterThreadNames.add(Thread.currentThread().getName());
            final CountDownLatch entered = enteredLatch;
            if (entered != null) {
                entered.countDown();
            }
            //the value is captured BEFORE the block: a read that is superseded while it waits must still hand back
            //the older value, otherwise the cell says nothing about ordering
            final String captured = value;
            final CountDownLatch release = releaseLatch;
            if (release != null) {
                try {
                    release.await();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return captured;
        }
    }

    @Override
    public void setUpContext(final ITestContextSetup ctx) throws Exception {
        super.setUpContext(ctx);
        ctx.activateBean(TestRichApplication.class);
    }

    private static TestModelView newViewOnEventThread(final RecordingModel model,
            final List<JTextField> fieldOut) throws Exception {
        //the view and its binding group are built on the event thread: assertj-swing's EDT guard refuses otherwise
        final TestModelView[] holder = new TestModelView[1];
        EventDispatchThreadUtil.invokeAndWait(() -> {
            final TestModelView view = new TestModelView(model);
            fieldOut.addAll(collectFields(view.getComponent()));
            holder[0] = view;
        });
        Assertions.assertThat(fieldOut).isNotEmpty();
        return holder[0];
    }

    private static List<JTextField> collectFields(final Component component) {
        final List<JTextField> found = new ArrayList<>();
        collect(component, found);
        return found;
    }

    private static void collect(final Component component, final List<JTextField> found) {
        if (component instanceof JTextField) {
            found.add((JTextField) component);
        }
        if (component instanceof Container) {
            for (final Component child : ((Container) component).getComponents()) {
                collect(child, found);
            }
        }
    }

    /**
     * The control that names the cost: an update() driven from the event thread reads the model there too.
     */
    @Test
    public void aPlainUpdateReadsTheModelOnTheThreadThatCallsIt() throws Exception {
        final RecordingModel model = new RecordingModel();
        final List<JTextField> fields = new ArrayList<>();
        final TestModelView view = newViewOnEventThread(model, fields);
        model.getterThreadNames.clear();

        EventDispatchThreadUtil.invokeAndWait(() -> {
            final String edtName = Thread.currentThread().getName();
            view.getBindingGroup().update();
            Assertions.assertThat(model.getterThreadNames).contains(edtName);
        });
    }

    @Test
    public void theOffThreadUpdateReadsTheModelOffTheEventThreadAndStillAppliesToTheComponent() throws Exception {
        final RecordingModel model = new RecordingModel();
        final List<JTextField> fields = new ArrayList<>();
        final TestModelView view = newViewOnEventThread(model, fields);
        final JTextField nameField = fields.get(0);
        model.value = "fromWorker";
        model.getterThreadNames.clear();

        final Thread worker = new Thread(() -> view.getBindingGroup().updateFetchingOffEventThread(),
                "witness-worker");
        worker.start();
        worker.join(10000);
        //drain the event thread so the posted mutations have run
        EventDispatchThreadUtil.invokeAndWait(() -> {
            //nothing to do but flush the queue
        });

        Assertions.assertThat(model.getterThreadNames).contains("witness-worker");
        Assertions.assertThat(nameField.getText()).isEqualTo("fromWorker");
    }

    @Test
    public void aSupersededReadNeverMovesTheComponentBackToAStaleValue() throws Exception {
        final RecordingModel model = new RecordingModel();
        final List<JTextField> fields = new ArrayList<>();
        final TestModelView view = newViewOnEventThread(model, fields);
        final JTextField nameField = fields.get(0);

        //the ordering is observed, not slept for: the slow read announces that it has entered the getter, and only
        //then is the newer read started (a fixed sleep once let the "stale" read become the newer one, which made
        //this cell pass for the wrong reason)
        model.value = "stale";
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        model.enteredLatch = entered;
        model.releaseLatch = release;
        final Thread slow = new Thread(() -> view.getBindingGroup().updateFetchingOffEventThread(), "witness-slow");
        slow.start();
        Assertions.assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

        model.value = "fresh";
        model.enteredLatch = null;
        model.releaseLatch = null;
        final Thread fast = new Thread(() -> view.getBindingGroup().updateFetchingOffEventThread(), "witness-fast");
        fast.start();
        fast.join(10000);
        EventDispatchThreadUtil.invokeAndWait(() -> {
            //flush the event thread: the fresh apply must land before the stale one is even posted
        });
        LOG.info("DIAG afterFast fields=%s getterThreads=%s", describe(fields), model.getterThreadNames);
        Assertions.assertThat(nameField.getText()).isEqualTo("fresh");

        release.countDown();
        slow.join(10000);
        EventDispatchThreadUtil.invokeAndWait(() -> {
            //flush again: the superseded apply must not move the component back
        });
        LOG.info("DIAG afterSlow fields=%s getterThreads=%s", describe(fields), model.getterThreadNames);
        Assertions.assertThat(nameField.getText()).isEqualTo("fresh");
    }

    private static String describe(final List<JTextField> fields) {
        final StringBuilder sb = new StringBuilder();
        for (final JTextField f : fields) {
            sb.append('[').append(f.getName()).append('=').append(f.getText()).append(']');
        }
        return sb.toString();
    }

}
