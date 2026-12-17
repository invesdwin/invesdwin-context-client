package de.invesdwin.context.client.swing.layout;

import java.util.Map;

import javax.annotation.concurrent.Immutable;

import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;
import de.invesdwin.util.swing.EventDispatchThreadUtil;

/**
 * Reading the geometry the framework laid out, on the event thread. Bounds come from the dockable the test placed, not
 * from a lookup by id - a lookup that silently finds nothing turns every map comparison into two empty maps agreeing.
 */
@Immutable
final class DockingTestMeasurements {

    private DockingTestMeasurements() {}

    static Map<String, String> sizesOf(final AView<?, ?>... views) throws Exception {
        return EventDispatchThreadUtil.invokeAndWait(() -> {
            final Map<String, String> sizes = ILockCollectionFactory.getInstance(false).newLinkedMap();
            for (final AView<?, ?> view : views) {
                sizes.put(view.getId(), view.getDockable().getComponent().getWidth() + "x"
                        + view.getDockable().getComponent().getHeight());
            }
            return sizes;
        });
    }

    static int[] parse(final String size) {
        final int x = size.indexOf('x');
        return new int[] { Integer.parseInt(size.substring(0, x)), Integer.parseInt(size.substring(x + 1)) };
    }

    static String describe(final Map<String, String> sizes) {
        final StringBuilder builder = new StringBuilder(" sizes:");
        for (final Map.Entry<String, String> entry : sizes.entrySet()) {
            builder.append("\n   ").append(entry.getKey()).append('=').append(entry.getValue());
        }
        return builder.toString();
    }

}
