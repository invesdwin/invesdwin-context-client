package de.invesdwin.context.client.swing.jfreechart.plot.dataset.list;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.concurrent.NotThreadSafe;

import org.junit.jupiter.api.Test;

import org.jfree.data.Range;

import de.invesdwin.context.client.swing.jfreechart.panel.InteractiveChartPanel;
import de.invesdwin.context.client.swing.jfreechart.panel.helper.config.series.indicator.MasterDatasetIndicatorSeriesProvider;
import de.invesdwin.context.client.swing.jfreechart.plot.dataset.IndexedDateTimeOHLCDataset;
import de.invesdwin.context.client.swing.jfreechart.plot.dataset.list.item.MasterOHLCDataItem;
import de.invesdwin.context.integration.retry.NonBlockingRetryLaterRuntimeException;
import de.invesdwin.context.jfreechart.dataset.TimeRangedOHLCDataItem;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.collections.iterable.ICloseableIterable;
import de.invesdwin.util.collections.iterable.WrapperCloseableIterable;
import de.invesdwin.util.concurrent.Executors;
import de.invesdwin.util.concurrent.WrappedExecutorService;
import de.invesdwin.util.math.Integers;
import de.invesdwin.util.time.date.FDate;

/**
 * A supply refusal must not blank a chart that already holds bars: the list is emptied inside the load, after the
 * provider answered, not before asking it.
 */
@NotThreadSafe
public class MasterLazyDatasetListSupplyWaitTest {

    private static final int BAR_COUNT = 40;
    private static final long BAR_MS = 60 * 1000L;
    private static final FDate BASE_TIME = new FDate(1764489600000L);

    @NotThreadSafe
    private static final class StubProvider implements IMasterLazyDatasetProvider {

        private List<MasterOHLCDataItem> bars = newBars(0);
        private boolean refusing;

        @Override
        public FDate getFirstAvailableBarEndTime() {
            return bars.get(0).getEndTime();
        }

        @Override
        public FDate getLastAvailableTickTime() {
            return bars.get(bars.size() - 1).getEndTime();
        }

        @Override
        public FDate getLastAvailableBarEndTime() {
            return bars.get(bars.size() - 1).getEndTime();
        }

        @Override
        public ICloseableIterable<? extends TimeRangedOHLCDataItem> getPreviousValues(final FDate key,
                final int count) {
            maybeRefuse();
            final List<MasterOHLCDataItem> visible = new ArrayList<>();
            for (final MasterOHLCDataItem bar : bars) {
                if (!bar.getEndTime().isAfter(key)) {
                    visible.add(bar);
                }
            }
            final int from = Integers.max(0, visible.size() - count);
            return WrapperCloseableIterable.maybeWrap(visible.subList(from, visible.size()));
        }

        @Override
        public ICloseableIterable<? extends TimeRangedOHLCDataItem> getValues(final FDate from, final FDate to) {
            maybeRefuse();
            final List<MasterOHLCDataItem> selected = new ArrayList<>();
            for (final MasterOHLCDataItem bar : bars) {
                if (!bar.getEndTime().isBefore(from) && !bar.getEndTime().isAfter(to)) {
                    selected.add(bar);
                }
            }
            return WrapperCloseableIterable.maybeWrap(selected);
        }

        @Override
        public boolean isDrawIncompleteBar() {
            return false;
        }

        private void maybeRefuse() {
            if (refusing) {
                //the shape the live store actually throws when the update lock is held by a flush round
                throw new NonBlockingRetryLaterRuntimeException("lockForUpdate");
            }
        }
    }

    private static List<MasterOHLCDataItem> newBars(final int dayOffset) {
        final List<MasterOHLCDataItem> bars = new ArrayList<>();
        for (int i = 0; i < BAR_COUNT; i++) {
            final FDate end = new FDate(BASE_TIME.millisValue() + (i + dayOffset) * BAR_MS);
            bars.add(new MasterOHLCDataItem(new FDate(end.millisValue() - BAR_MS), end, i, i + 1, i - 1, i + 0.5, 1000));
        }
        return bars;
    }

