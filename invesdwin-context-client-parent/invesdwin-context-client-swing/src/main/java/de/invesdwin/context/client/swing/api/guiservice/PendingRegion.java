package de.invesdwin.context.client.swing.api.guiservice;

import javax.annotation.concurrent.Immutable;

import de.invesdwin.context.client.swing.frame.content.IWorkingAreaLocation;

/**
 * One space the session expects to fill later. The {@code placeholderId} is the EXACT dockable id the arriving view will
 * carry, so the view matches its own space by {@code getId()} and {@code AView.replaceView} adopts it - keeping the split
 * node, leaf and tab position the placeholder was given. Nothing in this contract is an invented name, and there is
 * nothing an application has to keep in step with a view's identity: the declaration is produced from the same static the
 * view itself uses for {@code getId()}: the product copies are {@code ChartView.idFor} and
 * {@code PointsOfInterestView.idFor} in invsdwin-trading, and {@code PositionManagerView.idFor} and
 * {@code TradeAlertsView.idFor} in performancetrader.
 * <p>
 * {@code label} is presentation only - the word the tab and the hover text show - because a dockable id is an internal
 * composite ({@code TradingChartView - ChartViewImpl - main - INV_PeakSearch - IB}). A null label falls back to the
 * humanised id, which is the best a restored layout can do: the file records ids and no friendly word.
 * <p>
 * A plain value rather than a bean or a listener, deliberately: the application is the only thing that knows which of its
 * views are still pending, while the ordering, the de-duplication and the placeholder mechanics are the part that must
 * not be re-implemented per product.
 */
@Immutable
public class PendingRegion implements Comparable<PendingRegion> {

    public static final int DEFAULT_PRIORITY = 1000;

    private final String placeholderId;
    private final String label;
    private final IWorkingAreaLocation location;
    private final int priority;

    public PendingRegion(final String placeholderId, final IWorkingAreaLocation location) {
        this(placeholderId, null, location, DEFAULT_PRIORITY);
    }

    public PendingRegion(final String placeholderId, final IWorkingAreaLocation location, final int priority) {
        this(placeholderId, null, location, priority);
    }

    public PendingRegion(final String placeholderId, final String label, final IWorkingAreaLocation location) {
        this(placeholderId, label, location, DEFAULT_PRIORITY);
    }

    public PendingRegion(final String placeholderId, final String label, final IWorkingAreaLocation location,
            final int priority) {
        this.placeholderId = placeholderId;
        this.label = label;
        this.location = location;
        this.priority = priority;
    }

    public String getPlaceholderId() {
        return placeholderId;
    }

    public String getLabel() {
        return label;
    }

    public IWorkingAreaLocation getLocation() {
        return location;
    }

    public int getPriority() {
        return priority;
    }

    /**
     * Lower priority first, the same convention the open pass uses. The sort that consumes this comparison is stable, so
     * two regions of equal priority keep the sequence the source declared - a leaf's tabs can be ordered without
     * inventing a number for every view in it.
     */
    @Override
    public int compareTo(final PendingRegion other) {
        return Integer.compare(priority, other.priority);
    }

    @Override
    public String toString() {
        return placeholderId + "@" + (location != null ? location.getId() : "?") + "#" + priority;
    }

}
