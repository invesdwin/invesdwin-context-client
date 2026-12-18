package de.invesdwin.context.client.swing.api.view;

import java.util.concurrent.Callable;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;
import javax.swing.Icon;
import javax.swing.JComponent;

import de.invesdwin.context.client.swing.api.binding.BindingGroup;
import de.invesdwin.context.client.swing.api.binding.GeneratedBindingGroup;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.view.listener.BroadcastingViewListener;
import de.invesdwin.context.client.swing.api.view.listener.IViewListener;
import de.invesdwin.context.client.swing.util.AViewVisitor;
import de.invesdwin.context.client.swing.util.ComponentStandardizer;
import de.invesdwin.norva.beanpath.annotation.Hidden;
import de.invesdwin.norva.beanpath.impl.clazz.BeanClassContext;
import de.invesdwin.norva.beanpath.spi.element.IBeanPathElement;
import de.invesdwin.norva.beanpath.spi.element.RootBeanPathElement;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.collections.fast.IFastIterable;
import de.invesdwin.util.lang.Objects;
import de.invesdwin.util.swing.EventDispatchThreadUtil;

@ThreadSafe
public abstract class AView<M extends AModel, C extends JComponent> extends AModel {

    public static final String CLIENTPROP_VIEW_INSTANCE = "VIEW_INSTANCE";
    public static final String KEY_VIEW_DESCRIPTION = "View.description";
    public static final String KEY_VIEW_ICON = "View.icon";
    public static final String KEY_VIEW_TITLE = "View.title";

    private final Object modelLock = new Object();
    @GuardedBy("modelLock")
    private M model;
    private final Object componentLock = new Object();
    @GuardedBy("componentLock")
    private C component;
    @GuardedBy("componentLock")
    private BindingGroup bindingGroup;
    private final Object dockableLock = new Object();
    @GuardedBy("dockableLock")
    private IDockable dockable;
    @GuardedBy("dockableLock")
    private BroadcastingViewListener broadcastingViewListener;
    @GuardedBy("this")
    private boolean open;

    @SuppressWarnings("unchecked")
    public AView() {
        this.model = (M) this;
    }

    public AView(final M model) {
        this.model = model;
    }

    /**
     * When this id is defined, the dockable will use it as DockableUniqueId to allow saving and restoring the layout
     * for this view. Otherwise a unique id is generated which does not allow this feature to be used.
     */
    @Hidden(skip = true)
    public String getId() {
        return null;
    }

    /**
     * The application-level name a space was reserved for this view under. A placeholder is declared as
     * {@code PlaceholderView.placeholderId(<this key>)}, so a view that announces its key here closes the space reserved
     * for it and takes that region - instead of arriving as an unrelated dockable and wiping every placeholder in the
     * region, including the ones waiting for other views.
     * <p>
     * It does NOT change this view's dockable id: the arriving view keeps {@link #getId()}, because the id is what the
     * saved layout records and a placeholder id would be refused as a ghost on the next start.
     * <p>
     * The default is {@link #getId()}: a view whose id already equals the reserved name needs nothing new, and a view
     * that carries no such name keeps today's behaviour rather than silently matching something never declared.
     * Implementations return the name as the declaring application spells it - the model's {@code @Title}, the view's
     * own id constant - never a derived composite.
     * <p>
     * Key, not id: the prefixed form is {@code PlaceholderView.placeholderId(key)} and is what the frame and the layout
     * file address. This method returns the bare name, and this view's own {@code getId()} stays a different thing.
     */
    @Hidden(skip = true)
    public String getPlaceholderKey() {
        return getId();
    }

    @Hidden(skip = true)
    public String getDockableUniqueId() {
        synchronized (dockableLock) {
            if (dockable != null) {
                return dockable.getUniqueId();
            } else {
                return null;
            }
        }
    }

    @Hidden(skip = true)
    public M getModel() {
        synchronized (modelLock) {
            return model;
        }
    }

    /**
     * WARNING: consider using replaceModel instead as a safer way to replace the model.
     */
    @Deprecated
    @Hidden(skip = true)
    public void setModel(final M model) {
        synchronized (modelLock) {
            this.model = model;
        }
    }