    /**
     * A refused load must leave the panel free to paint again: InteractiveChartPanel overrides
     * isPaintAllowed() as `updatingCount == 0`, so a counter left non-zero by a deferral is exactly "the chart is
     * blank until I hide and re-show the panel" (Edwin's report, 2026-12-01 - the panel, not the main frame).
     */
    private static boolean waitUntilIdle(final InteractiveChartPanel panel) {
        for (int i = 0; i < 100; i++) {
            if (!panel.isUpdating()) {
                return true;
            }
            try {
                Thread.sleep(50);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    @Test
    public void aDeferredLoadLeavesThePanelAbleToPaintAgain() {
        final StubProvider provider = new StubProvider();
        final MasterLazyDatasetList list = newList(provider);
        list.resetRange(BAR_COUNT);

        provider.bars = newBars(10);
        provider.refusing = true;
        list.resetRange(BAR_COUNT);

        final InteractiveChartPanel panel = list.getChartPanel();
        //the panel queues its own initial load (InteractiveChartPanel:193), so first establish that the gate opens
        //at all - without this the assertion below cannot tell a stuck counter from a task that simply has not run
        Assertions.assertThat(waitUntilIdle(panel)).isTrue();
        provider.refusing = true;
        provider.bars = newBars(20);
        list.resetRange(BAR_COUNT);
        Assertions.assertThat(waitUntilIdle(panel)).isTrue();
    }

    private MasterLazyDatasetList newList(final StubProvider provider) {
        final List<MasterOHLCDataItem> bars = provider.bars;
        final IndexedDateTimeOHLCDataset dataset = new IndexedDateTimeOHLCDataset("WITNESS", bars);
        dataset.setPrecision(2);
        dataset.setRangeAxisId(MasterDatasetIndicatorSeriesProvider.PLOT_PANE_ID_PRICE);
        final InteractiveChartPanel chartPanel = new InteractiveChartPanel(dataset);
        final WrappedExecutorService executor = Executors
                .newDisabledExecutor(MasterLazyDatasetListSupplyWaitTest.class.getSimpleName());
        final MasterLazyDatasetList list = new MasterLazyDatasetList(provider, executor, executor);
        list.setChartPanel(chartPanel);
        //an older window: this is the reload the user triggers by scrolling back while the live edge moves on, and
        //it is the only shape in which the wipe-before-read could destroy data the reader was looking at
        chartPanel.getDomainAxis().setRange(new Range(0, BAR_COUNT / 4));
        return list;
    }

    @Test
    public void aSupplyRefusalKeepsTheBarsThatAreAlreadyLoaded() {
        final StubProvider provider = new StubProvider();
        final MasterLazyDatasetList list = newList(provider);

        list.resetRange(BAR_COUNT);
        Assertions.assertThat(list.getData().size()).isEqualTo(BAR_COUNT);
        final FDate firstBefore = list.getData().get(0).getEndTime();
        final FDate lastBefore = list.getData().get(list.getData().size() - 1).getEndTime();

        provider.bars = newBars(10);
        provider.refusing = true;
        list.resetRange(BAR_COUNT);

        Assertions.assertThat(list.getData().size()).isEqualTo(BAR_COUNT);
        Assertions.assertThat(list.getData().get(0).getEndTime()).isEqualTo(firstBefore);
        Assertions.assertThat(list.getData().get(list.getData().size() - 1).getEndTime()).isEqualTo(lastBefore);
    }

    @Test
    public void theNextAnsweringReloadStillReplacesTheBars() {
        final StubProvider provider = new StubProvider();
        final MasterLazyDatasetList list = newList(provider);

        list.resetRange(BAR_COUNT);
        final FDate lastBefore = list.getData().get(list.getData().size() - 1).getEndTime();

        provider.bars = newBars(10);
        provider.refusing = true;
        list.resetRange(BAR_COUNT);

        provider.refusing = false;
        list.resetRange(BAR_COUNT);

        Assertions.assertThat(list.getData().size()).isEqualTo(BAR_COUNT);
        Assertions.assertThat(list.getData().get(list.getData().size() - 1).getEndTime())
                .isNotEqualTo(lastBefore);
    }

}
