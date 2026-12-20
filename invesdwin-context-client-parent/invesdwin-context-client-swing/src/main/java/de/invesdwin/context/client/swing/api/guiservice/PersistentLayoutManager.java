package de.invesdwin.context.client.swing.api.guiservice;

import java.awt.Component;
import java.awt.Frame;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.google.common.util.concurrent.ListenableScheduledFuture;

import bibliothek.gui.dock.common.MissingCDockableStrategy;
import bibliothek.util.Path;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookManager;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookSupport;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.content.ContentPaneView;
import de.invesdwin.context.client.swing.frame.RichApplicationProperties;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaRegionLayout;
import de.invesdwin.context.log.Log;
import de.invesdwin.context.log.error.Err;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.concurrent.Executors;
import de.invesdwin.util.concurrent.WrappedScheduledExecutorService;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.shutdown.IShutdownHook;
import de.invesdwin.util.shutdown.ShutdownHookManager;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import de.invesdwin.util.time.date.FTimeUnit;
import de.invesdwin.util.time.duration.Duration;
import de.invesdwin.util.time.date.millis.FDateMillis;
import de.invesdwin.util.swing.Dialogs;
import de.invesdwin.util.lang.string.Strings;
import jakarta.inject.Inject;

/**
 * Saving and restoring the docking arrangement. The framework writes the whole station tree - split nodes with their
 * ids and dividers, which leaf belongs to which node, the tab order and selection inside a leaf, and the maximized flag
 * - plus one {@code <placeholder>} element per dockable naming it by its dockable id. Restoring reads that tree back.
 * <p>
 * The placeholder pass exists because of when a layout is restored: at startup the real views are not registered yet
 * (strategy initialisation is non-blocking, so views arrive over the following minutes), and a written layout that
 * names an unknown dockable would otherwise be dropped. {@link MissingCDockableStrategy#STORE} keeps the slot open and
 * the {@link PlaceholderView} gives the id something to bind to; when the real view arrives,
 * {@code ContentPane.showView} finds it by id and {@code AView.replaceView} adopts the placeholder's dockable, so the
 * view lands in the region the file recorded rather than where it was asked.
 * <p>
 * A layout file belongs to the region model that wrote it: {@link #LAYOUT_VERSION} says which, and a file stamped with
 * another version is not applied - the framework tears the live layout down BEFORE applying a restored one
 * ({@code DefaultLayoutChangeStrategy.updateLayout} calls {@code frontend.clean()} first), so a half-applied
 * incompatible tree would leave the user with no layout at all instead of the working one.
 */
@ThreadSafe
public class PersistentLayoutManager {

    public static final String LAYOUT_FILE_NAME = "layout.xml";

    /**
     * Bump whenever the region model changes (ids, ratios, which regions exist): it is what makes an old file refuse to
     * apply to a new tree.
     */
    public static final int LAYOUT_VERSION = 2;

    /** The name any atomic publish stages under: the target file plus this, moved into place once complete. */
    public static final String STAGING_SUFFIX = ".staging";

    /**
     * How often the arrangement is written without anyone asking. Measured 2026-12-16 with a two-arm child-JVM probe
     * against the house ShutdownHookManager: every hook does start at SIGTERM, and a daemon writer one spawns does
     * finish - but a hook that ENDS the process about a second into the teardown (which is what the live demo's
     * teardown does) kills that writer mid-write, and the file never lands. A save bound to teardown is therefore not
     * a guarantee, so the guarantee is this pass and the teardown hook stays an extra on top of it. The cost is one
     * small write per interval; the gain is that a killed session is at most this old.
     */
    public static final Duration AUTOSAVE_INTERVAL = new Duration(2, FTimeUnit.MINUTES);

    /**
     * How long a JVM teardown may wait for the layout write before it gives up. Bounded because the alternative is a
     * shutdown that never finishes; measured 2026-12-16 on this box with a standalone probe (a SIGTERM'd Swing JVM):
     * inside a shutdown hook the EDT is still alive and pumping - invokeAndWait returned in 0 ms and its task ran,
     * and an invokeLater was executed too - so the bound is insurance for the wedged case, not the normal one.
     */
    private static final Duration SHUTDOWN_SAVE_TIMEOUT = new Duration(3, FTimeUnit.SECONDS);

    private static final AtomicInteger STAGING_SEQUENCE = new AtomicInteger();

    /** Younger than this, a staged file may belong to another instance that is still writing it. */
    private static final Duration STALE_STAGING_GRACE = new Duration(90, FTimeUnit.SECONDS);

    private static final WrappedScheduledExecutorService AUTOSAVE_EXECUTOR = Executors.newScheduledThreadPool(
            "LayoutAutosave", 1);

    private static final String VERSION_ELEMENT_NAME = "invesdwinLayoutVersion";
    private static final String VERSION_ATTRIBUTE_NAME = "version";
    /**
     * The retired spelling this library's own placeholder naming used before the id re-cut: {@code pending:<name>}
     * ids written by the old declared-key design. No build since can PRODUCE such an id - a dockable id begins with a
     * Java simple name (no colon) or the composite built from one, so a colon can only appear after a " - " segment -
     * and therefore no slot named in this spelling can ever be claimed. Their records are forgotten at read time
     * (a one-time migration of our own retired naming), instead of being kept for a claimant that cannot exist: the
     * live witness measured them cycling through every save (5 names survived all 10 saves of a session).
     * Everything NOT in this spelling is kept untouched: an id no current plan names is indistinguishable from a view
     * that is merely late, and its retention is exactly what gives the late view its place back.
     */
    private static final String RETIRED_PLACEHOLDER_PREFIX = "pending:";

    /**
     * The framework path a single dockable's placeholder element carries (CPlaceholderStrategy writes
     * dock.single.&lt;encoded id&gt;).
     */
    private static final String SINGLE_PLACEHOLDER_PREFIX = "dock.single.";
    private static final String PLACEHOLDER_ELEMENT_NAME = "placeholder";

    private static final Log LOG = new Log(PersistentLayoutManager.class);

    /**
     * The placeholder ids the last {@code restoreLayout} pre-created, so the application's declaration walk can close
     * the ones this session will not fill. A walk owns its own previews and would otherwise leave a stale file's
     * records on screen forever; and the save guard treats these as the arrangement rather than as a half-built frame,
     * until a declaration takes the id over ({@code preparePlaceholders}).
     * <p>
     * Closing a restored slot costs no geometry, and the cause is THIS class rather than the framework's strategy:
     * the save writes a {@code <placeholder>} record for the id, and {@code restoreLayout} puts every name the file
     * carries back in as a slot before reading the file over it, so a dockable arriving later takes the recorded place
     * (the cell {@code aPrunedRestoredSlotGivesItsRecordedPlaceBackWhenTheViewArrives} compares it against the
     * programmed placement, not against itself). Attribution matters and was corrected the hard way: an earlier version
     * of this comment credited {@code MissingCDockableStrategy.STORE}, and the mutation arm that flips BOTH of this
     * class's {@code setMissingStrategy(STORE)} sites reddens no cell at all (measured 15:39 today) - the strategy is
     * not what carries the slot back, the file's placeholder records plus the restore loop are. The arm now targets that
     * loop ({@code no-slot-recreate}), which reddens eight cells at the 84-cell head (three at the 78-cell head the
     * comment was written against - the arm's kill-set grew with the cells).
     */
    private volatile Set<String> restoredPlaceholderIds = ILockCollectionFactory.getInstance(true).newLinkedSet();

