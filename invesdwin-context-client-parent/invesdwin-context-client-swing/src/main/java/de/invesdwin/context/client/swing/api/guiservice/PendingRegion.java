package de.invesdwin.context.client.swing.api.guiservice;

import javax.annotation.concurrent.Immutable;

import de.invesdwin.context.client.swing.api.view.PlaceholderView;
import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;

/**
 * One space an application expects to fill later: the key its arriving view will announce
 * ({@code AView.getPlaceholderKey()}), the region it belongs to, and the priority that decides its slot inside that region.
 * <p>
 * Deliberately a plain value rather than a bean or a listener: the application is the only thing that knows which of its
 * views are still pending (its models may not even exist yet at the moment the first frame is built), while the ordering
 * and the placeholder mechanics around it are the part that must not be re-implemented per product.
 * <p>
 * Declared by <b>key</b> (a bare name); the platform composes the <b>id</b> - see
 * {@link PlaceholderView#placeholderId(String)} for why the two names are kept apart.
 */
@Immutable
public class PendingRegion implements Comparable<PendingRegion> {

    public static final int DEFAULT_PRIORITY = 1000;

    private final String placeholderKey;
    private final IWorkingAreaLocation location;
    private final int priority;

    public PendingRegion(final String placeholderKey, final IWorkingAreaLocation location) {
        this(placeholderKey, location, DEFAULT_PRIORITY);
    }

    public PendingRegion(final String placeholderKey, final IWorkingAreaLocation location, final int priority) {
        this.placeholderKey = placeholderKey;
        this.location = location;
        this.priority = priority;
    }

    public String getPlaceholderKey() {
        return placeholderKey;
    }

    public IWorkingAreaLocation getLocation() {
        return location;
    }

    public int getPriority() {
        return priority;
    }

    /**
     * The dockable id this space is reserved under. Composed here, because the arrival side ({@code
     * ContentPane.findPlaceholder}) reads the same form - an application that spelled the prefix itself would hold a second
     * copy of a rule that fails silently when it drifts.
     */
    public String getPlaceholderId() {
        return PlaceholderView.placeholderId(placeholderKey);
    }

    /**
     * Lower priority first, the same convention the arrival order uses elsewhere in this stack. The sort that consumes
     * this comparison is stable, so two regions of equal priority keep the sequence the source declared - an
     * application can order a leaf's tabs deliberately without inventing numbers for every one of them.
     */
    @Override
    public int compareTo(final PendingRegion other) {
        return Integer.compare(priority, other.priority);
    }

    @Override
    public String toString() {
        return placeholderKey + "@" + (location != null ? location.getId() : "?") + "#" + priority;
    }

}
