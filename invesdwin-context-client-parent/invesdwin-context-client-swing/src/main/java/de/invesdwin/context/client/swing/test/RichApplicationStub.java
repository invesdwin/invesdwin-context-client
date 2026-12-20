package de.invesdwin.context.client.swing.test;

import javax.annotation.concurrent.ThreadSafe;

import org.jdesktop.application.Application;
import org.jdesktop.application.SingleFrameApplication;
import org.jdesktop.application.Task;

import de.invesdwin.context.beans.init.MergedContext;
import de.invesdwin.context.client.swing.api.IRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.guiservice.StatusBar;
import de.invesdwin.context.client.swing.frame.RichApplicationProperties;
import de.invesdwin.context.client.swing.frame.app.DelegateRichApplication;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContext;
import de.invesdwin.context.test.stub.StubSupport;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import jakarta.inject.Named;

@ThreadSafe
@Named
public class RichApplicationStub extends StubSupport {

    private static Application lastApplication = null;
    private static boolean launched;
    private static StatusBar statusBar;
    private static ContentPane contentPane;

    @Override
    public void setUpOnce(final ATest test, final ITestContext ctx) throws Exception {
        maybeLaunch();
    }

    @Override
    public void tearDown(final ATest test, final ITestContext ctx) {
        if (!ctx.isFinishedGlobal()) {
            return;
        }
        maybeReset();
    }

    public static synchronized void maybeReset() {
        final Application existingApplication = Application.getInstance();
        if (!launched && lastApplication == existingApplication
                && !RichApplicationProperties.isMainFrameVisible(existingApplication)) {
            return;
        }
        lastApplication = existingApplication;
        launched = false;
        reset(existingApplication);
    }

    public static synchronized void reset(final Application existingApplication) {
        if (existingApplication instanceof SingleFrameApplication) {
            final SingleFrameApplication application = (SingleFrameApplication) existingApplication;
            if (application.getMainFrame().isVisible()) {
                application.getMainFrame().setVisible(false);
                final IRichApplication delegate = RichApplicationProperties.getDelegate();
                if (delegate != null) {
                    delegate.hideMainFrameDone();
                }
            }
        }
        final MergedContext mergedContext = MergedContext.getInstance();
        if (statusBar == null && mergedContext.isActive()) {
            statusBar = mergedContext.getBean(StatusBar.class);
        }
        if (contentPane == null && mergedContext.isActive()) {
            contentPane = mergedContext.getBean(ContentPane.class);
        }
        final StatusBar statusBarToReset = statusBar;
        final ContentPane contentPaneToReset = contentPane;
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> {
                statusBarToReset.reset();
                contentPaneToReset.reset();
            });
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        statusBar = null;
        contentPane = null;
        if (mergedContext.isActive()) {
            for (final Task<?, ?> task : GuiService.get().getTaskService().getTasks()) {
                task.cancel(true);
            }
        }
        RichApplicationProperties.reset();
    }

    public static synchronized void maybeLaunch() {
        if (!launched) {
            statusBar = MergedContext.getInstance().getBean(StatusBar.class);
            contentPane = MergedContext.getInstance().getBean(ContentPane.class);
            lastApplication = DelegateRichApplication.launch();
            launched = true;
        }
    }

}
