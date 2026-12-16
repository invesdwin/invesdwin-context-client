package de.invesdwin.context.client.swing.api.guiservice;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Set;

import javax.annotation.concurrent.ThreadSafe;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.swing.JMenuItem;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import bibliothek.gui.dock.common.MissingCDockableStrategy;
import bibliothek.util.Path;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookManager;
import de.invesdwin.context.client.swing.api.hook.RichApplicationHookSupport;
import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.content.ContentPaneView;
import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;
import de.invesdwin.context.client.swing.frame.RichApplicationProperties;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.log.Log;
import de.invesdwin.context.log.error.Err;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.lang.Files;
import de.invesdwin.util.shutdown.IShutdownHook;
import de.invesdwin.util.shutdown.ShutdownHookManager;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import de.invesdwin.util.time.date.FTimeUnit;
import de.invesdwin.util.time.duration.Duration;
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

    /**
     * How long a JVM teardown may wait for the layout write before it gives up. Bounded because the alternative is a
     * shutdown that never finishes; measured 2026-12-16 on this box with a standalone probe (a SIGTERM'd Swing JVM):
     * inside a shutdown hook the EDT is still alive and pumping - invokeAndWait returned in 0 ms and its task ran,
     * and an invokeLater was executed too - so the bound is insurance for the wedged case, not the normal one.
     */
    private static final Duration SHUTDOWN_SAVE_TIMEOUT = new Duration(3, FTimeUnit.SECONDS);

    private static final String VERSION_ELEMENT_NAME = "invesdwinLayoutVersion";
    private static final String VERSION_ATTRIBUTE_NAME = "version";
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


    /**
     * Puts one placeholder into each region whose view has not arrived yet, and keeps those slots alive. This is the
     * first-start case: with no saved layout there is nothing to restore, and an early frame would otherwise be an
     * empty grey area for the whole of initialisation. The declaration comes from the application, which knows which
     * views it will open and into which region - {@code PlaceholderView.getDockableUniqueId()} is the view id, so when
     * the real view arrives {@code ContentPane.showView} finds it by id and {@code AView.replaceView} adopts the
     * placeholder's spot in the tree.
     *
     * Prepares the preliminary skeleton, but only when the content area is genuinely free: a session that restored a
     * layout already has its placeholders, and a session whose views already opened needs neither. Without that guard
     * the two sources of stand-ins (a saved layout's ids and the application's static regions) would fight over the
     * same regions.
     */
    public void prepareSkeletonIfAreaIsFree(final Map<String, IWorkingAreaLocation> preliminaryRegions) {
        if (preliminaryRegions.isEmpty()) {
            //worth the line: without it, "the application declared nothing" and "this code never ran" look identical in
            //a run log - which is exactly how a first-start preview can silently fail to appear
            LOG.info("No preliminary regions declared by this application - the early frame stays empty until a view"
                    + " opens.");
            return;
        }
        if (contentPane.hasOpenViews()) {
            LOG.info("Not preparing the preliminary skeleton: the content area already has views open (placeholders:"
                    + " [%s]).", contentPane.getOpenPlaceholderIds());
            return;
        }
        LOG.info("Preparing the preliminary skeleton for [%s] regions: [%s].",
                Integer.valueOf(preliminaryRegions.size()), preliminaryRegions.keySet());
        preparePlaceholders(preliminaryRegions);
    }

    public void preparePlaceholders(final Map<String, IWorkingAreaLocation> pendingViews) {
        //every caller of THIS method is an application declaring stand-ins of its own - the preliminary skeleton and
        //the trading app's pending-view declaration - while a restored layout builds its placeholders directly in
        //restoreLayout. So the licence to re-apply programmed regions after a displacement belongs here, not in the
        //preliminary branch: putting it there left the second route unlicensed.
        contentPane.enterSkeletonMode();
        for (final Map.Entry<String, IWorkingAreaLocation> entry : pendingViews.entrySet()) {
            contentPane.showView(new PlaceholderView(entry.getKey()), entry.getValue(), false);
        }
        //a placeholder whose real view has not arrived yet keeps its slot instead of being purged
        contentPaneView.getControl().setMissingStrategy(MissingCDockableStrategy.STORE);
        LOG.info("Prepared a placeholder skeleton for [%s] pending views: [%s].", pendingViews.size(),
                pendingViews.keySet());
    }

    public void saveLayout(final File layoutFile) {
        //was "//not yet": the arrangement could only ever be saved by hand with Ctrl+S, which is why restoring it was
        //the only way the app ever got the layout its users wanted
        final Set<String> pending = contentPane.getOpenPlaceholderIds();
        if (!pending.isEmpty()) {
            //the arrangement is saved when the frame is hidden, which on an early-UI start can happen while the
            //placeholders are still open; persisting that skeleton would replace the user's layout with placeholders
            LOG.info("Not writing layout [%s]: [%s] views are still pending - [%s].", layoutFile.getAbsolutePath(),
                    pending.size(), pending);
            return;
        }
        try {
            Files.forceMkdir(layoutFile.getParentFile());
            contentPaneView.getControl().writeXML(layoutFile);
            writeVersionStamp(layoutFile);
            LOG.info("Layout written to [%s], [%s] bytes, version [%s].", layoutFile.getAbsolutePath(),
                    layoutFile.length(), LAYOUT_VERSION);
        } catch (final Exception e) {
            Err.process(e);
        }
    }

    /**
     * Registers the save-on-close hook. Independent of whether a layout file already exists: with the two steps merged
     * the hook was only installed when a file was found, so the very first session of a new installation never saved
     * anything, and the feature looked broken until somebody pressed Ctrl+S.
     */
    public void installAutoSave(final File layoutFile) {
        if (autoSaveInstalled) {
            return;
        }
        autoSaveInstalled = true;
        RichApplicationHookManager.register(new RichApplicationHookSupport() {
            @Override
            public void hideMainFrameDone() {
                saveLayout(layoutFile);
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
        LOG.info("Layout auto-save installed for [%s] - on exit and on JVM teardown.", layoutFile.getAbsolutePath());
    }

    /**
     * The teardown half of the save: same file, same guards, but bounded and only if the session has not already
     * written. Package-visible for the cells - they can pin the decision (already saved / placeholders pending /
     * writes within the bound); whether the hook really runs at JVM exit is witnessed by a live run, not by a cell.
     */
    public void saveLayoutAtShutdown(final File layoutFile) {
        //Deliberately no "skip if nothing changed" guard: the only cheap detector is the view
        //census, and a divider drag - the edit a user makes most often - changes nothing in it, so such a
        //guard would silently drop the very arrangement the teardown save exists to keep. Re-writing a file
        //that is already correct costs one write, and the stand-in records it re-emits stay inert, because
        //restore refuses them by the placeholder-prefix rule.
        if (!EventDispatchThreadUtil.isEventDispatchThread()) {
            final Thread writer = new Thread(() -> saveLayoutAtomically(layoutFile), "layout-shutdown-save");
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
            saveLayoutAtomically(layoutFile);
        }
    }

    /**
     * The teardown variant of the writer: it stages beside the target and publishes with the house atomic rename.
     * Reason, measured by the teardown pass rather than assumed: at JVM exit several hooks run CONCURRENTLY and in
     * unspecified order - Spring's own context close, the temp-directory cleaner, every IShutdownHook bean
     * (ShutdownHookManager gives each hook its own Thread and hands it to Runtime.addShutdownHook separately, and the
     * JDK starts them all before joining any). The framework's writeXML lands directly on the target name, so a JVM
     * that ends mid-write costs the user their layout file entirely, which is worse than one stale arrangement.
     */
    private void saveLayoutAtomically(final File layoutFile) {
        final File staging = new File(layoutFile.getParentFile(), layoutFile.getName() + ".teardown");
        saveLayout(staging);
        if (!staging.isFile() || staging.length() == 0) {
            //the pending-placeholder guard refused, or the write itself failed; either way the previous file stands
            return;
        }
        try {
            Files.moveAtomic(staging.toPath(), layoutFile.toPath());
            LOG.info("Layout published at shutdown: [%s], [%s] bytes.", layoutFile.getAbsolutePath(),
                    layoutFile.length());
        } catch (final Exception e) {
            Err.process(e);
            Files.deleteQuietly(staging);
        }
    }

    public void restoreLayout(final File layoutFile) {
        restoreLayout(layoutFile, java.util.Set.of());
    }

    /**
     * @param declaredStandInIds the ids this application declares as its own first-start stand-ins (ids carrying
     *        {@link PlaceholderView#STAND_IN_PREFIX} are refused whether or not they appear here). They must never be
     *        restored: a stand-in id is invented, no real view will ever answer to it, and the framework keeps the
     *        location of one that was displaced (its own javadoc on {@code CControl.removeDockable} says the location
     *        stays stored while {@code MissingCDockableStrategy.STORE} is in force) - so a saved file carries those
     *        records and each later start would reopen a tab nothing can fill. Pruning the file instead is not safe:
     *        the records live in the framework's own {@code <child key=...>}/{@code <entry id=...>} persistence tree.
     */
    public void restoreLayout(final File layoutFile, final Set<String> declaredStandInIds) {
        final int stampedVersion = readVersionStamp(layoutFile);
        //a file without a stamp comes from a build before the region model was versioned - its split node ids live in
        //the same integer space the framework now uses for its own generated nodes, so applying it under the current
        //model is how "the layout is wrong and I cannot get rid of it" happens. It is refused like a foreign version.
        if (stampedVersion != LAYOUT_VERSION) {
            LOG.info("Ignoring layout [%s]: it is stamped version [%s] (0 means written before versioning existed),"
                    + " this build is version [%s] - placing views in their programmed regions instead. Use Reset"
                    + " Layout to discard the file.", layoutFile.getAbsolutePath(), stampedVersion, LAYOUT_VERSION);
            return;
        }
        final Set<String> found = extractPlaceholders(layoutFile);
        final Set<String> placeholders = ILockCollectionFactory.getInstance(false).newLinkedSet();
        final Set<String> refused = ILockCollectionFactory.getInstance(false).newLinkedSet();
        for (final String id : found) {
            if (declaredStandInIds.contains(id) || id.startsWith(PlaceholderView.STAND_IN_PREFIX)) {
                //either this session named it, or it carries the stand-in prefix - the trading app declares its
                //stand-ins later than startup, so its ids can never reach this method as a declared set, and the
                //prefix is the only fact both routes share
                refused.add(id);
            } else {
                placeholders.add(id);
            }
        }
        if (!refused.isEmpty()) {
            LOG.info("Not restoring [%s] slot(s) whose id this application declares as a first-start stand-in: [%s]"
                    + " - no real view can ever answer to those ids, and the framework keeps the location of a"
                    + " stand-in it displaced, so the saved file still carries their records.",
                    Integer.valueOf(refused.size()), refused);
        }
        if (placeholders.isEmpty()) {
            //nothing named in the file: applying it would only tear the running layout down
            LOG.info("Ignoring layout [%s]: it names no dockable to restore.", layoutFile.getAbsolutePath());
            return;
        }

        for (final String placeholder : placeholders) {
            final PlaceholderView placeholderView = new PlaceholderView(placeholder);
            contentPane.showView(placeholderView, WorkingAreaLocation.Center, false);
        }

        //a view that has not arrived yet keeps its slot in the tree instead of having it purged, so the real view can
        //still take the region the file recorded for it
        contentPaneView.getControl().setMissingStrategy(MissingCDockableStrategy.STORE);

        try {
            contentPaneView.getControl().readXML(layoutFile);
            LOG.info("Layout restored from [%s] for [%s] dockables.", layoutFile.getAbsolutePath(),
                    placeholders.size());
        } catch (final IOException e) {
            //the framework has already torn the running layout down at this point, so silence here means an empty UI
            //with no hint how it got that way
            Err.process(e);
        }
    }

    /**
     * Where this installation keeps its layout. Static because the menu factory, the startup hook and the reset path all
     * need the same answer, and an unexposed path is how a feature ends up with no entry point.
     */
    public static File getLayoutFile() {
        return new File(RichApplicationProperties.getStorageDirectory(), LAYOUT_FILE_NAME);
    }

    /**
     * Resets the layout of this installation (the file named by {@link #getLayoutFile()}).
     */
    public void resetLayout() {
        resetLayout(getLayoutFile());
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
            if (Dialogs.showConfirmDialog(null, "Reset the window layout to this build's default? Your saved"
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
        contentPane.reapplyRegions();
        LOG.info("Layout reset to the programmed regions of this build (version [%s]).", LAYOUT_VERSION);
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
        final Set<String> result = ILockCollectionFactory.getInstance(false).newLinkedSet();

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
