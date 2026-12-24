package de.invesdwin.context.client.swing.api.guiservice;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;

import org.jdesktop.application.Application;

import bibliothek.gui.dock.common.SingleCDockable;
import bibliothek.gui.dock.common.intern.CDockable;
import de.invesdwin.aspects.annotation.EventDispatchThread;
import de.invesdwin.aspects.annotation.EventDispatchThread.InvocationType;
import de.invesdwin.context.client.swing.frame.content.ContentPaneDockable;
import de.invesdwin.context.client.swing.frame.content.IReusingWorkingAreaLocation;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaRegionLayout;
import de.invesdwin.context.client.swing.api.view.AModel;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.context.client.swing.api.view.IDockable;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;
import de.invesdwin.context.log.Log;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.collections.loadingcache.ALoadingCache;
import de.invesdwin.util.lang.Objects;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import de.invesdwin.util.time.Instant;
import de.invesdwin.util.time.date.FDate;
import jakarta.inject.Inject;

@ThreadSafe
public class ContentPane {

    private static final Log LOG = new Log(ContentPane.class);

    @GuardedBy("@EventDispatchThread")
    private final Map<String, AView<?, ?>> id_visibleView = ILockCollectionFactory.getInstance(false).newMap();
    @GuardedBy("@EventDispatchThread")
    private final ALoadingCache<Class<?>, Map<String, AView<?, ?>>> class_id_visibleView = new ALoadingCache<Class<?>, Map<String, AView<?, ?>>>() {

        @Override
        protected Map<String, AView<?, ?>> loadValue(final Class<?> key) {
            return ILockCollectionFactory.getInstance(false).newMap();
        }
    };

    @Inject
    private de.invesdwin.context.client.swing.frame.content.ContentPaneView contentPaneView;

    /**
     * Whether {@link #resetForLayoutReload()} is closing the content pane so a saved layout can load its own slots.
     * Close listeners use this to distinguish a view replaced by a layout load from one the user closed deliberately.
     */
    private volatile boolean reloadingLayout;

    /**
     * Throws an exception if the View has not been added yet.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void removeView(final AView<?, ?> view) {
        //May also be called by contentRemoved, in that case we should not trigger that again.
        if (containsView(view)) {
            final String dockableUniqueId = view.getDockableUniqueId();
            view.getDockable().setView(null);
            Assertions.assertThat(contentPaneView.removeView(view)).isTrue();
            Assertions.assertThat(id_visibleView.remove(dockableUniqueId)).isNotNull();
            Assertions.assertThat(class_id_visibleView.get(view.getClass()).remove(view.getDockableUniqueId()))
                    .isNotNull();
            view.setDockable(null);
        }
    }

    public void removeDockable(final CDockable dockable) {
        removeDockable((SingleCDockable) dockable);
    }

    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void removeDockable(final SingleCDockable dockable) {
        final AView<?, ?> view = id_visibleView.get(dockable.getUniqueId());
        Assertions.assertThat(view).as("No View for Content [%s] found.", dockable.getUniqueId()).isNotNull();
        removeView(view);
    }

    public boolean containsDockable(final CDockable dockable) {
        return containsDockable((SingleCDockable) dockable);
    }

    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public boolean containsDockable(final SingleCDockable dockable) {
        return id_visibleView.containsKey(dockable.getUniqueId());
    }

    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public boolean containsDockable(final IDockable dockable) {
        return id_visibleView.containsKey(dockable.getUniqueId());
    }

    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public boolean containsView(final AView<?, ?> view) {
        return id_visibleView.containsKey(view.getDockableUniqueId());
    }

    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void reset() {
        final List<AView<?, ?>> viewsCopy = new ArrayList<>(id_visibleView.values());
        for (int elementIndex = 0; elementIndex < viewsCopy.size(); elementIndex++) {
            final AView<?, ?> view = viewsCopy.get(elementIndex);
            removeView(view);
        }
    }

    /**
     * Whether the current content pane reset is part of loading a saved layout. A close callback observed during this
     * window must not record the close as a user decision: the layout replaces the view with its own slot and the
     * fill pass may reopen the registered view.
     */
    public boolean isReloadingLayout() {
        return reloadingLayout;
    }