    /**
     * Every id any DECLARATION route placed in this session ({@code preparePlaceholders} is the single placer), so an
     * application that re-plans can name what it owns without keeping a second book of its own. The two provenances
     * answer different questions: a declared id may be closed when the plan no longer names it, a restored id may only
     * be closed by a pass that has a plan, and a restored id stops being "the file's" the moment a declaration takes it
     * over.
     */
    private volatile Set<String> declaredPlaceholderIds = ILockCollectionFactory.getInstance(true).newLinkedSet();
    @Inject
    private ContentPane contentPane;
    @Inject
    private ContentPaneView contentPaneView;

    private boolean autoSaveInstalled;

    @GuardedBy("this")
    private ListenableScheduledFuture<?> autosaveFuture;

    /** Whether an autosave pass is already on its way to the EDT. */
    private final AtomicBoolean autosavePassQueued = new AtomicBoolean();

    /** The thread of the most recent publish attempt - the fact the cells read to pin the one-writer rule. */
    private volatile String lastWriteThreadName;

    /**
     * Notified after a layout has been applied to the running session - at startup or from a named apply alike. The
     * library cannot know which views an application is able to open, and an application whose view listeners have
     * already registered gets no second ask from anywhere else: their open is parked behind the first bar or tick, and
     * a restore produces neither. So the pass that fills previewed spaces is invited here.
     */
    private final List<Runnable> layoutAppliedListeners = new ArrayList<>();

    /** The layout this session last saved or applied under a name; the submenu marks it. */
    private volatile String currentNamedLayout;

    public String getLastWriteThreadName() {
        return lastWriteThreadName;
    }

    /**
     * A dialog with no parent is centred on the SCREEN, which on a trading desktop means wherever the vendor's own
     * window happens to be: measured live 2026-12-16, the refusal of a named save was not visible at all because the
     * broker's window covered the centre. Parent to the window the user is looking at, fall back to a visible frame,
     * and only then to no parent - dropping the message is worse than placing it badly.
     * <p>
     * Shared by every layout dialog: a parent-less one is centred on the screen, not on the application.
     */
    public static Component dialogParent() {
        final Window focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
        if (focused != null && focused.isShowing()) {
            return focused;
        }
        for (final Frame frame : Frame.getFrames()) {
            if (frame.isShowing()) {
                return frame;
            }
        }
        return null;
    }



    /**
     * The platform half of the pending-region feature. One placeholder per space the application expects to fill later,
     * ordered by priority (the sort is stable, so an equal priority keeps the sequence the application wrote - a leaf's
     * tabs can be ordered without inventing a number per view), de-duplicated by placeholder id, and never stacked on a
     * placeholder that is already open.
     * <p>
     * No-stacking is what lets a declaration route be re-asked. Models appear lazily (a strategy registers, a chart
     * model is created), so the walk runs more than once per session, and a second placeholder in a region whose first
     * one is still waiting would reserve the same space twice.
     * <p>
     * A region with no id or no location is skipped rather than guessed: an unplaced space has no slot to reserve,
     * and defaulting it to the centre would fight the application's own layout. The arrival side is the other half of
     * this contract - the placeholder's id IS the arriving view's dockable id, so {@code ContentPane.showView} matches
     * and adopts it, and nothing else has to know the declaration exists.
     *
     * @return the placeholder ids placed by this pass, in the order they were placed - which is the order their tabs
     * appear in. A caller that re-asks can log what a re-ask added without the platform printing a line per
     * registration.
     */
    public List<String> declarePendingRegions(final Iterable<PendingRegion> pendingRegions) {
        final List<PendingRegion> ordered = new ArrayList<>();
        for (final PendingRegion pendingRegion : pendingRegions) {
            if (pendingRegion == null || pendingRegion.getPlaceholderId() == null
                    || pendingRegion.getLocation() == null) {
                continue;
            }
            ordered.add(pendingRegion);
        }
        //null comparator = natural order (PendingRegion.compareTo), and the list sort is stable: two regions of
        //equal priority keep the sequence the application declared them in.
        ordered.sort(null);
        //A declaration claims the space it names, whoever put it there. Both books move here, because this is the one
        //route every production declaration goes through - the walk's registration pass and a listener reserving its
        //own space at the moment it opens. Here rather than in preparePlaceholders: that placer is reached only for ids
        //NOT already open (the loop below filters those), so a transfer written there can never fire for a slot the
        //restore pre-created, and the guard's exemption for it stays permanent (the provenance lens measured exactly
        //that: a preview the session planned and never filled still saved, and re-emitted its ghost every time).
        for (final PendingRegion pendingRegion : ordered) {
            restoredPlaceholderIds.remove(pendingRegion.getPlaceholderId());
            declaredPlaceholderIds.add(pendingRegion.getPlaceholderId());
        }
        final Set<String> openPlaceholders = contentPane.getOpenPlaceholderIds();
        final Map<String, PendingRegion> placeholders = ILockCollectionFactory.getInstance(true).newLinkedMap();
        for (final PendingRegion pendingRegion : ordered) {
            final String placeholderId = pendingRegion.getPlaceholderId();
            if (openPlaceholders.contains(placeholderId)) {
                //The file records ids, never friendly words, so a restored slot arrives labelled with its own composite
                //key. A declaration that knows the word the arriving tab will carry hands it to the space now, instead
                //of leaving an internal id in front of the user until the view shows up.
                contentPane.restatePlaceholderLabel(placeholderId, pendingRegion.getLabel());
                continue;
            }
            placeholders.put(placeholderId, pendingRegion);
        }
        if (placeholders.isEmpty()) {
            //silent by design: the declaration routes are re-asked on every registration, and a line per re-ask is
            //how a working feature turns into run-log noise. The caller logs the ids it got back.
            return List.of();
        }
        preparePlaceholders(placeholders.values());
        //The programmed regions compose by ask order in the framework: a side asked before the centre leaves
        //the centre taking the full width and the sides a tab-height strip (measured offline 2026-12-20: chart
        //1582x825, the sides 468/1104 x0, where the chart-first baseline measures 1582x401 / 468x400 / 1104x400).
        //A first start calls this declaration route in SEVERAL passes - the views of the first strategy models
        //(east, south) before any chart listener exists, then the charts - so after each pass while the preview
        //batch still shadows the frame re-apply the regions in ContentPane's canonical order (centre first, then
        //the sides): the same repair the displacement route owns, reached by the id-adoption route too. Gated on
        //the skeleton licence: a restored session or one with real views open must never be flattened here.
        if (contentPane.isSkeletonMode()) {
            LOG.info("Re-composing the skeleton's programmed regions: [%s] placeholder(s) declared by this pass, [%s] stand in total.",
                    Integer.valueOf(placeholders.size()), Integer.valueOf(contentPane.getOpenPlaceholderIds().size()));
            contentPane.reapplyRegions();
        }
        return new ArrayList<>(placeholders.keySet());
    }

