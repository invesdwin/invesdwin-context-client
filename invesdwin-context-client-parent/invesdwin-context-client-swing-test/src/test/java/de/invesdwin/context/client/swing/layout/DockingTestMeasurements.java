package de.invesdwin.context.client.swing.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.annotation.concurrent.Immutable;

import bibliothek.gui.DockStation;
import bibliothek.gui.Dockable;
import bibliothek.gui.dock.SplitDockStation;
import bibliothek.gui.dock.common.intern.CDockable;
import bibliothek.gui.dock.common.intern.CommonDockable;
import bibliothek.gui.dock.station.split.Leaf;
import bibliothek.gui.dock.station.split.Node;
import bibliothek.gui.dock.station.split.Root;
import bibliothek.gui.dock.station.split.SplitNode;
import de.invesdwin.context.client.swing.frame.content.ContentPaneDockable;
import de.invesdwin.context.client.swing.api.view.AView;
import de.invesdwin.util.collections.Collections;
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

    /**
     * The station tree's tab groups: one sorted list of dockable ids per split leaf. Two views in one region must be
     * TWO TABS OF ONE LEAF - equal widths/heights alone cannot tell that from two sibling leaves of equal size.
     */
    static List<List<String>> leafGroups(final SplitDockStation station) {
        final List<Leaf> leaves = new ArrayList<>();
        collectLeaves(station.getRoot(), leaves);
        final List<List<String>> groups = new ArrayList<>();
        for (final Leaf leaf : leaves) {
            final Dockable top = leaf.getDockable();
            if (top == null) {
                continue;
            }
            final List<String> ids = tabIdsOfLeaf(leaf);
            Collections.sort(ids);
            groups.add(ids);
        }
        groups.sort((first, second) -> first.toString().compareTo(second.toString()));
        return groups;
    }

    private static List<String> tabIdsOfLeaf(final Leaf leaf) {
        final List<String> ids = new ArrayList<>();
        final Dockable top = leaf.getDockable();
        if (top == null) {
            return ids;
        }
        final DockStation nested = top.asDockStation();
        if (nested == null) {
            final String id = idOf(top);
            if (id != null) {
                ids.add(id);
            }
        } else {
            for (int i = 0; i < nested.getDockableCount(); i++) {
                final String id = idOf(nested.getDockable(i));
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    private static void collectLeaves(final SplitNode node, final List<Leaf> out) {
        if (node == null) {
            return;
        }
        if (node instanceof Root) {
            collectLeaves(((Root) node).getChild(), out);
        } else if (node instanceof Node) {
            final Node split = (Node) node;
            collectLeaves(split.getLeft(), out);
            collectLeaves(split.getRight(), out);
        } else if (node instanceof Leaf) {
            out.add((Leaf) node);
        }
    }

    /**
     * The leaf that holds {@code member}, whether it is the selected tab or a hidden one; a tabbed leaf's own
     * {@code getDockable()} is the nested station, so membership is checked there too.
     */
    static Leaf leafContaining(final SplitDockStation station, final Dockable member) {
        final List<Leaf> leaves = new ArrayList<>();
        collectLeaves(station.getRoot(), leaves);
        for (final Leaf leaf : leaves) {
            final Dockable top = leaf.getDockable();
            if (sameDockable(top, member)) {
                return leaf;
            }
            if (top != null) {
                final DockStation nested = top.asDockStation();
                if (nested != null) {
                    for (int i = 0; i < nested.getDockableCount(); i++) {
                        if (sameDockable(nested.getDockable(i), member)) {
                            return leaf;
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * The dockable id currently shown as the front tab of {@code member}'s leaf; null when the leaf is not found.
     */
    static String frontDockableId(final SplitDockStation station, final Dockable member) {
        final Leaf leaf = leafContaining(station, member);
        if (leaf == null) {
            return null;
        }
        final Dockable top = leaf.getDockable();
        if (top == null) {
            return null;
        }
        final DockStation nested = top.asDockStation();
        final Dockable front = nested == null ? top : nested.getFrontDockable();
        return idOf(front);
    }

    /**
     * Selects {@code selected} as the front tab of the leaf that holds {@code member}.
     */
    static boolean selectTab(final SplitDockStation station, final Dockable member, final Dockable selected) {
        final Leaf leaf = leafContaining(station, member);
        if (leaf == null) {
            return false;
        }
        final Dockable top = leaf.getDockable();
        if (top == null) {
            return false;
        }
        final DockStation nested = top.asDockStation();
        if (nested == null) {
            return sameDockable(top, selected);
        }
        nested.setFrontDockable(selected);
        return sameDockable(nested.getFrontDockable(), selected);
    }

    static Node nodeById(final SplitDockStation station, final long id) {
        return findNode(station.getRoot(), id);
    }

    private static Node findNode(final SplitNode node, final long id) {
        if (node == null) {
            return null;
        }
        if (node instanceof Root) {
            return findNode(((Root) node).getChild(), id);
        }
        if (node instanceof Node) {
            final Node split = (Node) node;
            if (split.getId() == id) {
                return split;
            }
            final Node fromLeft = findNode(split.getLeft(), id);
            return fromLeft != null ? fromLeft : findNode(split.getRight(), id);
        }
        return null;
    }

    static Map<Long, Double> nodeDividers(final SplitDockStation station) {
        final Map<Long, Double> dividers = ILockCollectionFactory.getInstance(false).newLinkedMap();
        collectNodeDividers(station.getRoot(), dividers);
        return dividers;
    }

    private static void collectNodeDividers(final SplitNode node, final Map<Long, Double> out) {
        if (node == null) {
            return;
        }
        if (node instanceof Root) {
            collectNodeDividers(((Root) node).getChild(), out);
        } else if (node instanceof Node) {
            final Node split = (Node) node;
            out.put(Long.valueOf(split.getId()), Double.valueOf(split.getDivider()));
            collectNodeDividers(split.getLeft(), out);
            collectNodeDividers(split.getRight(), out);
        }
    }

    static int[] stationSize(final SplitDockStation station) {
        return new int[] { station.getComponent().getWidth(), station.getComponent().getHeight() };
    }

    private static String idOf(final Dockable dockable) {
        if (dockable instanceof CommonDockable) {
            final CDockable common = ((CommonDockable) dockable).getDockable();
            if (common instanceof ContentPaneDockable) {
                return ((ContentPaneDockable) common).getUniqueId();
            }
        }
        return null;
    }

    private static boolean sameDockable(final Dockable first, final Dockable second) {
        if (first == second) {
            return true;
        }
        final String firstId = idOf(first);
        return firstId != null && firstId.equals(idOf(second));
    }

}