    /**
     * Clears every pre-existing view and placeholder before a saved layout is loaded: a layout brings its own slots and
     * must not inherit the arrangement it replaces. The {@link #isReloadingLayout()} flag stays set while the close
     * callbacks run so they can tell this replacement from a user close.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void resetForLayoutReload() {
        reloadingLayout = true;
        try {
            reset();
        } finally {
            reloadingLayout = false;
        }
    }

    /**
     * Drops every placeholder still open in the content area and answers how many went. Called by the restore path when a
     * running session applies a layout: the file names slots for views that session may never open, so the fill pass
     * runs first and the slots it leaves unclaimed do not stay on screen. A start that has not seen its views yet keeps
     * them - that is what the placeholder pass is for.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public int removeOpenPlaceholders() {
        int dropped = 0;
        for (final AView<?, ?> view : new ArrayList<>(id_visibleView.values())) {
            if (view instanceof PlaceholderView) {
                removeView(view);
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * Drops the placeholders among {@code ids} still open, and answers how many went. A restore that fails after its
     * slots were put in calls this with the ids the failed file named: only those leave, never placeholders standing
     * for other ids.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public int removePlaceholders(final Set<String> ids) {
        int dropped = 0;
        for (final AView<?, ?> view : new ArrayList<>(id_visibleView.values())) {
            if (view instanceof PlaceholderView && ids.contains(view.getId())) {
                removeView(view);
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * The short human titles of the views currently open, keyed by dockable id. A layout save stores them beside the
     * layout tree so a restored placeholder shows the same name the real view's tab will carry once it arrives; a
     * {@link PlaceholderView} that already carries a saved title keeps it (an autosave during startup must not downgrade
     * it to the fallback), while a placeholder with only the deterministic fallback is skipped.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public Map<String, String> visibleViewTitles() {
        final Map<String, String> titles = ILockCollectionFactory.getInstance(true).newLinkedMap();
        for (final Map.Entry<String, AView<?, ?>> entry : id_visibleView.entrySet()) {
            final AView<?, ?> view = entry.getValue();
            if (view instanceof PlaceholderView) {
                final String savedTitle = ((PlaceholderView) view).getSavedDisplayName();
                if (savedTitle != null) {
                    titles.put(entry.getKey(), savedTitle);
                }
                continue;
            }
            final String title = view.getTitle();
            if (title != null && !title.isEmpty()) {
                titles.put(entry.getKey(), title);
            }
        }
        return titles;
    }

    /**
     * The order in which region asks must be issued for the working area to compose the intended layout: the centre
     * first, then the side columns, then the full-width strips.
     */
    private static int regionRank(final AView<?, ?> view) {
        final IDockable dockable = view.getDockable();
        if (!(dockable instanceof ContentPaneDockable)) {
            return Integer.MAX_VALUE;
        }
        final IWorkingAreaLocation location = ((ContentPaneDockable) dockable).getLocation();
        if (location == null) {
            return Integer.MAX_VALUE;
        }
        //the enum prints as "Center"/"East"/…, so the comparison is case-insensitive; a location from another
        //implementation still ranks by the same words rather than silently all landing in one bucket
        final String name = String.valueOf(location).toUpperCase(java.util.Locale.ROOT);
        if (name.contains("CENT")) {
            return 0;
        }
        if (name.contains("WEST")) {
            return 1;
        }
        if (name.contains("EAST")) {
            return 2;
        }
        if (name.contains("NORTH")) {
            return 3;
        }
        if (name.contains("SOUTH")) {
            return 4;
        }
        return 5;
    }