    /**
     * The low-level placer for a DECLARATION: one placeholder per region, in the given sequence, plus the two licences
     * that make a placeholder survive until its view arrives. It is the single place the skeleton-mode licence is granted
     * and the {@code STORE} strategy is set - an earlier version licensed only one of the two declaration routes, and the
     * other one silently flattened the frame.
     * <p>
     * {@code restoreLayout} deliberately does NOT come through here. Its placeholders are placed so the file's own
     * geometry can be read over them, and a session that restored an arrangement must never hold the licence to
     * re-apply programmed regions - that repair would throw away the dividers the user tuned, which is what the
     * hand-tuned-layout cell and {@code ContentPane.enterSkeletonMode}'s own guard pin.
     * <p>
     * A declaration may carry a label; a restored layout has none, since the file records ids only.
     */
    public void preparePlaceholders(final Collection<PendingRegion> pendingViews) {
        //One hop for the whole batch. Every touch inside belongs on the EDT - the licence flag, each placeholder
        //placement and the framework's missing-dockable strategy - and this route is now reachable from a strategy
        //listener thread holding its own monitor, where N separate INVOKE_AND_WAIT round trips would lengthen the
        //window in which that thread is parked on the EDT (the freeze shape this class names in its own comments).
        //setMissingStrategy in particular was a cross-thread write to framework state the EDT reads on restore.
        try {
            EventDispatchThreadUtil.invokeAndWait(() -> placePlaceholdersOnEdt(pendingViews));
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.warn("Not placing the placeholder batch of [%s] pending views: the hop to the EDT was interrupted"
                    + " ([%s]).", Integer.valueOf(pendingViews.size()), e);
            return;
        }
        LOG.info("Prepared a placeholder skeleton for [%s] pending views: [%s].",
                Integer.valueOf(pendingViews.size()), idsOf(pendingViews));
    }

    private void placePlaceholdersOnEdt(final Collection<PendingRegion> pendingViews) {
        //Both routes keep the books: declarePendingRegions claims every id a plan names (including one already
        //standing in, which it filters out before the placer is reached), and the placer claims what it actually
        //places - so no route can put a placeholder on screen without the session owning it afterwards. A restored
        //layout never comes through here, which is the point: its slots stay the file's until a plan claims them.
        for (final PendingRegion pendingRegion : pendingViews) {
            restoredPlaceholderIds.remove(pendingRegion.getPlaceholderId());
            declaredPlaceholderIds.add(pendingRegion.getPlaceholderId());
        }
        contentPane.enterSkeletonMode();
        for (final PendingRegion pendingView : pendingViews) {
            contentPane.showView(new PlaceholderView(pendingView.getPlaceholderId(), pendingView.getLabel()),
                    pendingView.getLocation(), false);
        }
        //a placeholder whose real view has not arrived yet keeps its slot instead of being purged
        contentPaneView.getControl().setMissingStrategy(MissingCDockableStrategy.STORE);
    }

    /**
     * A snapshot of the ids the last {@code restoreLayout} pre-created; empty before any restore. Handed out as a copy
     * because the caller unions it with its own declarations to form a prune set.
     */
    public Set<String> getRestoredPlaceholderIds() {
        final Set<String> copy = ILockCollectionFactory.getInstance(false).newLinkedSet();
        copy.addAll(restoredPlaceholderIds);
        return copy;
    }

    /**
     * The ids this session's declaration routes placed (including a listener reserving its own space at the moment it
     * opens - see the trading walk). Handed out as a copy for the same reason as {@link #getRestoredPlaceholderIds()}.
     */
    public Set<String> getDeclaredPlaceholderIds() {
        final Set<String> copy = ILockCollectionFactory.getInstance(false).newLinkedSet();
        copy.addAll(declaredPlaceholderIds);
        return copy;
    }

    private static Set<String> idsOf(final Collection<PendingRegion> pendingViews) {
        final Set<String> ids = ILockCollectionFactory.getInstance(false).newLinkedSet();
        for (final PendingRegion pendingView : pendingViews) {
            ids.add(pendingView.getPlaceholderId());
        }
        return ids;
    }