    @Hidden(skip = true)
    public C getComponent() {
        if (component == null) {
            synchronized (componentLock) {
                if (component == null) {
                    try {
                        component = EventDispatchThreadUtil.invokeAndWait(new Callable<C>() {
                            @Override
                            public C call() throws Exception {
                                final C component = initComponent();
                                new ComponentStandardizer().visitAll(component);
                                getResourceMap().injectComponents(component);
                                component.putClientProperty(CLIENTPROP_VIEW_INSTANCE, AView.this);
                                return component;
                            }
                        });
                    } catch (final InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                    if (getModel() != null) {
                        bindingGroup = initBindingGroup(component);
                    }
                }
            }
        }
        return component;
    }

    @Hidden(skip = true)
    protected abstract C initComponent();

    @Hidden(skip = true)
    protected BindingGroup initBindingGroup(final C component) {
        return new GeneratedBindingGroup(this, component).bind();
    }

    @Hidden(skip = true)
    public BindingGroup getBindingGroup() {
        if (component == null) {
            synchronized (componentLock) {
                if (component == null) {
                    Assertions.checkNotNull(getComponent());
                }
            }
        }
        return bindingGroup;
    }

    @Hidden(skip = true)
    public String getTitle() {
        //try norva title element if available
        String visibleName = null;
        final BindingGroup bindingGroup = getBindingGroup();
        if (bindingGroup != null) {
            final BeanClassContext modelContext = bindingGroup.getModelContext();
            if (modelContext != null) {
                final IBeanPathElement rootElement = modelContext.getElementRegistry()
                        .getElement(RootBeanPathElement.ROOT_BEAN_PATH);
                final String title = rootElement.getTitleFromRoot(bindingGroup.getModel());
                if (!Objects.equals(title, rootElement.getVisibleName())) {
                    return bindingGroup.i18n(title);
                } else {
                    visibleName = title;
                }
            }
        }

        //fallback to static title from properties file
        final String classname = getClass().getSimpleName();
        final String title = GuiService.i18n(this, KEY_VIEW_TITLE, classname);
        if (Objects.equals(title, classname)) {
            return visibleName;
        } else {
            return title;
        }
    }

    @Hidden(skip = true)
    public Icon getIcon() {
        return getResourceMap().getIcon(KEY_VIEW_ICON);
    }

    /**
     * The ToolTipText.
     */
    @Hidden(skip = true)
    public String getDescription() {
        return getResourceMap().getString(KEY_VIEW_DESCRIPTION);
    }

    @Hidden(skip = true)
    public IDockable getDockable() {
        synchronized (dockableLock) {
            return dockable;
        }
    }

    /**
     * This method may only be called by the ContentPane class.
     */
    @Hidden(skip = true)
    public void setDockable(final IDockable dockable) {
        synchronized (dockableLock) {
            if (this.dockable == null) {
                Assertions.assertThat(dockable.getComponent()).isSameAs(getComponent());
                this.dockable = dockable;
                dockable.setView(this);
                new AViewVisitor() {
                    @Override
                    protected void visit(final AView<?, ?> view) {
                        view.triggerOnOpen();
                    }
                }.visitAll(getComponent());
            } else {
                Assertions.assertThat(dockable).as("A View instance can only be made visible once.").isNull();
                this.dockable.setView(null);
                this.dockable = null;
                new AViewVisitor() {

                    @Override
                    protected void visit(final AView<?, ?> view) {
                        view.triggerOnClose();
                    }

                }.visitAll(getComponent());
            }
        }
    }

    /**
     * Returns true if the existing view can be replaced by this view. If this view should instead be added as another
     * instance, just return false here. The default implementation just verifies if the existing dockable can be reused
     * and atomically swaps it. If the dockable can not be reused, the default implementation returns false as well.
     */
    @Hidden(skip = true)
    public boolean replaceView(final AView<?, ?> existingView) {
        synchronized (dockableLock) {
            synchronized (existingView.dockableLock) {
                if (existingView.dockable == null) {
                    return false;
                }
                //move dockable
                this.dockable = existingView.dockable;
                existingView.dockable = null;
                //replace dockable content
                this.dockable.setView(this);
                this.dockable.setComponent(getComponent());
                //close existing view
                new AViewVisitor() {
                    @Override
                    protected void visit(final AView<?, ?> view) {
                        view.triggerOnClose();
                    }
                }.visitAll(existingView.getComponent());
                //open new view
                new AViewVisitor() {
                    @Override
                    protected void visit(final AView<?, ?> view) {
                        view.triggerOnOpen();
                    }
                }.visitAll(getComponent());
                return true;
            }
        }
    }

    /**
     * Replaces the model and makes sure view unregisters propertyChangeListeners on old model and register new ones on
     * the new model by closing and reopening this view.
     */
    @Hidden(skip = true)
    public void replaceModel(final M model) {
        synchronized (dockableLock) {
            if (dockable != null) {
                //maybe remove existing model propertyChangeListeners
                new AViewVisitor() {
                    @Override
                    protected void visit(final AView<?, ?> view) {
                        view.triggerOnClose();
                    }
                }.visitAll(getComponent());
            }
            setModel(model);
            if (dockable != null) {
                //maybe register again new model propertyChangeListeners
                new AViewVisitor() {
                    @Override
                    protected void visit(final AView<?, ?> view) {
                        view.triggerOnOpen();
                    }
                }.visitAll(getComponent());
            }
        }
    }

    private BroadcastingViewListener getBroadcastingViewListener() {
        synchronized (dockableLock) {
            if (broadcastingViewListener == null) {
                broadcastingViewListener = new BroadcastingViewListener();
            }
            return broadcastingViewListener;
        }
    }

    @Hidden(skip = true)
    public boolean registerViewListener(final IViewListener l) {
        return getBroadcastingViewListener().registerListener(l);
    }

    @Hidden(skip = true)
    public boolean unregisterViewListener(final IViewListener l) {
        synchronized (dockableLock) {
            if (broadcastingViewListener == null) {
                return false;
            } else {
                return broadcastingViewListener.unregisterListener(l);
            }
        }
    }

    @Hidden(skip = true)
    public IFastIterable<IViewListener> getViewListeners() {
        return broadcastingViewListener.getListeners();
    }

    private synchronized void triggerOnOpen() {
        if (open) {
            return;
        }
        onOpen();
        if (broadcastingViewListener != null) {
            broadcastingViewListener.onOpen();
        }
        open = true;
    }

    private synchronized void triggerOnClose() {
        if (!open) {
            return;
        }
        Assertions.checkNull(getDockable(), "dockable should be null when closing a view");
        onClose();
        if (broadcastingViewListener != null) {
            broadcastingViewListener.onClose();
        }
        open = false;
    }

    @Hidden(skip = true)
    public final void triggerOnShowing() {
        onShowing();
        if (broadcastingViewListener != null) {
            broadcastingViewListener.onShowing();
        }
    }

    /**
     * Gets called on initial opening.
     */
    @Hidden(skip = true)
    protected void onOpen() {}

    /**
     * Gets called when view is removed.
     */
    @Hidden(skip = true)
    protected void onClose() {}

    /**
     * Gets called on initial show and when focus is received.
     */
    @Hidden(skip = true)
    protected void onShowing() {}

    /**
     * If this is false, when adding this view to the content pane, the content pane will not search for models that are
     * equal to the current one. Instead only the id will be checked if available. Otherwise no replacement will occur.
     */
    @Hidden(skip = true)
    public boolean isFindViewWithEqualModel() {
        return true;
    }

    /**
     * If this is true, then an existing view will be preserved instead of replacing it with a new instance. See
     * ContentPane.isPreserveExistingView(...) for the full rules that might override this decision.
     */
    @Hidden(skip = true)
    public boolean isPreserveExistingView(final AView<?, ?> existingView) {
        return true;
    }

    /**
     * If this is true, then an existing model will be preserved instead of replacing it with a new instance (even if
     * the view got replaced by a new one). See ContentPane.isPreserveExistingModel(...) for the full rules that might
     * override this decision.
     */
    @Hidden(skip = true)
    public boolean isPreserveExistingModel(final AView<?, ?> existingView, final boolean existingViewPreserved) {
        return existingViewPreserved;
    }

}