    /**
     * Puts every visible view back into the region it was asked for, without closing anything. The programmed regions
     * compose the whole working area into one canonical BorderLayout tree ({@link WorkingAreaRegionLayout#compose}); a
     * working area holding a view outside the region contract falls back to the deterministic single-ask order below.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void reapplyRegions() {
        if (WorkingAreaRegionLayout.compose(contentPaneView.getWorkingArea())) {
            return;
        }
        reapplyRegionsIncrementally();
    }

    /**
     * The fallback for a working area that holds views outside the region contract: deterministic ask order, centre
     * first then the sides. The split tree the framework builds depends on ask order, so the order here is explicit.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    private void reapplyRegionsIncrementally() {
        //clear the old tree first: the framework composes each new ask against the split nodes a previous arrangement left
        //behind, and those leftovers are what turn a region ask into a full-width row (see ContentPaneView.clearRegions)
        contentPaneView.clearRegions();
        final List<AView<?, ?>> views = new ArrayList<>(id_visibleView.values());
        //region order first, id only as the tie-break: the split tree the framework builds depends on the order the
        //asks arrive in, and sorting purely by dockable id made the repaired geometry depend on the names the views
        //happen to have (measured: with ids that put South and East ahead of Centre alphabetically, an id-sorted
        //re-apply leaves the layout collapsed at 1006x232 / 1006x180 / 1006x180 instead of 700x445 / 296x445 /
        //1006x180 - the baseline it is supposed to restore)
        views.sort((a, b) -> {
            final int rankA = regionRank(a);
            final int rankB = regionRank(b);
            if (rankA != rankB) {
                return Integer.compare(rankA, rankB);
            }
            return a.getDockableUniqueId().compareTo(b.getDockableUniqueId());
        });
        for (int elementIndex = 0; elementIndex < views.size(); elementIndex++) {
            final AView<?, ?> view = views.get(elementIndex);
            final IDockable dockable = view.getDockable();
            if (!(dockable instanceof ContentPaneDockable)) {
                continue;
            }
            final ContentPaneDockable contentDockable = (ContentPaneDockable) dockable;
            final IWorkingAreaLocation location = contentDockable.getLocation();
            if (location instanceof IReusingWorkingAreaLocation) {
                ((IReusingWorkingAreaLocation) location).setLocation(contentDockable,
                        contentPaneView.getWorkingArea());
            }
            //clearRegions dropped the dockable from the station's tree, so showing it again is part of re-applying
            contentDockable.setVisible(true);
        }
    }

    public void showMainFrame() {
        final de.invesdwin.context.client.swing.frame.app.DelegateRichApplication application = (de.invesdwin.context.client.swing.frame.app.DelegateRichApplication) Application
                .getInstance();
        application.showMainFrame();
    }

    public void hideMainFrame() {
        final de.invesdwin.context.client.swing.frame.app.DelegateRichApplication application = (de.invesdwin.context.client.swing.frame.app.DelegateRichApplication) Application
                .getInstance();
        application.hideMainFrame();
    }

    @SuppressWarnings("unchecked")
    public <V extends AView<?, ?>> V findView(final V view) {
        if (containsView(view)) {
            return view;
        } else {
            AView<?, ?> existingView = findViewWithEqualModel(view);
            if (existingView == null) {
                //Find Placeholder-View
                final String id = view.getId();
                existingView = findView(id);
            }

            if (existingView != null) {
                if (!view.getClass().isAssignableFrom(existingView.getClass())) {
                    //placeholder view always needs to be replaced
                    return null;
                }
                return (V) existingView;
            } else {
                return null;
            }
        }
    }

    /**
     * Whether a space is already on screen for a view that is only now becoming available. Matched first by the
     * placeholder's id - the dockable id the arriving view will itself carry, so this is the same identity
     * {@code showView} adopts on - then by any placeholder standing in the region it would take. The region fallback is
     * what keeps the answer true for a slot restored from a layout file under an id this session has not planned yet,
     * and it is also why a null {@code placeholderId} is allowed: it asks by region only.
     * <p>
     * Annotated on purpose: the map it reads is explicitly not thread-safe and the plain {@code findView} answers on
     * the caller's thread. A registration site is rarely the EDT, so the hop is the point.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public boolean hasPlaceholderFor(final String placeholderId, final IWorkingAreaLocation location) {
        if (placeholderId != null && id_visibleView.get(placeholderId) instanceof PlaceholderView) {
            return true;
        }
        for (final AView<?, ?> candidate : id_visibleView.values()) {
            if (!(candidate instanceof PlaceholderView)) {
                continue;
            }
            final IDockable dockable = candidate.getDockable();
            if (dockable instanceof ContentPaneDockable
                    && ((ContentPaneDockable) dockable).getLocation() == location) {
                return true;
            }
        }
        return false;
    }

    /**
     * ID can either be a dockableUniqueId or a viewId (since dockableUniqueId will inherit viewId if that is
     * specified).
     */

    public AView<?, ?> findView(final String id) {
        if (id == null) {
            return null;
        }
        return id_visibleView.get(id);
    }