    public boolean saveLayout(final File layoutFile) {
        if (layoutFile == null) {
            LOG.warn("Refusing to save a layout with no target file - a null here means the storage directory could "
                    + "not be resolved, and a relative path would put the arrangement where nothing reads it.");
            return false;
        }
        //was "//not yet": the arrangement could only ever be saved by hand with Ctrl+S, which is why restoring it was
        //the only way the app ever got the layout its users wanted
        final Set<String> pending = contentPane.getOpenPlaceholderIds();
        //Two kinds of open placeholder, and only one of them means "this frame is half-built". A slot whose id the
        //saved file already named IS the arrangement the save exists to keep: writing it back re-emits what was read,
        //whatever this session did with it in between - and refusing on it made a start that restores a long-lived
        //file unable to save ever again (witnessed live today at 13:00: [51] restored slots, every later autosave
        //refused, the file frozen at 174,180 bytes because no write happened at all). A preview whose id the file
        //never named is the arrangement this session is building, and that one still blocks.
        //through the snapshot getter: the live set is written by declaration passes on other threads
        pending.removeAll(getRestoredPlaceholderIds());
        if (!pending.isEmpty()) {
            //the arrangement is saved when the frame is hidden, which on an early-UI start can happen while the
            //placeholders are still open; persisting that skeleton would replace the user's layout with placeholders
            LOG.info("Not writing layout [%s]: [%s] views are still pending - [%s].", layoutFile.getAbsolutePath(),
                    pending.size(), pending);
            return false;
        }
        try {
            Files.forceMkdir(layoutFile.getParentFile());
            //The docking tree belongs to the EDT, and the periodic pass reaches a save from a pool thread, so the
            //framework call hops instead of assuming the caller's thread. On the EDT this is a direct call.
            final IOException[] writeError = new IOException[1];
            EventDispatchThreadUtil.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    try {
                        contentPaneView.getControl().writeXML(layoutFile);
                    } catch (final IOException e) {
                        //carried back so this method's own catch still sees the framework's exception type
                        writeError[0] = e;
                    }
                }
            });
            if (writeError[0] != null) {
                throw writeError[0];
            }
            writeVersionStamp(layoutFile);
            LOG.info("Layout written to [%s], [%s] bytes, version [%s].", layoutFile.getAbsolutePath(),
                    layoutFile.length(), LAYOUT_VERSION);
            return true;
        } catch (final Exception e) {
            Err.process(e);
            return false;
        }
    }

    /**
     * Registers the save-on-close hook. Independent of whether a layout file already exists: with the two steps merged
     * the hook was only installed when a file was found, so the very first session of a new installation never saved
     * anything, and the feature looked broken until somebody pressed Ctrl+S.
     */
    public void installAutoSave(final File layoutFile) {
        if (layoutFile == null) {
            //no target means no persistence at all - the timer, the teardown writer and the stale sweep all need a file
            LOG.info("Not installing the layout autosave: this run has no storage directory to write into.");
            return;
        }
        if (autoSaveInstalled) {
            return;
        }
        autoSaveInstalled = true;
        removeStaleStagedLayout(layoutFile);
        RichApplicationHookManager.register(new RichApplicationHookSupport() {
            @Override
            public void hideMainFrameDone() {
                //staged and moved like every other writer, so a JVM that dies mid-write cannot leave the user's file
                //missing or half written
                saveLayoutAtomically(layoutFile, "the exit hook");
            }
        });
        //A terminated session used to lose the arrangement: hideMainFrameDone is reached by File->Exit only, and a
        //SIGTERM never gets there (measured live 2026-12-15: a TERM'd demo wrote no layout.xml at all). The house SPI is
        //used rather than Runtime.addShutdownHook because that manager already owns the hook set. SIGKILL still cannot
        //be caught - no hook runs at all - and the window-manager close button of this application is MINIMIZE, which
        //keeps the JVM alive and so triggers neither save; that stays a documented behaviour, not something a hook fixes.
        ShutdownHookManager.registerNoThrow(new IShutdownHook() {
            @Override
            public void shutdown() {
                saveLayoutAtShutdown(layoutFile);
            }
        });
        scheduleAutosave(layoutFile);
        LOG.info("Layout auto-save installed for [%s] - on exit, on JVM teardown, and every [%s].",
                layoutFile.getAbsolutePath(), AUTOSAVE_INTERVAL);
    }

    /**
     * The teardown half of the save: same file, same guards, but bounded and only if the session has not already
     * written. Package-visible for the cells - they can pin the decision (already saved / placeholders pending /
     * writes within the bound); whether the hook really runs at JVM exit is witnessed by a live run, not by a cell.
     */
    public void saveLayoutAtShutdown(final File layoutFile) {
        //Teardown logging is best effort (log4j2 may close its appenders while hooks are still running), but the house
        //log is still the only place that can separate "the hook never ran" from "the hook ran and refused", so the
        //attempt is announced up front; the layout file itself is the real witness.
        LOG.info("Layout teardown save requested for [%s].", layoutFile.getAbsolutePath());
        //Deliberately no "skip if nothing changed" guard: the only cheap detector is the view
        //census, and a divider drag - the edit a user makes most often - changes nothing in it, so such a
        //guard would silently drop the very arrangement the teardown save exists to keep. Re-writing a file
        //that is already correct costs one write, and the placeholder records it re-emits are the file's own slots:
        //restore puts them back and they never block a save, because the guard counts only the previews a session
        //declared for views it has not opened yet.
        if (!EventDispatchThreadUtil.isEventDispatchThread()) {
            //the whole publish, not just the framework call: the staging write, the stamp and the rename belong on the
            //EDT like every other writer's. Measured (a SIGTERM'd Swing JVM): inside a shutdown hook the EDT is still
            //alive and pumping, so the hop answers; the join below is what keeps a wedged EDT from hanging shutdown.
            final Thread writer = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        EventDispatchThreadUtil.invokeAndWait(new Runnable() {
                            @Override
                            public void run() {
                                publishLayoutAtomically(layoutFile, "the teardown save");
                            }
                        });
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                        LOG.info("The teardown layout save was interrupted before it reached the EDT - keeping the"
                                + " layout file as it is.");
                    }
                }
            }, "layout-shutdown-save");
            writer.setDaemon(true);
            writer.start();
            try {
                writer.join(SHUTDOWN_SAVE_TIMEOUT.millisValue());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (writer.isAlive()) {
                LOG.info("Giving up on the shutdown layout save after [%s] - keeping the layout file as it is.",
                        SHUTDOWN_SAVE_TIMEOUT);
            }
        } else {
            publishLayoutAtomically(layoutFile, "the teardown save");
        }
    }

    /**
     * A session that dies between the staged write and the atomic publish leaves the staging file in the application
     * directory, and the teardown path cannot report it - at that point the logging appenders may already be closed
     * (measured live 2026-12-16: a TERM'd demo logged its house-hook work but nothing at all from this seam). So the
     * NEXT start reports it and clears it: a never-published layout tree is not a layout, and a restore can never see
     * it. Public for the cells, like the teardown seam itself, so it can be reached without installing the hooks again.
     */
    public boolean removeStaleStagedLayout(final File layoutFile) {
        //by directory, not by guessing targets: a staged file whose published twin was later deleted, or whose name
        //normalised to a different spelling than the one asked for, belongs to no target this method can derive, and it
        //would sit in the configuration directory forever. The staged name carries the writing process's id, so a file
        //another instance may still be writing is left alone while it is fresh.
        final File directory = layoutFile.getParentFile();
        if (directory == null) {
            return false;
        }
        final File[] stale = directory.listFiles((dir, name) -> name.contains(STAGING_SUFFIX));
        if (stale == null || stale.length == 0) {
            return false;
        }
        final long now = FDateMillis.nowMillis();
        boolean removed = false;
        for (final File staleStaging : stale) {
            if (now - staleStaging.lastModified() < STALE_STAGING_GRACE.millisValue()) {
                LOG.info("Leaving the staged layout [%s] alone - it is younger than [%s], so another instance of this"
                        + " application may still be writing it.", staleStaging.getAbsolutePath(),
                        STALE_STAGING_GRACE);
                continue;
            }
            LOG.warn("A previous session left a staged layout at [%s] ([%s] bytes) that was never published - removing it.",
                    staleStaging.getAbsolutePath(), staleStaging.length());
            Files.deleteQuietly(staleStaging);
            //the contract is the state afterwards, not the attempt (same rule NamedLayouts.delete publishes)
            removed |= !staleStaging.exists();
        }
        return removed;
    }

    /**
     * The staged files of one target. A census seam for the cells (the install sweep works by directory, because a
     * staged file can outlive the target it was staged for); nothing in the writer path calls it.
     */
    public static File[] stagedFilesOf(final File layoutFile) {
        final File directory = layoutFile.getParentFile();
        if (directory == null) {
            return new File[0];
        }
        final File[] found = directory.listFiles(
                (dir, name) -> name.startsWith(layoutFile.getName() + STAGING_SUFFIX));
        return found != null ? found : new File[0];
    }

    /**
     * Staged beside the target, but never at the same name twice: the guard read, the framework write, the version
     * stamp and the rename are not one atomic unit across threads, so two writers of one target sharing a staging path
     * can truncate each other's file and publish half a document. The name carries a sequence and the process id, and
     * the sweep above matches by substring so a leftover of any attempt is still found.
     */
    private static File getStagingFile(final File layoutFile) {
        return new File(layoutFile.getParentFile(), layoutFile.getName() + STAGING_SUFFIX + "."
                + STAGING_SEQUENCE.incrementAndGet() + "." + ProcessHandle.current().pid());
    }

    /**
     * Write beside the target, publish with the house atomic rename. Reason, measured by the teardown pass rather than
     * assumed: at JVM exit several hooks run CONCURRENTLY and in unspecified order - Spring's own context close, the
     * temp-directory cleaner, every IShutdownHook bean (ShutdownHookManager gives each hook its own Thread and hands it
     * to Runtime.addShutdownHook separately, and the JDK starts them all before joining any). The framework's writeXML
     * lands directly on the target name, so a JVM that ends mid-write costs the user their layout file entirely, which
     * is worse than one stale arrangement. The same shape protects an explicit named save: the user applies that file
     * days later, and a half-written document is then a torn-down UI with nothing to put back.
     *
     * @return whether the target now holds a complete document
     * <p>
     * The one writer shape, public because every route into a save has to take it: exit hook, Ctrl+S, the periodic
     * pass, the teardown hook, a named save. A writer that skips it can leave the user's file missing or half written.
     */
    public boolean saveLayoutAtomically(final File layoutFile, final String origin) {
        if (layoutFile == null) {
            LOG.warn("Refusing to publish a layout for [%s] with no target file - the storage directory could not be"
                    + " resolved.", origin);
            return false;
        }
        return publishLayoutAtomically(layoutFile, origin);
    }

    private boolean publishLayoutAtomically(final File layoutFile, final String origin) {
        lastWriteThreadName = Thread.currentThread().getName();
        final File staging = getStagingFile(layoutFile);
        boolean written = false;
        try {
            //saveLayout answers now: a write that failed part-way can leave a non-empty staging file behind, and the
            //point of staging is that the published document is whole
            written = saveLayout(staging);
            if (!written || !staging.isFile() || staging.length() == 0) {
                //the pending-placeholder guard refused, or the write itself failed; either way the previous file stands
                return false;
            }
            //the version stamp is the cheapest fact that says the staged document is complete
            final int stamped = readVersionStamp(staging);
            if (stamped != LAYOUT_VERSION) {
                LOG.warn("Not publishing [%s] for [%s]: the staged document is stamped version [%s], expected [%s].",
                        staging.getAbsolutePath(), origin, Integer.valueOf(stamped),
                        Integer.valueOf(LAYOUT_VERSION));
                return false;
            }
            Files.moveAtomic(staging.toPath(), layoutFile.toPath());
            LOG.info("Layout published for [%s]: [%s], [%s] bytes, version [%s], by thread [%s].", origin,
                    layoutFile.getAbsolutePath(), layoutFile.length(), LAYOUT_VERSION, lastWriteThreadName);
            return true;
        } catch (final Throwable t) {
            //a save attempt that throws must not kill the calling thread quietly - at teardown that was invisible
            LOG.warn("The layout save for [%s] failed for [%s]: [%s]", origin, layoutFile.getAbsolutePath(), t);
            Err.process(t);
            return false;
        } finally {
            //one staged file per attempt, and none of them survives the attempt
            Files.deleteQuietly(staging);
        }
    }

    /**
     * Arms the periodic pass. The body contains itself: the house scheduled executor does not keep a periodic task
     * alive after it throws, and its default handler does not report the death either, so one failure would silently
     * switch this guarantee off for the rest of the session.
     */
    private synchronized void scheduleAutosave(final File layoutFile) {
        if (autosaveFuture != null) {
            //one pass per installation - a re-installed manager must not stack timers on one file
            autosaveFuture.cancel(false);
        }
        autosaveFuture = AUTOSAVE_EXECUTOR.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                autosaveTick(layoutFile);
            }
        }, AUTOSAVE_INTERVAL.millisValue(), AUTOSAVE_INTERVAL.millisValue(), TimeUnit.MILLISECONDS);
    }

    /**
     * What the schedule actually calls. A seam so the cells can exercise the tick itself: a cell that calls
     * {@code queueAutosavePass} directly survives a tick that went back to writing on the pool thread - measured
     * 2026-12-16, where exactly that arm survived the whole suite.
     */
    public void autosaveTick(final File layoutFile) {
        queueAutosavePass(layoutFile);
    }

    /**
     * The timer body. It hands the pass to the EDT rather than writing on the pool thread: with every writer running
     * on the EDT, two of them cannot share one staging path, and the guard keeps a wedged EDT from queueing pass after
     * pass. Public for the cells - the law it carries is only observable if a cell can call it and read which thread
     * ended up writing.
     */
    public void queueAutosavePass(final File layoutFile) {
        if (!autosavePassQueued.compareAndSet(false, true)) {
            LOG.info("The previous autosave pass has not reached the EDT yet - skipping this one.");
            return;
        }
        EventDispatchThreadUtil.invokeLater(new Runnable() {
            @Override
            public void run() {
                try {
                    runAutosavePass(layoutFile);
                } finally {
                    autosavePassQueued.set(false);
                }
            }
        });
    }

    /** One pass, never throwing. Public for the cells, which can pin the law without waiting out the interval. */
    public void runAutosavePass(final File layoutFile) {
        try {
            publishLayoutAtomically(layoutFile, "the autosave");
        } catch (final Throwable t) {
            LOG.warn("The layout autosave for [%s] threw: [%s]", layoutFile, t);
            Err.process(t);
        }
    }

    /**
     * Puts every dockable the file names in as a placeholder first, so a slot survives the arrival of a view that is not
     * on screen yet, and then reads the file over it. A view whose id the file recorded ADOPTS its placeholder - the
     * declaration route and the restore route bind the same way, by id, which is what removed the earlier distinction
     * between a "real" id and a declared one.
     * <p>
     * A record this session will never fill cannot be recognised here: no strategy or connection has registered yet, so
     * the ids this session will produce do not exist yet. The application's registration pass closes them
     * ({@code ContentPane.pruneUnclaimedPlaceholders}), and a running session that applies a layout drops whatever the
     * fill pass did not claim (below) - because an open placeholder THIS SESSION declared blocks every later save.
     */
    public boolean restoreLayout(final File layoutFile) {
        final RestorePlan plan = planRestore(layoutFile);
        if (plan == null) {
            return false;
        }
        final boolean runningSession = contentPane.hasOpenViews();
        //a saved arrangement becomes the user's layout below: from here on region arrivals must not re-compose the
        //programmed tree over it. The placeholders shown below are created at Centre, so composing them would group
        //the saved slots as centre tabs; the flag also covers any region view arriving before readXML has installed
        //the saved tree.
        contentPaneView.setProgrammedRegionLayout(false);
        boolean restored = false;
        try {
            showRestorePlaceholders(plan.placeholders);
            //the provenance the prune needs: these slots are the file's, not this route's, but the walk is the only pass
            //that runs late enough to know which of them this session will never fill
            restoredPlaceholderIds = plan.placeholders;
            //a view that has not arrived yet keeps its slot in the tree instead of having it purged, so the real view can
            //still take the region the file recorded for it
            contentPaneView.getControl().setMissingStrategy(MissingCDockableStrategy.STORE);
            contentPaneView.getControl().readXML(plan.effectiveFile(layoutFile));
            //the saved arrangement is installed: from here on the file owns the layout, never the programmed composer
            restored = true;
            completeRestore(layoutFile, plan, runningSession);
            return true;
        } catch (final IOException e) {
            //the framework has already torn the running layout down at this point, so silence here means an empty UI
            //with no hint how it got that way
            Err.process(e);
            return false;
        } finally {
            if (!restored) {
                dropFailedRestorePlaceholders(plan.placeholders);
            }
            if (plan.migratedFile != null) {
                Files.deleteQuietly(plan.migratedFile);
            }
        }
    }

    private void showRestorePlaceholders(final Set<String> placeholders) {
        for (final String placeholder : placeholders) {
            final PlaceholderView placeholderView = new PlaceholderView(placeholder);
            contentPane.showView(placeholderView, WorkingAreaLocation.Center, false);
        }
    }

    private void completeRestore(final File layoutFile, final RestorePlan plan, final boolean runningSession) {
        LOG.info("Layout restored from [%s]: [%s] slot(s) named by the file, each put in as a placeholder first - a"
                + " view that is already open keeps its place, and while a placeholder stays open this session's"
                + " arrangement is not saved. Forgotten as unclaimable: [%s] record(s) in the retired placeholder"
                + " spelling.", layoutFile.getAbsolutePath(), Integer.valueOf(plan.placeholders.size()),
                Integer.valueOf(plan.retiredCount));
        notifyLayoutApplied();
        if (runningSession) {
            //The fill pass has had its chance: a placeholder still open at this point stands for a view this session
            //will not open, and the pending-placeholder guard would then refuse every later save - the arrangement
            //the user just applied would never reach disk. A start keeps its previews; a running session does not.
            final int dropped = contentPane.removeOpenPlaceholders();
            if (dropped > 0) {
                LOG.info("Dropped [%s] placeholder(s) the restored file named for views this running session did not"
                        + " open - one left open would block every later save of what is on screen now.",
                        Integer.valueOf(dropped));
            }
        }
    }

    /**
     * Nothing was restored: the programmed regions still own the arrangement (on IOException, on an unchecked failure
     * of readXML and on any failure of the placeholder pass alike), and the slots this failed file named leave again -
     * they would otherwise stand for views of a layout that was never applied.
     */
    private void dropFailedRestorePlaceholders(final Set<String> placeholders) {
        contentPaneView.setProgrammedRegionLayout(true);
        final int dropped = contentPane.removePlaceholders(placeholders);
        if (dropped > 0) {
            LOG.info("Dropped [%s] placeholder(s) the failed restore had put in.", Integer.valueOf(dropped));
        }
    }

    /**
     * Reads and validates the file part of restoreLayout: the version stamp, the placeholder ids the file names and the
     * one-time retirement migration (strip world records from the document) with its retired count.
     */
    private static RestorePlan planRestore(final File layoutFile) {
        final int stampedVersion = readVersionStamp(layoutFile);
        //a file without a stamp comes from a build before the region model was versioned - its split node ids live in
        //the same integer space the framework now uses for its own generated nodes, so applying it under the current
        //model is how "the layout is wrong and I cannot get rid of it" happens. It is refused like a foreign version.
        if (stampedVersion != LAYOUT_VERSION) {
            LOG.info("Ignoring layout [%s]: it is stamped version [%s] (0 means written before versioning existed),"
                    + " this build is version [%s] - placing views in their programmed regions instead. Use Reset"
                    + " Layout to discard the file.", layoutFile.getAbsolutePath(), stampedVersion, LAYOUT_VERSION);
            return null;
        }
        final Set<String> placeholders = extractPlaceholders(layoutFile);
        if (placeholders.isEmpty()) {
            //nothing named in the file: applying it would only tear the running layout down
            LOG.info("Ignoring layout [%s]: it names no dockable to restore.", layoutFile.getAbsolutePath());
            return null;
        }

        //one-time migration of this library's own retired spelling - see RETIRED_PLACEHOLDER_PREFIX for why these
        //ids are provably unclaimable. The document handed to the framework has their records removed, so the
        //framework cannot re-emit them on later saves; the store file itself converges on the next normal save.
        final Set<String> retired = ILockCollectionFactory.getInstance(true).newLinkedSet();
        for (final String placeholder : placeholders) {
            if (placeholder.startsWith(RETIRED_PLACEHOLDER_PREFIX)) {
                retired.add(placeholder);
            }
        }
        File migratedFile = null;
        if (!retired.isEmpty()) {
            placeholders.removeAll(retired);
            if (placeholders.isEmpty()) {
                LOG.info("Ignoring layout [%s]: after forgetting [%s] record(s) in the retired placeholder spelling, it"
                        + " names no dockable this build could ever bind.", layoutFile.getAbsolutePath(),
                        Integer.valueOf(retired.size()));
                return null;
            }
            migratedFile = stripRetiredRecords(layoutFile, retired);
        }
        return new RestorePlan(placeholders, migratedFile, retired.size());
    }

    private static final class RestorePlan {
        private final Set<String> placeholders;
        private final File migratedFile;
        private final int retiredCount;

        private RestorePlan(final Set<String> placeholders, final File migratedFile, final int retiredCount) {
            this.placeholders = placeholders;
            this.migratedFile = migratedFile;
            this.retiredCount = retiredCount;
        }

        private File effectiveFile(final File requested) {
            return migratedFile != null ? migratedFile : requested;
        }
    }

    public synchronized void addLayoutAppliedListener(final Runnable listener) {
        layoutAppliedListeners.add(listener);
    }

    private synchronized List<Runnable> layoutAppliedSnapshot() {
        return new ArrayList<>(layoutAppliedListeners);
    }

    /**
     * Each pass runs on its own thread, never on the caller's. The listeners open views, and a listener's own method
     * takes that listener's monitor - which a strategy thread can be holding while it waits for the EDT (at the lines:
     * {@code AViewStrategyListener.onTickTimeFinished} is synchronized and reaches {@code ContentPane.showView}, which
     * is {@code @EventDispatchThread(INVOKE_AND_WAIT)}). Called from the EDT that is a cycle: the EDT parks on the
     * monitor while the monitor's holder parks on the EDT, and neither side has a timeout.
     * <p>
     * The pass is asynchronous with the apply, so no caller may assume the application has filled its slots by
     * the time {@code restoreLayout} returns - a cell that asserted that synchronously went red.
     */
    private void notifyLayoutApplied() {
        for (final Runnable listener : layoutAppliedSnapshot()) {
            final Thread pass = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        listener.run();
                    } catch (final Throwable t) {
                        //one application's fill pass must not undo another's layout, and it must not go quiet either
                        LOG.warn("The layout-apply pass threw: [%s]", t);
                        Err.process(t);
                    }
                }
            }, "layout-apply-fill");
            pass.setDaemon(true);
            pass.start();
        }
    }


    public String getCurrentNamedLayout() {
        return currentNamedLayout;
    }

    /**
     * Saves what is on screen under a name. The pending-placeholder guard is shared with the automatic saves, but an
     * explicit verb has to answer to the user rather than to the log: a refusal that only writes a line is how "I saved
     * it and it did not stick" ends up blamed on the menu.
     */
    public boolean saveNamedLayout(final String name) {
        return saveNamedLayout(name, true);
    }

    /**
     * @param reportToUser whether a refusal also reaches the screen. An automatic caller is happy with the log; an
     *        explicit verb is not, and the cells pin the decision without opening a modal on a suite fork.
     */
    public boolean saveNamedLayout(final String name, final boolean reportToUser) {
        final File target = NamedLayouts.getFile(name);
        if (target == null) {
            LOG.warn("Refusing to save a layout under [%s]: the name does not map to a file in [%s].", name,
                    NamedLayouts.getDirectory().getAbsolutePath());
            if (reportToUser) {
                Dialogs.showMessageDialog(dialogParent(), "That name cannot be used for a layout.");
            }
            return false;
        }
        final String collision = NamedLayouts.findCollidingName(name);
        if (collision != null) {
            //two spellings can map to one file (normalisation rewrites : * ? < > = ' | " to letters, and a Windows
            //checkout folds case); silently rewriting the entry the user did not name is never the right answer
            LOG.warn("Refusing to save a layout as [%s]: it maps to the same file as the existing layout [%s].", name,
                    collision);
            if (reportToUser) {
                Dialogs.showMessageDialog(dialogParent(), "[" + name
                        + "] would replace the existing layout [" + collision + "] - choose another name.");
            }
            return false;
        }
        final Set<String> pending = contentPane.getOpenPlaceholderIds();
        //same split as saveLayout: a named layout of a restored frame is a legitimate thing to capture, and the file's
        //own slots are not a half-built arrangement.
        //through the snapshot getter: the live set is written by declaration passes on other threads
        pending.removeAll(getRestoredPlaceholderIds());
        if (!pending.isEmpty()) {
            LOG.info("Not saving the layout as [%s]: [%s] views are still pending - [%s].",
                    NamedLayouts.toName(target), Integer.valueOf(pending.size()), pending);
            if (!reportToUser) {
                return false;
            }
            Dialogs.showMessageDialog(dialogParent(), "[" + pending.size()
                    + "] views have not finished loading yet, so what is on screen is not yet an arrangement worth"
                    + " saving. Wait for them and save again.");
            return false;
        }
        final String layoutName = NamedLayouts.toName(target);
        if (!publishLayoutAtomically(target, "the layout '" + layoutName + "'")) {
            return false;
        }
        currentNamedLayout = layoutName;
        return true;
    }

    /**
     * Applies a named layout to the running session. The framework tears the current arrangement down before putting
     * the recorded tree back, which is why the menu asks first; a version this build refuses is reported to the user
     * and not only to the log.
     */
    public boolean applyNamedLayout(final String name) {
        return applyNamedLayout(name, true);
    }

    public boolean applyNamedLayout(final String name, final boolean reportToUser) {
        final File target = NamedLayouts.getFile(name);
        if (target == null || !target.isFile()) {
            LOG.info("Cannot apply layout [%s]: no such file.", name);
            if (reportToUser) {
                Dialogs.showMessageDialog(dialogParent(), "That layout is no longer there.");
            }
            return false;
        }
        if (!restoreLayout(target)) {
            //restoreLayout names the reason in the log (foreign version, nothing to restore, unreadable file)
            if (!reportToUser) {
                return false;
            }
            Dialogs.showMessageDialog(dialogParent(), "The layout '" + NamedLayouts.toName(target)
                    + "' could not be applied - this build may not understand it (see the log).");
            return false;
        }
        currentNamedLayout = NamedLayouts.toName(target);
        return true;
    }

    public boolean deleteNamedLayout(final String name) {
        if (!NamedLayouts.delete(name)) {
            LOG.info("Layout [%s] is still on disk after the delete attempt - not reporting it as removed.", name);
            return false;
        }
        final String fileName = NamedLayouts.toFileName(name);
        if (fileName != null && fileName.equals(currentNamedLayout)) {
            currentNamedLayout = null;
        }
        LOG.info("Layout [%s] deleted from [%s].", name, NamedLayouts.getDirectory().getAbsolutePath());
        return true;
    }

    /**
     * The View -> Layouts submenu: keep the current arrangement under a name, put one back, drop one, and the reset
     * entry that already existed as a top-level item. A factory rather than a stored menu, because {@code MenuBarView}
     * re-invokes {@code getViewMenuItems()} on every popup and drops the children again on close - so the list can read
     * the directory here and cannot go stale between saves.
     */
    public JMenu newLayoutsMenu() {
        final JMenu menu = new JMenu("Layouts");
        menu.setName("layouts");
        final JMenuItem saveAs = new JMenuItem("Save Current As...");
        saveAs.setName("saveNamedLayout");
        saveAs.addActionListener(e -> {
            final String name = Dialogs.showInputDialog(dialogParent(), "Name for the arrangement on screen:");
            if (name != null) {
                saveNamedLayout(name);
            }
        });
        menu.add(saveAs);
        final List<String> names = NamedLayouts.listNames();
        if (!names.isEmpty()) {
            final String current = currentNamedLayout;
            for (final String name : names) {
                final JMenu entry = new JMenu(name.equals(current) ? name + " (current)" : name);
                final JMenuItem apply = new JMenuItem("Apply");
                apply.setName("applyNamedLayout");
                apply.addActionListener(e -> {
                    if (Dialogs.showConfirmDialog(dialogParent(), "Apply layout [" + name
                            + "]? What is on screen now will be replaced.") == javax.swing.JOptionPane.OK_OPTION) {
                        applyNamedLayout(name);
                    }
                });
                entry.add(apply);
                final JMenuItem remove = new JMenuItem("Delete");
                remove.setName("deleteNamedLayout");
                remove.addActionListener(e -> {
                    if (Dialogs.showConfirmDialog(dialogParent(), "Delete layout [" + name + "]?") == javax.swing.JOptionPane.OK_OPTION) {
                        deleteNamedLayout(name);
                    }
                });
                entry.add(remove);
                menu.add(entry);
            }
        }
        menu.addSeparator();
        menu.add(newResetLayoutMenuItem());
        return menu;
    }

    /**
     * Where this installation keeps its layout, or null when there is no installation to keep it in (no design-time
     * application yet). The null is deliberate: {@code new File(null, name)} is a CURRENT-DIRECTORY path, so a suite or
     * a headless caller would write {@code layout.xml} into whatever folder the process happens to start in - invisible
     * to the user and invisible to the next start of the application.
     * Static because the menu factory, the startup hook and the reset path all need the same answer, and an unexposed
     * path is how a feature ends up with no entry point.
     */
    public static File getLayoutFile() {
        return newLayoutFile(RichApplicationProperties.getStorageDirectory());
    }

    /**
     * The same answer for a given storage directory, kept separate so the refusal of a null directory is a testable
     * decision rather than a property of the ambient application state.
     */
    public static File newLayoutFile(final File storageDirectory) {
        if (storageDirectory == null) {
            return null;
        }
        return new File(storageDirectory, LAYOUT_FILE_NAME);
    }

    /**
     * Resets the layout of this installation (the file named by {@link #getLayoutFile()}).
     */
    public void resetLayout() {
        final File layoutFile = getLayoutFile();
        if (layoutFile == null) {
            //no file to delete, but the arrangement on screen is still reset to the programmed regions: a restore
            //applied under another storage directory may have handed ownership to that file (ownership flag false)
            resetToProgrammedRegions();
            LOG.info("Layout reset to the programmed regions of this build (version [%s]); no saved layout file exists"
                    + " to delete.", LAYOUT_VERSION);
            return;
        }
        resetLayout(layoutFile);
    }

    /**
     * A menu entry for the above, with the confirmation the user deserves before their arrangement is discarded:
     * the reset is the escape hatch for "the layout is wrong and I cannot fix it", so it has to be reachable without
     * hunting for a file in the config directory.
     */
    public JMenuItem newResetLayoutMenuItem() {
        final JMenuItem item = new JMenuItem("Reset Layout");
        item.setName("resetLayout");
        item.addActionListener(e -> {
            if (Dialogs.showConfirmDialog(dialogParent(), "Reset the window layout to this build's default? Your saved"
                    + " arrangement will be discarded.") == javax.swing.JOptionPane.OK_OPTION) {
                resetLayout();
            }
        });
        return item;
    }

    /**
     * Drops the saved arrangement and puts every visible view back into the region it asked for; The saved file is
     * removed rather than ignored, so the next start does not restore what was just discarded, and the working area's
     * skeleton is cleared before the views are re-placed - re-applying the regions against the split nodes the discarded
     * arrangement left behind is what made the same asks produce a different layout.
     */
    public void resetLayout(final File layoutFile) {
        if (layoutFile.exists() && !layoutFile.delete()) {
            LOG.info("Could not delete layout [%s] - it will be restored again on the next start.",
                    layoutFile.getAbsolutePath());
        }
        resetToProgrammedRegions();
        LOG.info("Layout reset to the programmed regions of this build (version [%s]).", LAYOUT_VERSION);
    }

    /**
     * Reset's contract: the programmed regions own the arrangement again, composed with their fixed RATIO defaults
     * (any divider the user moved is discarded, unlike a re-composition on arrival). A working area holding a view
     * outside the region contract falls back to ContentPane's deterministic single-ask re-apply.
     */
    private void resetToProgrammedRegions() {
        contentPaneView.setProgrammedRegionLayout(true);
        if (!WorkingAreaRegionLayout.composeDefaults(contentPaneView.getWorkingArea())) {
            contentPane.reapplyRegions();
        }
    }

    /**
     * Stamps the file with the layout version this build writes. Static because the manual Ctrl+S path in
     * {@code ContentPaneView} saves through the same stamp without injecting this manager.
     */
    public static void writeVersionStamp(final File layoutFile) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            final DocumentBuilder builder = factory.newDocumentBuilder();
            final Document doc = builder.parse(layoutFile);
            doc.getDocumentElement().normalize();
            final NodeList existing = doc.getElementsByTagName(VERSION_ELEMENT_NAME);
            for (int i = existing.getLength() - 1; i >= 0; i--) {
                existing.item(i).getParentNode().removeChild(existing.item(i));
            }
            final Element stamp = doc.createElement(VERSION_ELEMENT_NAME);
            stamp.setAttribute(VERSION_ATTRIBUTE_NAME, Integer.toString(LAYOUT_VERSION));
            doc.getDocumentElement().appendChild(stamp);
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc),
                    new StreamResult(layoutFile));
        } catch (final Exception e) {
            Err.process(e);
        }
    }

    /**
     * @return the stamped version, or 0 when the file carries no stamp (a layout saved by hand predates versioning and
     *         is still applied) or cannot be read
     */
    public static int readVersionStamp(final File layoutFile) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            final DocumentBuilder builder = factory.newDocumentBuilder();
            final Document doc = builder.parse(layoutFile);
            final NodeList nodes = doc.getElementsByTagName(VERSION_ELEMENT_NAME);
            if (nodes.getLength() == 0) {
                return 0;
            }
            final String value = nodes.item(0).getAttributes().getNamedItem(VERSION_ATTRIBUTE_NAME).getNodeValue();
            return Integer.parseInt(value.trim());
        } catch (final Exception e) {
            return 0;
        }
    }

    /**
     * The dockable ids a layout file names. Package-visible for the cells: the id extraction has an escaping trap
     * (dots inside an id are encoded as {@code \.}), and that is only pinnable at this seam.
     */
    static Set<String> extractPlaceholders(final File layoutFile) {
        //The set returned here becomes the LIVE provenance book at :712 (restoreLayout assigns it straight to
        //restoredPlaceholderIds), where both declaration routes write and the EDT reads it - so it must come from
        //the thread-safe factory; the unsafe one was measured reachable again on every restore (review panel 18:0x).
        final Set<String> result = ILockCollectionFactory.getInstance(true).newLinkedSet();

        try {
            final DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
            final DocumentBuilder dBuilder = dbFactory.newDocumentBuilder();
            final Document doc = dBuilder.parse(layoutFile);
            doc.getDocumentElement().normalize();

            final NodeList nList = doc.getElementsByTagName(PLACEHOLDER_ELEMENT_NAME);
            for (int i = 0; i < nList.getLength(); i++) {
                final Node item = nList.item(i);
                final Node firstChild = item.getFirstChild();
                if (firstChild == null) {
                    continue;
                }
                final String nodeValue = firstChild.getNodeValue();
                //NOT substringAfterLast('.'): the framework escapes a dot INSIDE an id as '\.', and our view ids are
                //model-derived composites that do contain dots (ChartView - <model>), so the last dot is often the
                //escaped one and the id comes back truncated - a placeholder that can never be bound
                final String encodedViewId;
                if (nodeValue.startsWith(SINGLE_PLACEHOLDER_PREFIX)) {
                    encodedViewId = nodeValue.substring(SINGLE_PLACEHOLDER_PREFIX.length());
                } else {
                    LOG.info("Layout [%s] has a placeholder path this build does not recognise: [%s] - reading the last"
                            + " segment, which may not match a view id.", layoutFile.getAbsolutePath(), nodeValue);
                    encodedViewId = Strings.substringAfterLast(nodeValue, '.');
                }
                final String viewId = Path.decodeSegment(encodedViewId);
                result.add(viewId);
            }
        } catch (final Exception e) {
            //a file we cannot parse is not a layout, and restoring it would tear down the running one
            Err.process(e);
        }

        //We never replace the ContentPaneView
        result.remove(ContentPaneView.class.getSimpleName());
        return result;
    }

    /**
     * Rewrites {@code layoutFile} without every element that names one of {@code retired}: the
     * {@code <placeholder>} record AND the station/memory {@code <child key="single …">} (or {@code <entry id=…>})
     * node that re-anchors it - removing only the record would leave the tree node to be re-registered under the
     * {@code STORE} strategy and re-emitted on the next save. Answers the migrated temp file, or null when nothing
     * matched or the rewrite failed: a failed migration must never break a restore, it only forfeits it.
     */
    static File stripRetiredRecords(final File layoutFile, final Set<String> retired) {
        try {
            final DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
            final DocumentBuilder dBuilder = dbFactory.newDocumentBuilder();
            final Document doc = dBuilder.parse(layoutFile);
            doc.getDocumentElement().normalize();

            final NodeList all = doc.getElementsByTagName("*");
            final List<Node> doomed = new ArrayList<>();
            for (int i = 0; i < all.getLength(); i++) {
                final Node item = all.item(i);
                boolean remove = false;
                for (final String attribute : new String[] {"key", "id"}) {
                    if (item instanceof Element && ((Element) item).hasAttribute(attribute)) {
                        //attribute spellings differ by element: <child key="single pending:…"> carries the raw id while
                        //the <entry id="single pending\:…"> location map keeps the ESCAPED one (measured in the cell -
                        //matching only the raw form left the entry alive and the next save re-emitted the record). So
                        //decode the segment before testing it.
                        final String value = ((Element) item).getAttribute(attribute);
                        if (value.startsWith("single ")
                                && Path.decodeSegment(value.substring("single ".length()))
                                        .startsWith(RETIRED_PLACEHOLDER_PREFIX)) {
                            remove = true;
                        }
                    }
                }
                if (!remove && PLACEHOLDER_ELEMENT_NAME.equals(item.getNodeName())) {
                    final Node firstChild = item.getFirstChild();
                    if (firstChild != null) {
                        String nodeValue = firstChild.getNodeValue();
                        if (nodeValue.startsWith(SINGLE_PLACEHOLDER_PREFIX)) {
                            nodeValue = nodeValue.substring(SINGLE_PLACEHOLDER_PREFIX.length());
                            if (Path.decodeSegment(nodeValue).startsWith(RETIRED_PLACEHOLDER_PREFIX)) {
                                remove = true;
                            }
                        }
                    }
                }
                if (remove) {
                    doomed.add(item);
                }
            }
            if (doomed.isEmpty()) {
                return null;
            }
            for (final Node node : doomed) {
                final Node parent = node.getParentNode();
                if (parent != null) {
                    parent.removeChild(node);
                }
            }
            final File migrated = File.createTempFile("layout-retired-migration", ".xml");
            final Transformer transformer = TransformerFactory.newInstance().newTransformer();
            transformer.setOutputProperty("encoding", "UTF-8");
            transformer.transform(new DOMSource(doc), new StreamResult(migrated));
            return migrated;
        } catch (final Exception e) {
            LOG.warn("Migration of the retired placeholder spelling in [%s] failed ([%s]) - restoring the original"
                    + " document; the ghosts stay until a later attempt.", layoutFile.getAbsolutePath(), e);
            return null;
        }
    }

}
