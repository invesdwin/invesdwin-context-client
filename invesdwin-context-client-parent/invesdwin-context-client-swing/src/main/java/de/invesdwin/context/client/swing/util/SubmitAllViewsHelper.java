package de.invesdwin.context.client.swing.util;

import java.awt.Component;
import java.util.List;

import javax.annotation.concurrent.Immutable;

import de.invesdwin.context.client.swing.api.binding.BindingGroup;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.util.collections.factory.pool.list.ICloseableList;
import de.invesdwin.util.collections.factory.pool.list.PooledArrayList;
import de.invesdwin.util.collections.factory.pool.set.ICloseableSet;
import de.invesdwin.util.collections.factory.pool.set.PooledSet;
import de.invesdwin.util.lang.string.Strings;

@Immutable
public class SubmitAllViewsHelper extends UpdateAllViewsHelper {

    private static final SubmitAllViewsHelper DEFAULT_INSTANCE = new SubmitAllViewsHelper();

    @Override
    public void process(final AView<?, ?> view, final Component component) {
        try (ICloseableList<AView<?, ?>> views = PooledArrayList.getInstance()) {
            getViews(view, component, views);
            submit(views);
            final String invalidMessage = validate(views);
            if (invalidMessage == null) {
                commit(views);
            } else {
                showInvalidMessage(invalidMessage);
                rollback(views);
            }
            update(views);
        }
    }

    protected void showInvalidMessage(final String invalidMessage) {
        GuiService.get().getStatusBar().error(invalidMessage);
    }

    protected void submit(final List<AView<?, ?>> views) {
        for (int i = 0; i < views.size(); i++) {
            views.get(i).getBindingGroup().submit();
        }
    }

    protected void reset(final List<AView<?, ?>> views) {
        for (int i = 0; i < views.size(); i++) {
            views.get(i).getBindingGroup().reset();
        }
    }

    protected String validate(final List<AView<?, ?>> views) {
        try (ICloseableSet<String> duplicateMessageFilter = PooledSet.getInstance()) {
            StringBuilder combinedInvalidMessage = null;
            for (int i = 0; i < views.size(); i++) {
                final BindingGroup bindingGroup = views.get(i).getBindingGroup();
                final String invalidMessage = bindingGroup.validate();
                if (Strings.isNotBlank(invalidMessage) && duplicateMessageFilter.add(invalidMessage)) {
                    if (combinedInvalidMessage != null) {
                        combinedInvalidMessage.append('\n').append(invalidMessage);
                    } else {
                        combinedInvalidMessage = new StringBuilder(invalidMessage);
                    }
                }
            }
            return combinedInvalidMessage == null ? null : combinedInvalidMessage.toString();
        }
    }

    protected void commit(final List<AView<?, ?>> views) {
        for (int i = 0; i < views.size(); i++) {
            views.get(i).getBindingGroup().commit();
        }
    }

    protected void rollback(final List<AView<?, ?>> views) {
        for (int i = 0; i < views.size(); i++) {
            views.get(i).getBindingGroup().rollback();
        }
    }

    public static void submitAllViews(final AView<?, ?> view, final Component component) {
        DEFAULT_INSTANCE.process(view, component);
    }

    public static void submitAllViews(final AView<?, ?> view) {
        DEFAULT_INSTANCE.process(view, null);
    }

    public static void submitAllViews(final Component component) {
        DEFAULT_INSTANCE.process(null, component);
    }
}