    public <M extends AModel> AView<M, ?> findView(final M model) {
        for (final AView<?, ?> visibleView : id_visibleView.values()) {
            if (!model.getClass().isAssignableFrom(visibleView.getModel().getClass())) {
                continue;
            }
            if (!visibleView.isFindViewWithEqualModel()) {
                continue;
            }
            if (!Objects.equals(visibleView.getModel(), model)) {
                continue;
            }
            return null;
        }
        return null;
    }

    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public <V extends AView<?, ?>> V showView(final V view, final IWorkingAreaLocation location) {
        return showView(view, location, true);
    }

    @SuppressWarnings("unchecked")
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public <V extends AView<?, ?>> V showView(final V view, final IWorkingAreaLocation location,
            final boolean requestFocus) {
        final AView<?, ?> restoreFocusedView;
        if (!requestFocus) {
            restoreFocusedView = getFocusedView();
        } else {
            restoreFocusedView = null;
        }
        final V returnView;
        if (containsView(view)) {
            final IDockable dockable = view.getDockable();
            if (dockable != null) {
                dockable.requestFocus();
            }
            returnView = view;
        } else {
            AView<?, ?> existingView = findViewWithEqualModel(view);
            if (existingView == null) {
                //Find Placeholder-View
                final String id = view.getId();
                existingView = findView(id);
            }

            if (existingView != null) {
                if (isPreserveExistingView(existingView, view)) {
                    final AView<AModel, ?> cExistingView = (AView<AModel, ?>) existingView;
                    if (!isPreserveExistingModel(existingView, view, true)) {
                        cExistingView.replaceModel(view.getModel());
                    }
                    final IDockable dockable = cExistingView.getDockable();
                    dockable.requestFocus();
                    returnView = (V) existingView;
                } else if (view.replaceView(existingView)) {
                    if (isPreserveExistingModel(existingView, view, false)) {
                        final AView<AModel, ?> cView = (AView<AModel, ?>) view;
                        cView.replaceModel(existingView.getModel());
                    }
                    /*
                     * Classes will differ when we for example replace a PlaceholderView with the 'real' one. Though we
                     * always have to replace the cached view instance with the new one.
                     */
                    class_id_visibleView.get(existingView.getClass()).remove(existingView.getDockableUniqueId());
                    class_id_visibleView.get(view.getClass()).put(view.getDockableUniqueId(), view);
                    id_visibleView.put(view.getDockableUniqueId(), view);
                    final IDockable dockable = view.getDockable();
                    if (dockable instanceof ContentPaneDockable) {
                        //The tab's text, glyph and hover text were stamped when the dockable was built - for the
                        //placeholder that stood here. Adoption hands that SAME dockable to the arriving view, so the
                        //stamp has to move with it: a filled space that still reads "Reserved for ..." advertises a
                        //reservation the frame has already honoured, and nothing else in the session takes it back.
                        ((ContentPaneDockable) dockable).restampChromeFrom(view);
                    }
                    if (existingView instanceof PlaceholderView) {
                        //scoped to a real reservation, so this line is an adoption census for a live run - the arm can
                        //also be taken by a replacement between two live views, which says nothing about reserved
                        //spaces and must not read as one.
                        LOG.info("Adopting the space reserved for [%s]: the arriving view keeps its split node, leaf"
                                + " and tab position.", view.getId());
                    }
                    dockable.requestFocus();
                    returnView = view;
                } else {
                    addView(view, location);
                    returnView = view;
                }
            } else {
                addView(view, location);
                returnView = view;
            }
        }
        if (restoreFocusedView != null && restoreFocusedView.getDockable() != null) {
            EventDispatchThreadUtil.invokeLater(new Runnable() {
                @Override
                public void run() {
                    requestFocusIfPresent(restoreFocusedView);
                }
            });
        }
        return returnView;
    }

    /**
     * The deferred focus restore of {@code showView}: the view's dockable may have been removed between the EDT hop
     * being queued and running (a placeholder dropped again by a failed restore is how this was met), so the dockable
     * is asked for again rather than dereferenced from the queued call site.
     */
    private static void requestFocusIfPresent(final AView<?, ?> view) {
        final IDockable dockable = view.getDockable();
        if (dockable != null) {
            dockable.requestFocus();
        }
    }

