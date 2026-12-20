package de.invesdwin.context.client.swing.frame.content;

import java.awt.GridLayout;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.Map;

import javax.annotation.concurrent.NotThreadSafe;
import javax.swing.JFrame;
import javax.swing.JPanel;

import bibliothek.gui.Dockable;
import bibliothek.gui.dock.common.CContentArea;
import bibliothek.gui.dock.common.CControl;
import bibliothek.gui.dock.common.CGrid;
import bibliothek.gui.dock.common.CWorkingArea;
import bibliothek.gui.dock.common.intern.CDockable;
import bibliothek.gui.dock.common.intern.CommonDockable;
import bibliothek.gui.dock.common.mode.ExtendedMode;
import bibliothek.gui.dock.control.focus.DefaultFocusRequest;
import bibliothek.gui.dock.event.DockableFocusEvent;
import bibliothek.gui.dock.event.DockableFocusListener;
import de.invesdwin.aspects.annotation.EventDispatchThread;
import de.invesdwin.aspects.annotation.EventDispatchThread.InvocationType;
import de.invesdwin.context.client.swing.api.IRichApplication;
import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.guiservice.PersistentLayoutManager;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.context.client.swing.api.view.IDockable;
import de.invesdwin.context.client.swing.frame.app.DelegateRichApplication;
import de.invesdwin.context.client.swing.util.Views;
import de.invesdwin.context.log.error.Err;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import de.invesdwin.util.swing.listener.KeyListenerSupport;
import de.invesdwin.util.swing.listener.MouseListenerSupport;
import de.invesdwin.util.time.Instant;
import de.invesdwin.util.time.date.FDate;
import de.invesdwin.util.time.date.FDates;
import de.invesdwin.util.time.date.millis.FDateMillis;
import de.invesdwin.util.time.date.millis.FDateNanos;
import jakarta.inject.Inject;

@NotThreadSafe
public class ContentPaneView extends AView<ContentPaneView, JPanel> {

    @Inject
    private IRichApplication richApplication;

    private CControl control;
    private CWorkingArea workingArea;
    /**
     * Whether the programmed region contract still owns the working area's arrangement. A start without a restored
     * layout composes it on every region-addressed view arrival (see {@link WorkingAreaRegionLayout}); once a saved
     * arrangement is restored, that layout is the user's and arrivals must not flatten it back to the programmed ratios.
     */
    private volatile boolean programmedRegionLayout = true;
    private CContentArea contentArea;
    private long lastMouseClickTimeMillis = FDates.MIN_DATE.millisValue();
    @SuppressWarnings("deprecation")
    private long lastMouseClickInstant = Instant.DUMMY.nanosValue();

    @Override
    protected JPanel initComponent() {
        final DelegateRichApplication app = DelegateRichApplication.getInstance();
        final JFrame frame = app.getMainFrame();
        this.control = new CControl(frame);
        control.addGlobalKeyListener(new KeyListenerSupport() {
            //only activate once when both pressed and released happened on this window
            private boolean pressed;

            @Override
            public void keyReleased(final KeyEvent e) {
                if (pressed && e.isControlDown() && e.getKeyCode() == KeyEvent.VK_W) {
                    EventDispatchThreadUtil.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            final CDockable focused = control.getFocusedCDockable();
                            final ContentPane contentPane = GuiService.get().getContentPane();
                            if (focused != null && focused.isCloseable() && contentPane.containsDockable(focused)) {
                                focused.setVisible(false); //use default close operation
                            }
                        }
                    });
                }
                pressed = false;
            }

            @Override
            public void keyPressed(final KeyEvent e) {
                if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_W) {
                    pressed = true;
                }

