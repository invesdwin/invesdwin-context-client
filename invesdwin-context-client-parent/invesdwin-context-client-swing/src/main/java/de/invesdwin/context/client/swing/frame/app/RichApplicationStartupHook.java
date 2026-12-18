package de.invesdwin.context.client.swing.frame.app;

import java.io.File;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JMenuBar;
import javax.swing.JPanel;

import org.jdesktop.application.Application.ExitListener;
import org.jdesktop.application.FrameView;
import org.jdesktop.swingx.JXStatusBar;

import de.invesdwin.context.beans.hook.IStartupHook;
import de.invesdwin.context.beans.init.MergedContext;
import de.invesdwin.context.client.swing.api.IRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookManager;
import de.invesdwin.context.client.swing.frame.content.ContentPaneView;
import de.invesdwin.context.client.swing.frame.content.StandaloneDockable;
import de.invesdwin.context.client.swing.frame.menu.MenuBarView;
import de.invesdwin.context.client.swing.frame.splash.ConfiguredSplashScreen;
import de.invesdwin.context.client.swing.frame.status.StatusBarView;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.swing.Dialogs;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import de.invesdwin.util.swing.Frames;
import jakarta.inject.Inject;

/**
 * This class handles the initilization and displaying of the MainFrame.
 * 
 * @author subes
 * 
 */
@NotThreadSafe
public class RichApplicationStartupHook implements IStartupHook {

    @Inject
    private IRichApplication delegate;
    @Inject
    private ExitListener[] exitListeners;
    @Inject
    private MenuBarView menuBarView;
    @Inject
    private ContentPaneView contentPaneView;
    @Inject
    private ContentPane contentPane;
    @Inject
    private PersistentLayoutManager persistentLayoutManager;
    @Inject
    private StatusBarView statusBarView;

    @Override
    public void startup() throws Exception {
        //Dependency Injection must be invoked manually here
        MergedContext.autowire(this);

        final DelegateRichApplication application = DelegateRichApplication.getInstance();
        //Set exit listener
        for (final ExitListener exitListener : exitListeners) {
            application.addExitListener(exitListener);
        }

        EventDispatchThreadUtil.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                Assertions.checkNotNull(application.getMainFrame());
            }
        });
        Assertions.checkNotNull(contentPaneView.getComponent()); // eager init
        EventDispatchThreadUtil.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                if (delegate.isSaveRestorePersistentLayout()) {
                    configurePersistentLayout(application);
                }
                //a first start has no saved file to name the regions, so the application declares them instead - this
                //is the difference between an early frame with a preview and an early frame that is just empty
                persistentLayoutManager.prepareSkeletonIfAreaIsFree(delegate.getPendingRegions());

                setupFrame(application);

                if (frameVisibilityFor(delegate.isShowMainFrameDuringStartup(),
                        delegate.isHideMainFrameOnStartup()) == FrameVisibility.DURING_STARTUP) {
                    //the skeleton (placeholders plus the status bar) is on the frame at this point, so the user sees
                    //what is being waited for instead of a splash that disappears into nothing
                    application.showMainFrame();
                }
            }
        });

        EventDispatchThreadUtil.invokeLater(new Runnable() {
            @Override
            public void run() {
                //JForex for instance calls an invokeLater on its own, this causes an Exception if it is not invoked out of the EDT
                new Thread() {
                    @Override
                    public void run() {
                        try {
                            delegate.startupDone();
                            RichApplicationHookManager.INSTANCE.triggerStartupDone();
                        } finally {
                            if (!delegate.isKeepSplashVisible()) {
                                ConfiguredSplashScreen.INSTANCE.dispose();
                            }
                            if (frameVisibilityFor(delegate.isShowMainFrameDuringStartup(),
                                    delegate.isHideMainFrameOnStartup()) == FrameVisibility.AFTER_STARTUP) {
                                application.showMainFrame();
                            }
                        }
                    }
                }.start();
            }
        });
    }

    /**
     * When the main frame is shown. A decision over the two delegate flags rather than two independent ifs, because the
     * interaction between them IS the behaviour: an application may want the frame hidden until a view opens (the old
     * blocking design), shown once startup hooks are done, or shown immediately with a placeholder skeleton. The early
     * flag wins: {@code showMainFrame()} returns when the frame is already visible, so the late path has nothing to
     * undo.
     */
    enum FrameVisibility {
        DURING_STARTUP, AFTER_STARTUP, UNTIL_A_VIEW_OPENS
    }

    static FrameVisibility frameVisibilityFor(final boolean showMainFrameDuringStartup,
            final boolean hideMainFrameOnStartup) {
        if (showMainFrameDuringStartup) {
            return FrameVisibility.DURING_STARTUP;
        }
        if (hideMainFrameOnStartup) {
            return FrameVisibility.UNTIL_A_VIEW_OPENS;
        }
        return FrameVisibility.AFTER_STARTUP;
    }

    private void configurePersistentLayout(final DelegateRichApplication application) {
        final File layoutFile = PersistentLayoutManager.getLayoutFile();
        if (layoutFile == null) {
            //installAutoSave logs its own refusal; nothing here may dereference a null file
            return;
        }
        //the hook first and unconditionally: a first session has no file to restore, and returning early there used to
        //skip the hook too, so that session never saved the arrangement its user had just built
        persistentLayoutManager.installAutoSave(layoutFile);
        if (layoutFile.exists()) {
            //the application's own placeholder ids travel with the file: a saved layout keeps the records of
            //placeholders the real views displaced, and those ids can never be answered by a real view
            persistentLayoutManager.restoreLayout(layoutFile,
                    PersistentLayoutManager.placeholderIdsOf(delegate.getPendingRegions()));
        }
    }

    private void setupFrame(final DelegateRichApplication application) {
        final FrameView frameView = application.getMainView();
        Dialogs.setRootFrame(frameView.getFrame());

        final JPanel contentPaneComponent = contentPaneView.getComponent();
        frameView.setComponent(contentPaneComponent);
        if (contentPaneView.getDockable() == null) {
            final StandaloneDockable contentPaneDockable = new StandaloneDockable("contentPaneDockable");
            contentPaneDockable.setComponent(contentPaneComponent);
            contentPaneView.setDockable(contentPaneDockable);
        }
        delegate.showInitialViews(contentPane);

        final JMenuBar menuBarComponent = menuBarView.getComponent();
        frameView.setMenuBar(menuBarComponent);
        if (menuBarView.getDockable() == null) {
            final StandaloneDockable menuBarDockable = new StandaloneDockable("menuBarDockable");
            menuBarDockable.setComponent(menuBarComponent);
            menuBarView.setDockable(menuBarDockable);
        }

        final JXStatusBar statusBarComponent = statusBarView.getComponent();
        frameView.setStatusBar(statusBarComponent);
        if (statusBarView.getDockable() == null) {
            final StandaloneDockable statusBarDockable = new StandaloneDockable("statusBarDockable");
            statusBarDockable.setComponent(statusBarComponent);
            statusBarView.setDockable(statusBarDockable);
        }

        frameView.getFrame().pack();
        Frames.setInitialFrameSize(frameView.getFrame(), delegate.getInitialFrameSize());
    }

}