    public boolean isPreserveExistingView(final AView<?, ?> existingView, final AView<?, ?> view) {
        if (existingView == null) {
            return false;
        }
        if (view == null) {
            return true;
        }
        if (!view.getClass().isAssignableFrom(existingView.getClass())) {
            //placeholder view always needs to be replaced
            return false;
        }
        if (!view.isPreserveExistingView(existingView)) {
            return false;
        }
        if (view.isFindViewWithEqualModel()) {
            final AModel existingModel = existingView.getModel();
            final AModel model = view.getModel();
            if (Objects.equals(existingModel, model)) {
                return true;
            }
        }
        if (Objects.equals(existingView.getId(), view.getId())) {
            return true;
        }
        return false;
    }

    public boolean isPreserveExistingModel(final AView<?, ?> existingView, final AView<?, ?> view,
            final boolean existingViewPreserved) {
        if (existingView == null) {
            return false;
        }
        if (view == null) {
            return true;
        }
        if (existingView.getModel() == null) {
            //placeholder view model always needs to be replaced
            return false;
        }
        if (view.getModel() == null) {
            return true;
        }
        if (!view.getClass().isAssignableFrom(existingView.getClass())) {
            //placeholder view model always needs to be replaced
            return false;
        }
        final AModel existingModel = existingView.getModel();
        final AModel model = view.getModel();
        if (!model.getClass().isAssignableFrom(existingModel.getClass())) {
            //placeholder view model always needs to be replaced
            return false;
        }
        if (!view.isPreserveExistingModel(existingView, existingViewPreserved)) {
            return false;
        }
        if (existingModel == existingView) {
            //views that have themselves as the model can not get the model replaced
            return false;
        }
        if (view.isFindViewWithEqualModel()) {
            if (Objects.equals(existingModel, model)) {
                return true;
            }
        }
        if (Objects.equals(existingView.getId(), view.getId())) {
            return true;
        }
        return false;
    }

    public AView<?, ?> getFocusedView() {
        final SingleCDockable focusedDockable = (SingleCDockable) contentPaneView.getFocusedDockable();
        if (focusedDockable == null) {
            //Can be null on startup when we initialize PlaceholderView's
            return null;
        }

        final AView<?, ?> focusedView = id_visibleView.get(focusedDockable.getUniqueId());
        return focusedView;
    }

    /**
     * The secondary index of open views by class. Package-visible for the cells: whether an adopted placeholder leaves
     * it is an invariant nothing else here exposes, and the probe that settled it is recorded in the lane's note.
     */
    Map<String, AView<?, ?>> openViewsByClass(final Class<?> viewClass) {
        return class_id_visibleView.get(viewClass);
    }

    private AView<?, ?> findViewWithEqualModel(final AView<?, ?> view) {
        if (!view.isFindViewWithEqualModel()) {
            return null;
        }
        for (final AView<?, ?> visibleView : class_id_visibleView.get(view.getClass()).values()) {
            if (Objects.equals(visibleView.getModel(), view.getModel())) {
                return visibleView;
            }
        }
        return null;
    }

    /**
     * Throws an exception if the View has already been added.
     */
    private void addView(final AView<?, ?> view, final IWorkingAreaLocation location) {
        Assertions.checkFalse(containsView(view), "View [%s] is already being displayed.", view.getDockableUniqueId());
        final IDockable content = contentPaneView.addView(view, location);
        Assertions.checkNull(id_visibleView.put(content.getUniqueId(), view));
        Assertions.checkNull(class_id_visibleView.get(view.getClass()).put(content.getUniqueId(), view));
        view.setDockable(content);
        content.requestFocus();
    }

    public boolean isControlDown() {
        return contentPaneView.isControlDown();
    }

    public boolean isShiftDown() {
        return contentPaneView.isShiftDown();
    }

    public boolean isAltDown() {
        return contentPaneView.isAltDown();
    }

    public boolean isAltGraphDown() {
        return contentPaneView.isAltGraphDown();
    }

    public boolean isMetaDown() {
        return contentPaneView.isMetaDown();
    }

    public boolean isModifierDown() {
        return contentPaneView.isModifierDown();
    }

    public FDate getLastMouseClickTime() {
        return contentPaneView.getLastMouseClickTimeMillis();
    }

    public Instant getLastMouseClickInstant() {
        return contentPaneView.getLastMouseClickInstant();
    }

}