                if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_S) {
                    handSaveLayout();
                }
            }
        });
        final CGrid grid = new CGrid(control);
        this.workingArea = control.createWorkingArea(ContentPaneView.class.getSimpleName());
        grid.add(1, 1, 1, 1, workingArea);
        this.contentArea = control.getContentArea();
        contentArea.deploy(grid);
        control.getController().setTheme(new CustomTheme());

        final JPanel panel = new JPanel();
        panel.setLayout(new GridLayout());
        panel.add(contentArea);

        control.getController().getFocusController().addDockableFocusListener(new DockableFocusListener() {
            private int prevDockableHashCode = Integer.MIN_VALUE;

            @Override
            public void dockableFocused(final DockableFocusEvent paramDockableFocusEvent) {
                final Dockable newDockable = paramDockableFocusEvent.getNewFocusOwner();
                if (newDockable == null) {
                    return;
                }
                final int newDockableHashCode = newDockable.hashCode();
                if (prevDockableHashCode != newDockableHashCode) {
                    //invoke later so that the componend is really focused
                    EventDispatchThreadUtil.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            final AView<?, ?> view = Views.getViewAt(newDockable);
                            Views.triggerOnShowing(view);
                        }
                    });
                    prevDockableHashCode = newDockableHashCode;
                }
            }
        });

        control.getController().getGlobalMouseDispatcher().addMouseListener(new MouseListenerSupport() {
            @Override
            public void mouseReleased(final MouseEvent e) {
                lastMouseClickTimeMillis = FDateMillis.nowMillis();
                lastMouseClickInstant = FDateNanos.elapsedNanos();
            }
        });

        return panel;
    }

    @Override
    protected void onOpen() {
        ContentPaneKeyEventDispatcher.INSTANCE.register();
    }

    @Override
    protected void onClose() {
        ContentPaneKeyEventDispatcher.INSTANCE.unregister();
    }

    public CDockable getFocusedDockable() {
        return control.getFocusedCDockable();
    }

    public IDockable addView(final AView<?, ?> view, final IWorkingAreaLocation location) {
        if (control == null) {
            Assertions.checkNotNull(getComponent());
        }
        final String uniqueId = newUniqueId(view);
        String title = view.getTitle();
        if (title == null) {
            title = uniqueId;
        }
        final ContentPaneDockable dockable = new ContentPaneDockable(uniqueId, view.getIcon(), title,
                view.getComponent(), location);
        dockable.setTitleToolTip(view.getDescription());
        //capture BEFORE the raw framework ask below can touch the canonical tree: dividers a user moved survive the
        //arrival, and a raw interim arrangement can never pollute them (see WorkingAreaRegionLayout.captureDividers)
        final Map<Long, Double> preservedDividers;
        if (programmedRegionLayout && location instanceof IReusingWorkingAreaLocation) {
            preservedDividers = WorkingAreaRegionLayout.captureDividers(workingArea);
        } else {
            preservedDividers = null;
        }
        workingArea.add(dockable);
        setLocation(dockable, location);
        dockable.setVisible(true);
        if (preservedDividers != null) {
            WorkingAreaRegionLayout.compose(workingArea, preservedDividers);
        }
        return dockable;
    }

    private String newUniqueId(final AView<?, ?> view) {
        if (richApplication.isSaveRestorePersistentLayout()) {
            final String id = view.getId();
            Assertions.checkNotBlank(id,
                    "View [%s] should define an explicit id when %s.isSaveRestorePersistentLayout() is true",
                    view.getClass().getSimpleName(), richApplication.getClass().getSimpleName());
            return id;
        } else {
            return DockableIdGenerator.newId(view);
        }
    }

    private void setLocation(final ContentPaneDockable dockable, final IWorkingAreaLocation location) {
        if (location == null) {
            dockable.setLocationsAsideFocused();
        } else {
            location.setLocation(dockable, workingArea);
        }
    }

    public boolean removeView(final AView<?, ?> view) {
        if (control == null) {
            return false;
        }
        final boolean removed = control.removeDockable((ContentPaneDockable) view.getDockable());
        if (removed) {
            updateFocusViaHistory();
        }
        return removed;
    }

    private void updateFocusViaHistory() {
        if (control == null) {
            return;
        }
        final Dockable[] history = control.getController().getFocusHistory().getHistory();
        for (int i = history.length - 1; i >= 0; i--) {
            final Dockable next = history[i];
            if (next instanceof CommonDockable) {
                final CDockable cdockable = ((CommonDockable) next).getDockable();
                if (cdockable.getExtendedMode() != ExtendedMode.MINIMIZED) {
                    control.getController()
                            .setFocusedDockable(
                                    new DefaultFocusRequest(cdockable.intern(), cdockable.getFocusComponent(), true));
                    break;
                }
            }
        }
    }

    public boolean containsView(final AView<?, ?> view) {
        if (control == null) {
            return false;
        }
        return control.getSingleDockable(view.getDockableUniqueId()) != null;
    }

    public CControl getControl() {
        return control;
    }

    /**
     * Whether arrivals of region-addressed views re-compose the working area's canonical layout. Projects the flag
     * {@code PersistentLayoutManager} flips: a restored arrangement is the user's and must never be flattened back to
     * the programmed ratios, while a start without one (and Reset Layout) is composed by the regions.
     */
    public void setProgrammedRegionLayout(final boolean programmedRegionLayout) {
        this.programmedRegionLayout = programmedRegionLayout;
    }

    public boolean isProgrammedRegionLayout() {
        return programmedRegionLayout;
    }

    public CContentArea getContentArea() {
        return contentArea;
    }

    public CWorkingArea getWorkingArea() {
        return workingArea;
    }

    /**
     * Ctrl+S. Extracted from the key dispatcher so the choice of writer is reachable from a cell - the dispatcher is an
     * anonymous listener only the framework calls, so without this seam nothing pins which writer a hand save uses.
     * <p>
     * It goes through the manager's one writer shape, exactly like the auto-save and the periodic pass do:
     * that is the one writer that refuses to persist a skeleton while placeholders are still open and that leaves a log
     * line either way. The version this replaces wrote the file itself and swallowed the failure in an empty catch, so
     * "nothing happened" was indistinguishable from "saved" and a hand save during the early UI could persist the
     * placeholders over the user's arrangement.
     */
    public void handSaveLayout() {
        final PersistentLayoutManager layoutManager = GuiService.get().getPersistentLayoutManager();
        if (layoutManager != null) {
            //Deliberately no dialog here, unlike the menu verbs: Ctrl+S is reachable from a key handler that the
            //module's own cells drive, and a modal refusal turned the suite fork into a hang (measured 2026-12-16).
            //The publish path already logs the refusal and its reason, which is what a hand save answers with.
            layoutManager.saveLayoutAtomically(PersistentLayoutManager.getLayoutFile(), "the hand save (Ctrl+S)");
        } else {
            Err.process(new IllegalStateException("Ctrl+S: this application has no PersistentLayoutManager - the"
                    + " hand save has nowhere to write"));
        }
    }

    /**
     * Returns the working area to an empty skeleton: every split node an earlier arrangement created is dropped, while
     * the dockables themselves stay registered with the control.
     * <p>
     * Without this, a reset re-places the views into the tree the previous arrangement left behind, and the framework
     * composes the new asks against those leftovers. Measured on this box at a 1600x900 frame: centre, east and south
     * asked on a fresh tree come out 1104x573, 468x573 and 1582x228 - the BorderLayout-like arrangement the regions
     * promise - while the same three asks after the first three views were only closed produce three full-width rows
     * (1582x401, 1582x270, 1582x98), because the new centre ask wrapped a fresh node around the leftover subtree at the
     * top of the tree. That is the mechanism behind "the layout only works with tweaks in the order the UIs open".
     * <p>
     * {@code deploy} with an empty grid is the primitive: it replaces the station's tree. Deliberately not
     * {@code CControl.removeStation} (which unregisters the dockables, so the next setVisible fails with "This CDockable
     * does not know its CControl") and deliberately not an empty perspective (which leaves every view at 0x0).
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public void clearRegions() {
        workingArea.deploy(new CGrid(control));
    }

    public FDate getLastMouseClickTimeMillis() {
        return new FDate(lastMouseClickTimeMillis);
    }

    public Instant getLastMouseClickInstant() {
        return new Instant(lastMouseClickInstant);
    }

    public boolean isControlDown() {
        return ContentPaneKeyEventDispatcher.INSTANCE.isControlDown();
    }

    public boolean isShiftDown() {
        return ContentPaneKeyEventDispatcher.INSTANCE.isShiftDown();
    }

    public boolean isAltDown() {
        return ContentPaneKeyEventDispatcher.INSTANCE.isAltDown();
    }

    public boolean isAltGraphDown() {
        return ContentPaneKeyEventDispatcher.INSTANCE.isAltGraphDown();
    }

    public boolean isMetaDown() {
        return ContentPaneKeyEventDispatcher.INSTANCE.isMetaDown();
    }

    public boolean isModifierDown() {
        return ContentPaneKeyEventDispatcher.INSTANCE.isModifierDown();
    }

}
