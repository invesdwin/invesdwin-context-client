package de.invesdwin.context.client.swing.jfreechart.plot.dataset.list;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;

import javax.annotation.concurrent.GuardedBy;
import javax.annotation.concurrent.ThreadSafe;

import de.invesdwin.context.client.swing.jfreechart.plot.dataset.IDrawIncompleteBar;
import de.invesdwin.context.integration.retry.Retries;
import de.invesdwin.context.log.error.Err;
import de.invesdwin.util.lang.string.Strings;
import de.invesdwin.context.log.Log;

@ThreadSafe
public abstract class ALazyDatasetList<E> implements List<E>, IDrawIncompleteBar {

    private static final Log LOG = new Log(ALazyDatasetList.class);

    @GuardedBy("no synchronization for performance reasons, get handles exceptions")
    private List<E> data;

    public ALazyDatasetList() {
        newData();
    }

    protected List<E> newData() {
        if (data != null && data.isEmpty()) {
            return data;
        }
        if (data != null) {
            data = new ArrayList<>(data.size());
        } else {
            data = new ArrayList<>();
        }
        return data;
    }

    protected List<E> getData() {
        return data;
    }

    @Override
    public int size() {
        return data.size();
    }

    @Override
    public boolean isEmpty() {
        return data.isEmpty();
    }

    @Override
    public boolean contains(final Object o) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public Iterator<E> iterator() {
        throw newNotNeededException();
    }

    private UnsupportedOperationException newNotNeededException() {
        return new UnsupportedOperationException("not needed for lazy dataset");
    }

    @Deprecated
    @Override
    public Object[] toArray() {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public <T> T[] toArray(final T[] a) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean add(final E e) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean remove(final Object o) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean containsAll(final Collection<?> c) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean addAll(final Collection<? extends E> c) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean addAll(final int index, final Collection<? extends E> c) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean removeAll(final Collection<?> c) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public boolean retainAll(final Collection<?> c) {
        throw newNotNeededException();
    }

    @Override
    public void clear() {
        throw newNotNeededException();
    }

    @Override
    public E get(final int index) {
        try {
            if (index < 0) {
                final E value = data.get(0);
                if (value == null) {
                    return dummyValue();
                } else {
                    return value;
                }
            }
            final E value = data.get(index);
            if (value == null) {
                return dummyValue();
            } else {
                return value;
            }
        } catch (final Throwable e) {
            final int size = data.size();
            if (size == 0) {
                return dummyValue();
            } else {
                try {
                    final E value = data.get(size - 1);
                    if (value == null) {
                        return dummyValue();
                    } else {
                        return value;
                    }
                } catch (final Throwable e1) {
                    return dummyValue();
                }
            }
        }
    }

    protected abstract E dummyValue();

    @Deprecated
    @Override
    public E set(final int index, final E element) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public void add(final int index, final E element) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public E remove(final int index) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public int indexOf(final Object o) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public int lastIndexOf(final Object o) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public ListIterator<E> listIterator() {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public ListIterator<E> listIterator(final int index) {
        throw newNotNeededException();
    }

    @Deprecated
    @Override
    public List<E> subList(final int fromIndex, final int toIndex) {
        throw newNotNeededException();
    }

    @Override
    public String toString() {
        return Strings.asString(data);
    }

    /**
     * A load that the supply refused is a wait, not a closed chart: the values already in the list stay visible and
     * the next reload refills them. Only an unmarked failure may be blamed on the chart having been closed.
     */
    protected static void handleLoadFailure(final Throwable t, final String what) {
        if (Retries.shouldRetry(t)) {
            LOG.warn("Deferring %s, the supply refused: %s", what, t.getMessage());
        } else {
            Err.process(new RuntimeException("Ignoring, " + what + " might have been closed", t));
        }
    }
}
