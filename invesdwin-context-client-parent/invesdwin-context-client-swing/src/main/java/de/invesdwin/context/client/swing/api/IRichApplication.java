package de.invesdwin.context.client.swing.api;

import java.awt.Dimension;
import java.util.List;
import java.util.Locale;

import de.invesdwin.context.client.swing.api.exit.AMainFrameCloseOperation;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.PendingRegion;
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

    /**
     * The spaces this application expects to fill later. Each one names a placeholder by the name its arriving view
     * announces through {@code AView.getPlaceholderKey()} (NOT a dockable id: a real view's id is often derived from its
     * model and cannot be computed before the view exists), says which region it previews in, and carries the priority
     * that decides its slot there.
     * <p>
     * The platform does the rest - the ordering, the de-duplication, the placeholder itself, keeping the slots alive
     * against a layout save, and the adoption when the view arrives - which is why an application declares regions
     * rather than building placeholder views of its own. Used only when the content area is otherwise free: a saved
     * layout already names its own dockables, and views that have arrived are better than placeholders. It is what lets
     * a first start preview the arrangement instead of an empty frame.
     */
    default List<PendingRegion> getPendingRegions() {
        return List.of();
    }

    void initializeDone();

    void startupDone();

    void showMainFrameDone();

    void hideMainFrameDone();

    void shutdownDone();

}
