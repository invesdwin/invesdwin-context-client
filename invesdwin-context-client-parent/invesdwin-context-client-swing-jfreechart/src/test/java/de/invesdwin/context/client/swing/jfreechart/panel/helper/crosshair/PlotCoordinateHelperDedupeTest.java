package de.invesdwin.context.client.swing.jfreechart.panel.helper.crosshair;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.concurrent.NotThreadSafe;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.jfreechart.panel.InteractiveChartPanel;
import de.invesdwin.context.client.swing.jfreechart.panel.helper.config.series.indicator.MasterDatasetIndicatorSeriesProvider;
import de.invesdwin.context.client.swing.jfreechart.plot.dataset.IndexedDateTimeOHLCDataset;
import de.invesdwin.context.client.swing.jfreechart.plot.dataset.list.item.MasterOHLCDataItem;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.time.date.FDate;

/**
 * Crossing the same bar twice is one coordinate change, not two: each notification drove a full points-of-interest
 * refresh, which reads the store.
 */
@NotThreadSafe
public class PlotCoordinateHelperDedupeTest {

    private static final int BAR_COUNT = 20;
    private static final long BAR_MS = 60 * 1000L;
    private static final FDate BASE_TIME = new FDate(1764489600000L);

    @NotThreadSafe
    private static final class CountingListener implements IPlotCoordinateListener {

        private int coordinatesChangedCount;
        private FDate lastFrom;
        private FDate lastTo;

        @Override
        public void coordinatesChanged(final FDate from, final FDate to) {
            this.coordinatesChangedCount++;
            this.lastFrom = from;
            this.lastTo = to;
        }

        @Override
        public void mouseExited() {
            //not part of this contract
        }

        @Override
        public void mouseWheelMoved(final java.awt.event.MouseWheelEvent e) {
            //not part of this contract
        }

        @Override
        public Boolean togglePinCoordinates(final Boolean intentedPinState) {
            return null;
        }

        @Override
        public boolean isPinned() {
            return false;
        }

        @Override
        public void maybeUpdateIncompleteBar() {
            //not part of this contract
        }
    }

    private static List<MasterOHLCDataItem> newBars() {
        final List<MasterOHLCDataItem> bars = new ArrayList<>();
        for (int i = 0; i < BAR_COUNT; i++) {
            final FDate end = new FDate(BASE_TIME.millisValue() + i * BAR_MS);
            bars.add(new MasterOHLCDataItem(new FDate(end.millisValue() - BAR_MS), end, i, i + 1, i - 1, i + 0.5, 1000));
        }
        return bars;
    }

    private PlotCoordinateHelper newHelper(final CountingListener listener) {
        final IndexedDateTimeOHLCDataset dataset = new IndexedDateTimeOHLCDataset("WITNESS", newBars());
        dataset.setPrecision(2);
        dataset.setRangeAxisId(MasterDatasetIndicatorSeriesProvider.PLOT_PANE_ID_PRICE);
        final InteractiveChartPanel chartPanel = new InteractiveChartPanel(dataset);
        chartPanel.getPlotCoordinateHelper().registerCoordindateListener(listener);
        return chartPanel.getPlotCoordinateHelper();
    }

    @Test
    public void theSameBarPairNotifiesTheListenerOnlyOnce() {
        final CountingListener listener = new CountingListener();
        final PlotCoordinateHelper helper = newHelper(listener);

        helper.coordinatesChanged(5);
        helper.coordinatesChanged(5);
        helper.coordinatesChanged(5);

        Assertions.assertThat(listener.coordinatesChangedCount).isEqualTo(1);
    }

    @Test
    public void crossingToADifferentBarNotifiesAgain() {
        final CountingListener listener = new CountingListener();
        final PlotCoordinateHelper helper = newHelper(listener);

        helper.coordinatesChanged(5);
        helper.coordinatesChanged(6);
        //back over a bar already visited: the pair differs from the last one, so it must fire once more
        helper.coordinatesChanged(5);
        //and re-entering the same bar again must not add another notification
        helper.coordinatesChanged(5);

        Assertions.assertThat(listener.coordinatesChangedCount).isEqualTo(3);
    }

    @Test
    public void aDatasetChangeMakesTheSameBarPairNotifyAgain() {
        final CountingListener listener = new CountingListener();
        final PlotCoordinateHelper helper = newHelper(listener);

        helper.coordinatesChanged(5);
        Assertions.assertThat(listener.coordinatesChangedCount).isEqualTo(1);

        //the bars shifted under the pointer: the memo is about the pair of end times, not about the index
        helper.datasetChanged();
        helper.coordinatesChanged(5);

        Assertions.assertThat(listener.coordinatesChangedCount).isEqualTo(2);
    }

}
