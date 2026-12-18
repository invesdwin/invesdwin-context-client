package de.invesdwin.context.client.swing.api;

import java.awt.Dimension;
import java.util.Locale;

import de.invesdwin.context.client.swing.api.exit.AMainFrameCloseOperation;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.menu.IMenuBarConfig;

public interface IRichApplication {

    Locale getLocaleOverride();

    String getLookAndFeelOverride();

    boolean isHideMainFrameOnStartup();

    /**
     * Whether the main frame becomes visible as soon as it is built - with a placeholder in every region whose view has
     * not arrived yet - or only once a view actually opens. An early frame is what lets the bottom status panel report
     * progress while initialisation runs; it does not change when a view's CONTENT opens, which the strategy still
     * decides on supply.
     */
    boolean isShowMainFrameDuringStartup();

    AMainFrameCloseOperation getMainFrameCloseOperation();

    boolean isKeepSplashVisible();

    void showInitialViews(ContentPane contentPane);

    boolean isSaveRestorePersistentLayout();

    Dimension getInitialFrameSize();

    IMenuBarConfig newMenuBarConfig();

    void initializeDone();

    void startupDone();

    void showMainFrameDone();

    void hideMainFrameDone();

    void shutdownDone();

}
