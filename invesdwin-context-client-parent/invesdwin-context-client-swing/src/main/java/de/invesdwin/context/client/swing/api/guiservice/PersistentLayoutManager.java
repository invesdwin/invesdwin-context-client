package de.invesdwin.context.client.swing.api.guiservice;

import java.awt.Component;
import java.awt.Frame;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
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
import de.invesdwin.util.collections.Collections;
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
     * The layout model version this build writes. A file carrying another stamp is ignored rather than migrated: old
     * layout files are not compatible with the trimmed region model and are replaced by a fresh file after the views
     * open, while the programmed regions own the frame until then.
     */
    public static final int LAYOUT_VERSION = 1;

    /** The name any atomic publish stages under: the target file plus this, moved into place once complete. */
    public static final String STAGING_SUFFIX = ".staging";

    /**
     * How often the arrangement is checked without anyone asking. Measured 2026-12-16 with a two-arm child-JVM probe
     * against the house ShutdownHookManager: every hook does start at SIGTERM, and a daemon writer one spawns does
     * finish - but a hook that ENDS the process about a second into the teardown (which is what the live demo's
     * teardown does) kills that writer mid-write, and the file never lands. A save bound to teardown is therefore not
     * a guarantee, so the guarantee is this pass and the teardown hook stays an extra on top of it. Each interval
     * serializes one staged document; the target is rewritten and logged only when its completed bytes differ, so a
     * quiet session costs no publish churn. The gain is that a killed session is at most this old.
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
     * The short human title a real view displayed when the layout was saved. A restored placeholder reads it so it can
     * present the user-facing name immediately instead of a long technical dockable id; the framework ignores this
     * auxiliary root child just as it ignores {@code invesdwinLayoutVersion}, and the raw id stays in the tooltip.
     */
    private static final String TITLES_ELEMENT_NAME = "invesdwinViewTitles";
    private static final String TITLE_ELEMENT_NAME = "invesdwinViewTitle";
    private static final String TITLE_ID_ATTRIBUTE_NAME = "id";
    private static final String TITLE_TEXT_ATTRIBUTE_NAME = "title";
    /**
     * The framework path a single dockable's placeholder element carries (CPlaceholderStrategy writes
     * dock.single.&lt;encoded id&gt;).
     */
    private static final String SINGLE_PLACEHOLDER_PREFIX = "dock.single.";
    private static final String PLACEHOLDER_ELEMENT_NAME = "placeholder";

    private static final Log LOG = new Log(PersistentLayoutManager.class);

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

    /** Whether the most recent one-file write emitted the "Layout written" log; staged passes suppress it. */
    private volatile boolean lastSaveLogged;

    /**
     * Notified after a layout has been applied to the running session - at startup or from a named apply alike. The
     * library cannot know which views an application is able to open, and an application whose view listeners have
     * already registered gets no second ask from anywhere else: their open is parked behind the first bar or tick, and
     * a restore produces neither. So the pass that fills restored slots is invited here.
     */
    private final List<Runnable> layoutAppliedListeners = new ArrayList<>();

    /** The layout this session last saved or applied under a name; the submenu marks it. */
    private volatile String currentNamedLayout;

    public String getLastWriteThreadName() {
        return lastWriteThreadName;
    }

    public boolean wasLastSaveLogged() {
        return lastSaveLogged;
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



    public boolean saveLayout(final File layoutFile) {
        return saveLayout(layoutFile, true);
    }

    /**
     * The writer body with the result log gated for internal staged attempts: an unchanged autosave must neither
     * publish the target nor emit the old every-interval "Layout written" line. Explicit one-file saves keep the log.
     */
    private boolean saveLayout(final File layoutFile, final boolean logWritten) {
        lastSaveLogged = false;
        if (layoutFile == null) {
            LOG.warn("Refusing to save a layout with no target file - a null here means the storage directory could "
                    + "not be resolved, and a relative path would put the arrangement where nothing reads it.");
            return false;
        }
        try {
            Files.forceMkdir(layoutFile.getParentFile());
            //The docking tree belongs to the EDT, and the periodic pass reaches a save from a pool thread, so the
            //framework call hops instead of assuming the caller's thread. On the EDT this is a direct call.
            final IOException[] writeError = new IOException[1];
            final Map<String, String> viewTitles = ILockCollectionFactory.getInstance(true).newLinkedMap();
            EventDispatchThreadUtil.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    try {
                        contentPaneView.getControl().writeXML(layoutFile);
                        //A restore shows the file's placeholders before the real views exist; carrying the open views'
                        //short titles beside the tree is what lets the placeholder look like the view that will arrive.
                        viewTitles.putAll(contentPane.visibleViewTitles());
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
            writeViewTitles(layoutFile, viewTitles);
            if (logWritten) {
                LOG.info("Layout written to [%s], [%s] bytes, version [%s].", layoutFile.getAbsolutePath(),
                        layoutFile.length(), LAYOUT_VERSION);
                lastSaveLogged = true;
            }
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
     * The teardown half of the save: same file, bounded and only if the session has not already written.
     * Package-visible for the cells - they can pin the decision (already saved / writes within the bound); whether
     * the hook really runs at JVM exit is witnessed by a live run, not by a cell.
     */
    public void saveLayoutAtShutdown(final File layoutFile) {
        //Teardown logging is best effort (log4j2 may close its appenders while hooks are still running), but the house
        //log is still the only place that can separate "the hook never ran" from "the hook ran and refused", so the
        //attempt is announced up front; the layout file itself is the real witness.
        LOG.info("Layout teardown save requested for [%s].", layoutFile.getAbsolutePath());
        //The staged serialization is compared byte-for-byte with the published file, so a divider drag (which the
        //view census would not see) is still captured, while a session with an unchanged arrangement skips the target
        //move and publish log. The placeholder records the framework re-emits remain the file's own slots.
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
     * Whether the completed staged document carries exactly the published file's content, using the same
     * read-and-compare semantics as {@link Files#writeStringToFileIfDifferent(File, String)} but without writing the
     * target directly: the atomic staging move stays in charge of the target. A missing/unreadable target counts as
     * different so the first publish or a repair still lands; equal length alone is never enough.
     */
    public static boolean isPublishedLayoutUnchanged(final File layoutFile, final File stagedLayoutFile) {
        if (layoutFile == null || stagedLayoutFile == null || !layoutFile.isFile()
                || !stagedLayoutFile.isFile()) {
            return false;
        }
        if (layoutFile.length() != stagedLayoutFile.length()) {
            return false;
        }
        try {
            return Files.readFileToString(layoutFile, Charset.defaultCharset())
                    .equals(Files.readFileToString(stagedLayoutFile, Charset.defaultCharset()));
        } catch (final IOException e) {
            //unreadable published bytes count as changed, matching the helper's conservative behaviour
            return false;
        }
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
            written = saveLayout(staging, false);
            if (!written || !staging.isFile() || staging.length() == 0) {
                //the write failed part-way; the previous file stands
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
            if (!isPublishedLayoutUnchanged(layoutFile, staging)) {
                //the first publish and every real change land atomically; byte-identical passes leave the target
                //mtime/content untouched and emit no publish log
                Files.moveAtomic(staging.toPath(), layoutFile.toPath());
                LOG.info("Layout published for [%s]: [%s], [%s] bytes, version [%s], by thread [%s].", origin,
                        layoutFile.getAbsolutePath(), layoutFile.length(), LAYOUT_VERSION, lastWriteThreadName);
            }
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
     * Loads the saved arrangement: closes every pre-existing view and placeholder first, puts one placeholder per id
     * the file names, and reads the file over them. A view whose id the file recorded adopts its placeholder by id;
     * a view that was already open is replaced by the file's own slot, never kept beside it.
     */
    public boolean restoreLayout(final File layoutFile) {
        final Set<String> placeholders = planRestore(layoutFile);
        if (placeholders == null) {
            return false;
        }
        //a saved arrangement becomes the user's layout below: from here on region arrivals must not re-compose the
        //programmed tree over it. The placeholders shown below are created at Centre, so composing them would group
        //the saved slots as centre tabs; the flag also covers any region view arriving before readXML has installed
        //the saved tree.
        contentPaneView.setProgrammedRegionLayout(false);
        boolean restored = false;
        try {
            //the layout brings its own slots: close what stood before so no pre-existing view or placeholder survives
            //the load beside or instead of the file's own slots
            contentPane.resetForLayoutReload();
            showRestorePlaceholders(placeholders, extractViewTitles(layoutFile));
            //a view that has not arrived yet keeps its slot in the tree instead of having it purged, so the real view can
            //still take the region the file recorded for it
            contentPaneView.getControl().setMissingStrategy(MissingCDockableStrategy.STORE);
            contentPaneView.getControl().readXML(layoutFile);
            //the saved arrangement is installed: from here on the file owns the layout, never the programmed composer
            restored = true;
            completeRestore(layoutFile, placeholders);
            return true;
        } catch (final IOException e) {
            //the framework has already torn the running layout down at this point, so silence here means an empty UI
            //with no hint how it got that way
            Err.process(e);
            return false;
        } finally {
            if (!restored) {
                dropFailedRestorePlaceholders(placeholders);
            }
        }
    }

    private void showRestorePlaceholders(final Set<String> placeholders, final Map<String, String> viewTitles) {
        for (final String placeholder : placeholders) {
            final PlaceholderView placeholderView = new PlaceholderView(placeholder, viewTitles.get(placeholder));
            contentPane.showView(placeholderView, WorkingAreaLocation.Center, false);
        }
    }

    private void completeRestore(final File layoutFile, final Set<String> placeholders) {
        LOG.info("Layout restored from [%s]: [%s] slot(s) named by the file; pre-existing views and placeholders were"
                + " closed and each slot was put in as a placeholder first.", layoutFile.getAbsolutePath(),
                Integer.valueOf(placeholders.size()));
        notifyLayoutApplied();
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
     * Reads and validates the file part of restoreLayout: the version stamp and the placeholder ids the file names.
     */
    private static Set<String> planRestore(final File layoutFile) {
        final int stampedVersion = readVersionStamp(layoutFile);
        //a file stamped by an older model is ignored rather than migrated: old layouts are not compatible with the
        //trimmed region model, and the programmed regions own the frame until a fresh file is written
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
        return placeholders;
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
     * Saves what is on screen under a name. An explicit verb has to answer to the user rather than to the log: a
     * refusal that only writes a line is how "I saved it and it did not stick" ends up blamed on the menu.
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
     * Drops the saved arrangement and puts every visible view back into the region it asked for. The saved file is
     * removed rather than ignored, so the next start does not restore what was just discarded; the working area
     * composes with the RATIO defaults instead of re-applying against the split nodes the discarded arrangement left.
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
        //a default layout has no saved slots: drop the placeholders a restored file put in, while the real views that
        //are open stay and are composed back into their programmed regions
        final int dropped = contentPane.removeOpenPlaceholders();
        if (dropped > 0) {
            LOG.info("Dropped [%s] restored placeholder(s) before composing the default regions.",
                    Integer.valueOf(dropped));
        }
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
     * Writes the open views' short human titles beside the framework tree: one
     * {@code <invesdwinViewTitle id="..." title="..."/>} per view under {@code <invesdwinViewTitles>}. The auxiliary
     * root child is ignored by DockingFrames just like the version stamp, and a restore reads it back so placeholders
     * show a short human name rather than the raw composite id. Entries are sorted by id so repeated saves of the same
     * screen produce stable metadata.
     */
    private static void writeViewTitles(final File layoutFile, final Map<String, String> viewTitles) {
        if (layoutFile == null || viewTitles == null || viewTitles.isEmpty()) {
            return;
        }
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            final DocumentBuilder builder = factory.newDocumentBuilder();
            final Document doc = builder.parse(layoutFile);
            doc.getDocumentElement().normalize();
            final NodeList existingContainers = doc.getElementsByTagName(TITLES_ELEMENT_NAME);
            for (int i = existingContainers.getLength() - 1; i >= 0; i--) {
                existingContainers.item(i).getParentNode().removeChild(existingContainers.item(i));
            }
            final NodeList existingTitles = doc.getElementsByTagName(TITLE_ELEMENT_NAME);
            for (int i = existingTitles.getLength() - 1; i >= 0; i--) {
                existingTitles.item(i).getParentNode().removeChild(existingTitles.item(i));
            }
            final Element container = doc.createElement(TITLES_ELEMENT_NAME);
            final List<String> ids = new ArrayList<>(viewTitles.keySet());
            Collections.sort(ids);
            for (int elementIndex = 0; elementIndex < ids.size(); elementIndex++) {
                final String id = ids.get(elementIndex);
                final String title = viewTitles.get(id);
                if (id == null || title == null || title.isEmpty()) {
                    continue;
                }
                final Element titleElement = doc.createElement(TITLE_ELEMENT_NAME);
                titleElement.setAttribute(TITLE_ID_ATTRIBUTE_NAME, id);
                titleElement.setAttribute(TITLE_TEXT_ATTRIBUTE_NAME, title);
                container.appendChild(titleElement);
            }
            if (container.hasChildNodes()) {
                doc.getDocumentElement().appendChild(container);
            }
            TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc),
                    new StreamResult(layoutFile));
        } catch (final Exception e) {
            Err.process(e);
        }
    }

    /**
     * Reads back the short human titles written by {@link #writeViewTitles}. A file without the auxiliary metadata (a
     * hand-written test or a manually edited fixture) answers an empty map, and each placeholder falls back to the
     * deterministic short name derived from its raw id. Public because the cells pin that saved metadata crosses the
     * save and restore seam.
     */
    public static Map<String, String> extractViewTitles(final File layoutFile) {
        final Map<String, String> result = ILockCollectionFactory.getInstance(true).newLinkedMap();
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            final DocumentBuilder builder = factory.newDocumentBuilder();
            final Document doc = builder.parse(layoutFile);
            doc.getDocumentElement().normalize();
            final NodeList nodes = doc.getElementsByTagName(TITLE_ELEMENT_NAME);
            for (int i = 0; i < nodes.getLength(); i++) {
                final Node node = nodes.item(i);
                if (!(node instanceof Element)) {
                    continue;
                }
                final Element titleElement = (Element) node;
                final String id = titleElement.getAttribute(TITLE_ID_ATTRIBUTE_NAME);
                final String title = titleElement.getAttribute(TITLE_TEXT_ATTRIBUTE_NAME);
                if (!id.isEmpty() && !title.isEmpty()) {
                    result.put(id, title);
                }
            }
        } catch (final Exception e) {
            return result;
        }
        return result;
    }

    /**
     * The dockable ids a layout file names. Package-visible for the cells: the id extraction has an escaping trap
     * (dots inside an id are encoded as {@code \.}), and that is only pinnable at this seam.
     */
    static Set<String> extractPlaceholders(final File layoutFile) {
        //The set stays local to the restore/validation path; the thread-safe factory keeps the parser side-effect free
        //for any caller that reads it from another thread (measured review panel 18:0x).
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

}
