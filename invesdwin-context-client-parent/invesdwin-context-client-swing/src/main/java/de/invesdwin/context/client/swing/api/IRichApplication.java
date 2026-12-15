package de.invesdwin.context.client.swing.api;

import java.awt.Dimension;
import java.util.Locale;
import java.util.Map;

import de.invesdwin.context.client.swing.api.exit.AMainFrameCloseOperation;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.menu.IMenuBarConfig;
import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;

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

    /**
     * The regions this application is expected to fill, keyed by a stand-in name (the key is NOT a dockable id: a
     * real view's id is often derived from its model and cannot be computed before the view exists). Used only when
     * the content area is otherwise free - a saved layout already names its own dockables, and views that have
     * arrived are better than placeholders. It is what lets a first start preview the arrangement instead of an
     * empty frame.
     */
    default Map<String, IWorkingAreaLocation> getPreliminaryRegions() {
        return Map.of();
    }

    void initializeDone();

    void startupDone();

    void showMainFrameDone();

    void hideMainFrameDone();

    void shutdownDone();

}
