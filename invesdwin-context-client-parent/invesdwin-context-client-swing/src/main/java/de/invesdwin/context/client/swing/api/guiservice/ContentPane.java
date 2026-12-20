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
     * Whether this session declared its own first-start placeholders (see {@link #enterSkeletonMode()}).
     */
    @GuardedBy("@EventDispatchThread")
    private boolean skeletonMode;
    @GuardedBy("@EventDispatchThread")
    private boolean regionsReapplyQueued;
    /**
     * Whether any arrival displaced a placeholder while this skeleton batch was armed. The displacement arm
     * returns from {@link #reapplyRegionsIfSkeletonMode()} while placeholders still stand; the batch can then
     * drain by ADOPTION instead, and the drain has to route into the repair when a displacement was seen -
     * measured live 2026-12-20 09:05: the centre's chart placeholders were displaced by a real chart, the
     * east/south ones adopted, the licence withdrew as "nothing displaced" and the frame stayed squished.
     */
    private boolean skeletonBatchDisplaced;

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
        //the repair licence is tied to placeholders that no longer exist once the content area is torn down: leaving it
        //set would let a later displacement flatten an arrangement that has nothing to do with the skeleton
        skeletonMode = false;
        regionsReapplyQueued = false;
        skeletonBatchDisplaced = false;
        final List<AView<?, ?>> viewsCopy = new ArrayList<>(id_visibleView.values());
        for (final AView<?, ?> view : viewsCopy) {
            removeView(view);
        }
    }

    /**
     * A placeholder stands in for whatever opens in its region. A view that binds to one - which is every declared
     * placeholder, since a declaration now names the dockable id the arriving view itself carries - is ADOPTED by
     * {@code AView.replaceView} further up and never reaches here, keeping the placeholder's split node, leaf and tab
     * position. This path is the fallback for a view that arrives in a region someone else reserved and matches nothing
     * by id: there the leftovers have to go, or they sit next to the real panel for the rest of the session, and a frame
     * with a placeholder still open is one whose layout is never saved (see
     * {@code PersistentLayoutManager.saveLayout}).
     */
    private int removeRegionPlaceholders(final IWorkingAreaLocation location, final AView<?, ?> view) {
        if (view instanceof PlaceholderView) {
            return 0;
        }
        int displaced = 0;
        for (final AView<?, ?> candidate : new ArrayList<>(id_visibleView.values())) {
            if (!(candidate instanceof PlaceholderView)) {
                continue;
            }
            final IDockable candidateDockable = candidate.getDockable();
            if (candidateDockable instanceof ContentPaneDockable
                    && ((ContentPaneDockable) candidateDockable).getLocation() == location) {
                removeView(candidate);
                displaced++;
            }
        }
        return displaced;
    }

    /**
     * Closes the placeholders THIS route declared and no longer plans, and answers how many went. The application's
     * registration pass calls it on every pass with both sets: {@code plannedIds} are the dockable ids it intends to
     * open now, {@code ownedIds} every space the session may reclaim - the previews it declared itself, plus the slots
     * the last restore pre-created (the library hands that set out because a walk is the only pass that runs after the
     * registrations are known). A configuration change (a strategy stopped, a chart hidden, a different connection set)
     * leaves its preview standing in the frame, and one open placeholder this session declared makes every later save
     * refuse ({@code PersistentLayoutManager.saveLayout}).
     * <p>
     * The provenance filter is not a nicety. A placeholder the walk declared is its own leftover and can be closed at
     * any pass; a slot from the file may still be waiting for a view that has not registered, and at declaration time
     * the pass cannot tell "not yet" from "never" - so closing everything unclaimed would throw away the arrangement
     * the file recorded. That is why the caller adds the restore's slots only from a pass that has a plan, and why a
     * space nobody owns stays until a real view fills it.
     * <p>
     * Either set missing refuses the whole call rather than purging: "I do not know my plan" and "I plan nothing" must
     * not have the same effect on somebody's frame. {@link #removeOpenPlaceholders()} stays the explicit verb for
     * closing every preview.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public int pruneUnclaimedPlaceholders(final Set<String> plannedIds, final Set<String> ownedIds) {
        if (plannedIds == null || ownedIds == null) {
            LOG.warn("Not pruning placeholders: planned ids [%s], owned ids [%s] - a caller that cannot name both"
                    + " must not clear the frame.", plannedIds != null ? "given" : "null",
                    ownedIds != null ? "given" : "null");
            return 0;
        }
        int dropped = 0;
        for (final AView<?, ?> view : new ArrayList<>(id_visibleView.values())) {
            if (!(view instanceof PlaceholderView)) {
                continue;
            }
            if (!ownedIds.contains(view.getId())) {
                //not this route's preview: it came from the file, or from another declaration route
                continue;
            }
            if (plannedIds.contains(view.getId())) {
                continue;
            }
            removeView(view);
            dropped++;
        }
        return dropped;
    }

    /**
     * Drops every placeholder still open in the content area and answers how many went. Called by the restore path when a
     * running session applies a layout: the file names slots for views that session may never open, and a placeholder
     * that stays open blocks the pending-placeholder guard, so the arrangement the user just applied would never reach
     * disk again. A start that has not seen its views yet keeps them - that is what the placeholder pass is for.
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
     * slots were put in calls this with the ids that failed file named: only those leave, never placeholders the
     * session itself had standing for other ids.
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
     * Whether anything is open in the content area - the condition a preliminary skeleton must not compete with.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public boolean hasOpenViews() {
        return !id_visibleView.isEmpty();
    }

    /**
     * The ids of the open views that are only standing in for a view that has not arrived yet; A layout written while
     * these are open would record the skeleton instead of the arrangement the user has once everything loaded.
     */
    //the map it reads is not thread-safe, and two writers now ask from their own threads (the periodic pass, the
    //teardown hook), so the hop is the point - on the EDT this is a direct call
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public Set<String> getOpenPlaceholderIds() {
        final Set<String> ids = ILockCollectionFactory.getInstance(false).newLinkedSet();
        for (final AView<?, ?> view : id_visibleView.values()) {
            if (view instanceof PlaceholderView) {
                ids.add(view.getId());
            }
        }
        return ids;
    }

    /**
     * Hand a space that already stands in the label the session now knows, and re-stamp its tab with it. A layout file
     * records ids and no friendly word, so every restored placeholder starts out reading as its own composite key; the
     * declaration that does know the word must not have to choose between skipping the space (it is already open) and
     * leaving that key on screen.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void restatePlaceholderLabel(final String placeholderId, final String label) {
        if (placeholderId == null || label == null) {
            return;
        }
        final AView<?, ?> view = findView(placeholderId);
        if (!(view instanceof PlaceholderView)) {
            return;
        }
        final PlaceholderView placeholder = (PlaceholderView) view;
        if (!placeholder.restateLabel(label)) {
            return;
        }
        final IDockable dockable = placeholder.getDockable();
        if (dockable instanceof ContentPaneDockable) {
            ((ContentPaneDockable) dockable).restampChromeFrom(placeholder);
        }
    }

    /**
     * Called by {@code PersistentLayoutManager.preparePlaceholders} when an application declares placeholders of its own.
     * It is what licenses {@link #reapplyRegionsIfSkeletonMode()}, and the condition is the whole safety of that
     * repair: a session that restored a saved arrangement, or that is asked to declare placeholders once its views are
     * already on screen, has real geometry that the repair would flatten back to the enum's programmed ratios
     * ({@code WorkingAreaLocation} RATIO_EAST 0.3 / RATIO_SOUTH 0.3). So the licence is granted only while the content
     * area is genuinely free, and it is withdrawn the moment the placeholders it was armed for are gone.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void enterSkeletonMode() {
        if (hasOpenViews()) {
            LOG.info("Not licensing the region repair: the content area already has [%s] views open - re-applying the"
                    + " programmed regions would discard the arrangement on screen.",
                    Integer.valueOf(id_visibleView.size()));
            return;
        }
        skeletonMode = true;
        skeletonBatchDisplaced = false;
    }

    /**
     * Whether this session currently holds the repair licence. Public for the cells: the two bounds of that licence
     * (never on a restored session, never after its placeholders are gone) have no geometric signature in the fixture -
     * the same regions come out either way - so this is what can honestly be asserted.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public boolean isSkeletonMode() {
        return skeletonMode;
    }

    /**
     * The region-repair licence exists so that a batch of previews can give way to the real arrangement when the last
     * of them drains. Its only withdrawal site was the displacement arm - the route this design now routes arrivals
     * away from, because an arrival that matches its own id never displaces anything. Without a withdrawal on the
     * adoption path the licence stays armed for the rest of the session, and the first later fallback arrival drains
     * the batch and re-deploys the whole station: dividers the user moved, gone. Measured as reachable by the review
     * panel's lock-order lens; pinned by the cell that opens a previewed space and then a non-previewed one.
     */
    private void withdrawSkeletonLicenceIfBatchDrained() {
        if (!skeletonMode) {
            return;
        }
        if (!getOpenPlaceholderIds().isEmpty()) {
            return;
        }
        if (skeletonBatchDisplaced) {
            //a displacement was seen in this batch while placeholders still stood (the displacement arm returned
            //then), and the batch drained through ADOPTION instead - the repair is still owed, exactly as the
            //displacement arm would have taken it. reapplyRegionsIfSkeletonMode() clears the licence and flags.
            reapplyRegionsIfSkeletonMode();
            return;
        }
        skeletonMode = false;
        LOG.info("Withdrawing the region-repair licence: the placeholder batch drained by adoption with nothing"
                + " displaced, so no re-apply is owed.");
    }

    /**
     * A placeholder a real view displaces leaves the region structure broken: the centre leaf takes the full width and the
     * other regions fall to a tab-height strip. Measured, not inferred - after one displacement per region, centre
     * 1006x232 and the other two 1006x180, where the same three views placed without placeholders measure 700x445,
     * 296x445 and 1006x180; the same sequence with one re-apply at the end measures exactly the no-placeholder numbers.
     * Ordering the calls the other way round (place first, then remove) changes nothing.
     * <p>
     * It fires once per declaration batch - when the last placeholder of that batch is displaced - and then withdraws the
     * licence, so a live start pays one station re-deploy rather than one per arriving view, and nothing the user did
     * after the preview completed can be reset by it.
     */
    private void reapplyRegionsIfSkeletonMode() {
        if (!skeletonMode) {
            return;
        }
        if (!getOpenPlaceholderIds().isEmpty()) {
            //wait for the last placeholder of the batch: the arrangement is not complete mid-start anyway, and repairing
            //per arrival would re-deploy the station once per view
            return;
        }
        //the licence lives exactly as long as the placeholders it was armed for. A view the user opens minutes into a
        //session must not reset the dividers they have moved in the meantime.
        skeletonMode = false;
        skeletonBatchDisplaced = false;
        if (regionsReapplyQueued) {
            return;
        }
        regionsReapplyQueued = true;
        EventDispatchThreadUtil.invokeLater(() -> {
            regionsReapplyQueued = false;
            //the marker a live run reads to tell a previewed session from a restored one: a restored session never
            //arms the licence, so this line is absent there. Without it the distinction is only visible geometrically.
            LOG.info("Re-applying the programmed regions: the placeholder batch has drained and [%s] views are now in"
                    + " place.", Integer.valueOf(id_visibleView.size()));
            reapplyRegions();
        });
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
        //the skeleton first: the framework composes each new ask against the split nodes a previous arrangement left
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
        for (final AView<?, ?> view : views) {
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
     * placeholder's id - a declaration names the dockable id the arriving view will itself carry, so this is the same
     * identity {@code showView} adopts on - then by any placeholder standing in the region it would take. The region
     * fallback is what keeps the answer true for a slot restored from a layout file under an id this session has not
     * planned yet, and it is also why a null {@code placeholderId} is allowed: it asks by region only.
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
                        withdrawSkeletonLicenceIfBatchDrained();
                    }
                    dockable.requestFocus();
                    returnView = view;
                } else {
                    final int displaced = removeRegionPlaceholders(location, view);
                    addView(view, location);
                    if (displaced > 0) {
                        skeletonBatchDisplaced |= skeletonMode;
                        reapplyRegionsIfSkeletonMode();
                    }
                    returnView = view;
                }
            } else {
                final int displaced = removeRegionPlaceholders(location, view);
                addView(view, location);
                if (displaced > 0) {
                    skeletonBatchDisplaced |= skeletonMode;
                    reapplyRegionsIfSkeletonMode();
                }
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
