package de.invesdwin.context.client.swing.frame.content;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import javax.annotation.concurrent.Immutable;

import bibliothek.gui.DockStation;
import bibliothek.gui.Dockable;
import bibliothek.gui.dock.SplitDockStation;
import bibliothek.gui.dock.SplitDockStation.Orientation;
import bibliothek.gui.dock.common.CControl;
import bibliothek.gui.dock.common.CLocation;
import bibliothek.gui.dock.common.CWorkingArea;
import bibliothek.gui.dock.common.intern.CDockable;
import bibliothek.gui.dock.common.intern.CommonDockable;
import bibliothek.gui.dock.common.location.CWorkingAreaLocation;
import bibliothek.gui.dock.common.mode.ExtendedMode;
import bibliothek.gui.dock.layout.DockableProperty;
import bibliothek.gui.dock.station.split.DockableSplitDockTree;
import bibliothek.gui.dock.station.split.Leaf;
import bibliothek.gui.dock.station.split.Node;
import bibliothek.gui.dock.station.split.Root;
import bibliothek.gui.dock.station.split.SplitDockPathProperty;
import bibliothek.gui.dock.station.split.SplitNode;
import de.invesdwin.aspects.annotation.EventDispatchThread;
import de.invesdwin.aspects.annotation.EventDispatchThread.InvocationType;
import de.invesdwin.util.collections.Collections;
import de.invesdwin.util.collections.factory.ILockCollectionFactory;

/**
 * Composes every visible view of a working area that names a {@link WorkingAreaLocation} region into ONE split tree,
 * independent of the order the views were created or shown in. A BorderLayout-like arrangement with a stable
 * destination for every region: the north/south strips span the full width outside, the west/centre/east columns fill
 * the rows between them.
 * <p>
 * The framework's own region asks ({@code IReusingWorkingAreaLocation.setLocation}) compose incrementally: the first
 * dockable becomes the whole leaf and every later ask splits whatever subtree currently stands, so which side of a split
 * an earlier view ends up on depends on the order the asks arrived in - asked views-first the centre takes the full
 * width and the sides collapse to a tab-height strip (measured 2026-12-20: centre 1582x816, sides 0 px tall where the
 * centre-first baseline measures 1104x573 / 468x573 / 1582x228). Building the tree for all visible region views at once
 * and deploying it through {@code dropTree} removes that dependence by construction: the arrangement is a value of the
 * set of regions, never of their arrival order, and it needs no placeholder views standing in for absent ones.
 * <p>
 * A session whose working area is not addressed exclusively by regions - a view placed without a region, or a dockable
 * that is not a {@link ContentPaneDockable} - is left to the framework: the composer answers {@code false} and touches
 * nothing, so such arrangements keep the placement they had. A restored layout is not composed by this class either;
 * its caller decides when the programmed regions are authoritative.
 */
@Immutable
public final class WorkingAreaRegionLayout {

    private static final Comparator<ContentPaneDockable> TAB_ORDER = Comparator.comparing(ContentPaneDockable::getUniqueId);

    private WorkingAreaRegionLayout() {
    }

    /**
     * The location an arriving centre view asks for. A restored tree owns its arrangement and is not re-composed, and its
     * centre leaf carries no stable region id: the bare working-area ask makes the framework split that saved leaf, so
     * the second centre chart opens below the first instead of beside it as a tab. The existing centre leaf is found in
     * the current tree and its own id is targeted; with no centre leaf (a fresh start) the bare ask stays, so the
     * composer still owns that arrangement.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    static CLocation centerLocation(final CWorkingAreaLocation base) {
        if (base == null) {
            return null;
        }
        final CWorkingArea workingArea = base.getWorkingArea();
        if (workingArea == null) {
            return base;
        }
        final Long centerLeafId = findCenterLeafId(workingArea);
        if (centerLeafId == null) {
            return base;
        }
        return new CenterLeafLocation(base, centerLeafId.longValue());
    }

    private static Long findCenterLeafId(final CWorkingArea workingArea) {
        final CControl control = workingArea.getControl();
        if (control == null) {
            return null;
        }
        final Dockable focusedInternal = internOf(control.getFocusedCDockable());
        if (focusedInternal != null) {
            final Leaf focusedLeaf = leafContaining(workingArea.getStation().getRoot(), focusedInternal);
            if (focusedLeaf != null && isCenterCandidateLeaf(focusedLeaf)) {
                return Long.valueOf(focusedLeaf.getId());
            }
        }
        final Leaf centerLeaf = findCenterLeaf(workingArea.getStation().getRoot());
        return centerLeaf == null ? null : Long.valueOf(centerLeaf.getId());
    }

    /**
     * Side region leaves keep our stable LEAF_* ids in every layout; the canonical centre leaf carries the framework's
     * generated id and is the one a restore names as a slot. The dockable's stored region field cannot identify it:
     * restore creates every placeholder under Centre, so every restored dockable reports Centre regardless of the saved
     * slot the file placed it in.
     */
    private static boolean isCenterCandidateLeaf(final Leaf leaf) {
        final long id = leaf.getId();
        if (id == WorkingAreaLocation.LEAF_NORTH || id == WorkingAreaLocation.LEAF_SOUTH
                || id == WorkingAreaLocation.LEAF_WEST || id == WorkingAreaLocation.LEAF_EAST) {
            return false;
        }
        return holdsViewDockable(leaf);
    }

    private static Leaf findCenterLeaf(final SplitNode node) {
        if (node == null) {
            return null;
        }
        if (node instanceof Root) {
            return findCenterLeaf(((Root) node).getChild());
        }
        if (node instanceof Node) {
            final Node split = (Node) node;
            final Leaf fromLeft = findCenterLeaf(split.getLeft());
            return fromLeft != null ? fromLeft : findCenterLeaf(split.getRight());
        }
        if (node instanceof Leaf) {
            final Leaf leaf = (Leaf) node;
            return isCenterCandidateLeaf(leaf) ? leaf : null;
        }
        return null;
    }

    private static boolean holdsViewDockable(final Leaf leaf) {
        final Dockable top = leaf.getDockable();
        if (top == null) {
            return false;
        }
        if (isViewDockable(top)) {
            return true;
        }
        final DockStation nested = top.asDockStation();
        if (nested == null) {
            return false;
        }
        for (int i = 0; i < nested.getDockableCount(); i++) {
            if (isViewDockable(nested.getDockable(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isViewDockable(final Dockable dockable) {
        if (!(dockable instanceof CommonDockable)) {
            return false;
        }
        final CDockable common = ((CommonDockable) dockable).getDockable();
        return common instanceof ContentPaneDockable;
    }

    /**
     * A split-tree leaf id from a saved or restored centre leaf, targeted without any split-node steps: the framework
     * looks the leaf up by id and drops the arriving dockable onto its stack. No saved leaf id or region constant exists
     * for the centre, so the id is read from the tree at arrival time.
     */
    private static final class CenterLeafLocation extends CLocation {

        private final CWorkingAreaLocation base;
        private final long leafId;

        private CenterLeafLocation(final CWorkingAreaLocation base, final long leafId) {
            this.base = base;
            this.leafId = leafId;
        }

        @Override
        public CLocation getParent() {
            return base;
        }

        @Override
        public String findRoot() {
            return base.findRoot();
        }

        @Override
        public ExtendedMode findMode() {
            return base.findMode();
        }

        @Override
        public DockableProperty findProperty(final DockableProperty successor) {
            final SplitDockPathProperty property = new SplitDockPathProperty();
            property.setLeafId(leafId);
            property.setSuccessor(successor);
            return property;
        }

        @Override
        public CLocation aside() {
            return this;
        }
    }

    /**
     * Composes the working area's visible region-addressed views into the canonical BorderLayout tree and deploys it.
     *
     * @return {@code true} if the tree was composed; {@code false} if the working area holds a view outside the region
     *         contract (or no region views at all) and was left untouched.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public static boolean compose(final CWorkingArea workingArea) {
        return composeInternal(workingArea, true);
    }

    /**
     * Composes the programmed regions with their fixed RATIO defaults, ignoring any divider the user moved - the
     * Reset Layout path's contract, rather than a re-composition that preserves the arrangement on screen.
     *
     * @return {@code true} if the tree was composed; {@code false} if the working area holds a view outside the region
     *         contract (or no region views at all) and was left untouched.
     */
    @EventDispatchThread(InvocationType.INVOKE_AND_WAIT)
    public static boolean composeDefaults(final CWorkingArea workingArea) {
        return composeInternal(workingArea, false);
    }

    private static boolean composeInternal(final CWorkingArea workingArea, final boolean preserveCurrentDividers) {
        if (workingArea == null) {
            return false;
        }
        final CControl control = workingArea.getControl();
        if (control == null) {
            return false;
        }
        final Map<WorkingAreaLocation, List<ContentPaneDockable>> byRegion = collectByRegion(control, workingArea);
        if (byRegion == null) {
            return false;
        }
        final Map<Long, Double> preservedDividers = preserveCurrentDividers ? captureDividers(workingArea) : null;
        return deployTree(control, workingArea, byRegion, preservedDividers);
    }

    /**
     * The pre-arrival entry point for {@code ContentPaneView.addView}: dividers captured from the canonical tree BEFORE
     * the raw framework ask for the arriving dockable runs - once that ask has touched a non-canonical tree, node ids
     * can name splits in another arrangement and must not be trusted. An empty map means "use the RATIO defaults".
     */
    static boolean compose(final CWorkingArea workingArea, final Map<Long, Double> preservedDividers) {
        if (workingArea == null) {
            return false;
        }
        final CControl control = workingArea.getControl();
        if (control == null) {
            return false;
        }
        final Map<WorkingAreaLocation, List<ContentPaneDockable>> byRegion = collectByRegion(control, workingArea);
        if (byRegion == null) {
            return false;
        }
        return deployTree(control, workingArea, byRegion, preservedDividers);
    }

    /**
     * The visible region-addressed views of the working area, grouped by region; {@code null} if any visible dockable
     * of that area lies outside the region contract (so the whole area is left to the framework's own placement).
     */
    private static Map<WorkingAreaLocation, List<ContentPaneDockable>> collectByRegion(final CControl control,
            final CWorkingArea workingArea) {
        final Map<WorkingAreaLocation, List<ContentPaneDockable>> byRegion = ILockCollectionFactory.getInstance(false)
                .newLinkedMap();
        for (int i = 0; i < control.getCDockableCount(); i++) {
            final CDockable cdockable = control.getCDockable(i);
            if (cdockable == null) {
                continue;
            }
            if (cdockable.getWorkingArea() != workingArea) {
                continue;
            }
            if (!cdockable.isVisible()) {
                continue;
            }
            if (cdockable.getExtendedMode() != ExtendedMode.NORMALIZED) {
                //a minimized/externalized/maximized view lives in another station; putting it into this tree would
                //drag it out of that station on the next arrival
                continue;
            }
            if (!(cdockable instanceof ContentPaneDockable)) {
                return null;
            }
            final ContentPaneDockable viewDockable = (ContentPaneDockable) cdockable;
            final IWorkingAreaLocation location = viewDockable.getLocation();
            if (!(location instanceof WorkingAreaLocation)) {
                return null;
            }
            final WorkingAreaLocation region = (WorkingAreaLocation) location;
            List<ContentPaneDockable> views = byRegion.get(region);
            if (views == null) {
                views = new ArrayList<>();
                byRegion.put(region, views);
            }
            views.add(viewDockable);
        }
        if (byRegion.isEmpty()) {
            return null;
        }
        return byRegion;
    }

    /**
     * Builds the canonical tree for the grouped views and deploys it in one {@code dropTree} call: every split node an
     * earlier incremental arrangement left behind is replaced, never composed against.
     */
    private static boolean deployTree(final CControl control, final CWorkingArea workingArea,
            final Map<WorkingAreaLocation, List<ContentPaneDockable>> byRegion,
            final Map<Long, Double> preservedDividers) {
        for (final List<ContentPaneDockable> views : byRegion.values()) {
            views.sort(TAB_ORDER);
        }
        final DockableSplitDockTree tree = new DockableSplitDockTree();
        final CDockable focused = control.getFocusedCDockable();
        final Dockable focusedInternal = focused == null ? null : internOf(focused);
        final Map<WorkingAreaLocation, DockableSplitDockTree.Key> leaves = ILockCollectionFactory.getInstance(false)
                .newLinkedMap();
        for (final Map.Entry<WorkingAreaLocation, List<ContentPaneDockable>> entry : byRegion.entrySet()) {
            final Dockable selected = selectedInRegion(workingArea, entry.getValue(), focusedInternal);
            leaves.put(entry.getKey(), leafOf(tree, entry.getKey(), entry.getValue(), selected));
        }
        final DockableSplitDockTree.Key root = rootOf(tree, leaves, preservedDividers);
        if (root == null) {
            return false;
        }
        tree.root(root);
        workingArea.getStation().dropTree(tree);
        for (final List<ContentPaneDockable> views : byRegion.values()) {
            for (final ContentPaneDockable viewDockable : views) {
                if (!viewDockable.isVisible()) {
                    viewDockable.setVisible(true);
                }
            }
        }
        return true;
    }

    /**
     * The dockable the user currently sees in its region's leaf, so a re-composition does not switch every other
     * region back to its first tab. Each region leaf is a nested dock station when it carries tabs; the front dockable
     * of that station (or the single dockable, when it does not) names the active tab. Only the globally focused view
     * being preserved made every non-focused region jump back to its first sorted tab.
     *
     * @return the internal dockable of the region's current tab, or {@code null} to let {@code leafOf} pick its first
     *         sorted one.
     */
    private static Dockable selectedInRegion(final CWorkingArea workingArea, final List<ContentPaneDockable> views,
            final Dockable focusedInternal) {
        final SplitDockStation station = workingArea.getStation();
        for (final ContentPaneDockable viewDockable : views) {
            final Leaf leaf = leafContaining(station.getRoot(), viewDockable.intern());
            if (leaf == null) {
                continue;
            }
            final Dockable leafDockable = leaf.getDockable();
            if (leafDockable == null) {
                continue;
            }
            final DockStation nested = leafDockable.asDockStation();
            final Dockable front = nested == null ? leafDockable : nested.getFrontDockable();
            if (front != null && belongsToRegion(front, views)) {
                return front;
            }
        }
        if (focusedInternal != null && belongsToRegion(focusedInternal, views)) {
            return focusedInternal;
        }
        return null;
    }

    /**
     * The leaf that holds {@code member}, searching the nested station of tabbed leaves too: the framework's own
     * {@code Root.getLeaf} only matches the leaf's displayed dockable, never a hidden tab, which made the first sorted
     * view decide the selected tab of every multi-tab region.
     */
    private static Leaf leafContaining(final SplitNode node, final Dockable member) {
        if (node == null) {
            return null;
        }
        if (node instanceof Root) {
            return leafContaining(((Root) node).getChild(), member);
        }
        if (node instanceof Node) {
            final Node split = (Node) node;
            final Leaf fromLeft = leafContaining(split.getLeft(), member);
            return fromLeft != null ? fromLeft : leafContaining(split.getRight(), member);
        }
        if (node instanceof Leaf) {
            final Leaf leaf = (Leaf) node;
            if (leafHolds(leaf, member)) {
                return leaf;
            }
        }
        return null;
    }

    private static boolean leafHolds(final Leaf leaf, final Dockable member) {
        final Dockable top = leaf.getDockable();
        if (top == null) {
            return false;
        }
        if (sameDockable(top, member)) {
            return true;
        }
        final DockStation nested = top.asDockStation();
        if (nested == null) {
            return false;
        }
        for (int i = 0; i < nested.getDockableCount(); i++) {
            if (sameDockable(nested.getDockable(i), member)) {
                return true;
            }
        }
        return false;
    }

    private static boolean belongsToRegion(final Dockable candidate, final List<ContentPaneDockable> views) {
        final String candidateId = uniqueIdOf(candidate);
        if (candidateId == null) {
            return false;
        }
        for (final ContentPaneDockable viewDockable : views) {
            if (candidateId.equals(viewDockable.getUniqueId())) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameDockable(final Dockable first, final Dockable second) {
        if (first == second) {
            return true;
        }
        final String firstId = uniqueIdOf(first);
        return firstId != null && firstId.equals(uniqueIdOf(second));
    }

    private static String uniqueIdOf(final Dockable dockable) {
        if (dockable instanceof CommonDockable) {
            final CDockable common = ((CommonDockable) dockable).getDockable();
            if (common instanceof ContentPaneDockable) {
                return ((ContentPaneDockable) common).getUniqueId();
            }
        }
        return null;
    }


    /**
     * The internal representation of a dockable, if it belongs to this module's view dockables; used only to keep the
     * currently focused view the selected tab of its region.
     */
    private static Dockable internOf(final CDockable dockable) {
        if (dockable instanceof ContentPaneDockable) {
            return ((ContentPaneDockable) dockable).intern();
        }
        return null;
    }

    private static DockableSplitDockTree.Key leafOf(final DockableSplitDockTree tree, final WorkingAreaLocation region,
            final List<ContentPaneDockable> views, final Dockable selectedAnchor) {
        final Dockable[] dockables = new Dockable[views.size()];
        Dockable selected = null;
        for (int i = 0; i < views.size(); i++) {
            dockables[i] = views.get(i).intern();
            if (selectedAnchor != null && sameDockable(dockables[i], selectedAnchor)) {
                selected = dockables[i];
            }
        }
        if (selected == null) {
            selected = dockables[0];
        }
        return tree.put(dockables, selected, leafIdOf(region));
    }

    private static long leafIdOf(final WorkingAreaLocation region) {
        switch (region) {
        case North:
            return WorkingAreaLocation.LEAF_NORTH;
        case South:
            return WorkingAreaLocation.LEAF_SOUTH;
        case West:
            return WorkingAreaLocation.LEAF_WEST;
        case East:
            return WorkingAreaLocation.LEAF_EAST;
        case Center:
            return -1;
        default:
            throw new IllegalStateException("Unhandled working area region: " + region);
        }
    }

    /**
     * Dividers read off the CURRENT station tree, for each of OUR split node ids, but only when the current tree's
     * topology is the canonical shape for the visible region views (same node ids/orientations, same leaf groups). A
     * raw interim tree - a side asked before the centre, a region wrapped around an existing one - can carry the same
     * node ids in another arrangement with another ratio (measured 2026-12-20: a raw east ask wrote NODE_EAST=0.7 into
     * a tree the composer's inner east split reads as 0.6, making the composed layout depend on arrival order again).
     * On a shape mismatch this answers the empty map, i.e. the RATIO defaults, and a user's moved divider is preserved
     * by capturing BEFORE the raw ask ({@code ContentPaneView.addView}).
     */
    static Map<Long, Double> captureDividers(final CWorkingArea workingArea) {
        final Map<Long, Double> none = ILockCollectionFactory.getInstance(false).newLinkedMap();
        final CControl control = workingArea.getControl();
        if (control == null) {
            return none;
        }
        final Map<WorkingAreaLocation, List<ContentPaneDockable>> byRegion = collectByRegion(control, workingArea);
        if (byRegion == null || byRegion.isEmpty()) {
            return none;
        }
        final DockableSplitDockTree expected = buildShapeTree(byRegion);
        final SplitDockStation station = workingArea.getStation();
        if (!sameShape(station.getRoot().getChild(), expected.getRoot(), expected)) {
            return none;
        }
        final Map<Long, Double> dividers = ILockCollectionFactory.getInstance(false).newLinkedMap();
        collectDividers(station.getRoot(), dividers);
        return dividers;
    }

    private static DockableSplitDockTree buildShapeTree(
            final Map<WorkingAreaLocation, List<ContentPaneDockable>> byRegion) {
        final DockableSplitDockTree tree = new DockableSplitDockTree();
        final Map<WorkingAreaLocation, DockableSplitDockTree.Key> leaves = ILockCollectionFactory.getInstance(false)
                .newLinkedMap();
        for (final Map.Entry<WorkingAreaLocation, List<ContentPaneDockable>> entry : byRegion.entrySet()) {
            leaves.put(entry.getKey(), leafOf(tree, entry.getKey(), entry.getValue(), null));
        }
        final DockableSplitDockTree.Key root = rootOf(tree, leaves, null);
        if (root != null) {
            tree.root(root);
        }
        return tree;
    }

    private static boolean sameShape(final SplitNode current, final DockableSplitDockTree.Key expected,
            final DockableSplitDockTree tree) {
        if (expected == null) {
            return current == null;
        }
        if (current == null) {
            return false;
        }
        if (tree.isDockable(expected)) {
            if (!(current instanceof Leaf)) {
                return false;
            }
            return sameLeafGroup((Leaf) current, tree.getDockables(expected));
        }
        if (!(current instanceof Node) || !tree.isNode(expected)) {
            return false;
        }
        final Node node = (Node) current;
        if (node.getId() != expected.getNodeId()) {
            return false;
        }
        if ((node.getOrientation() == Orientation.HORIZONTAL) != tree.isHorizontal(expected)) {
            return false;
        }
        return sameShape(node.getLeft(), tree.getLeft(expected), tree)
                && sameShape(node.getRight(), tree.getRight(expected), tree);
    }

    private static boolean sameLeafGroup(final Leaf leaf, final Dockable[] expected) {
        final List<String> currentIds = leafTabIds(leaf);
        final List<String> expectedIds = new ArrayList<>();
        for (final Dockable dockable : expected) {
            final String id = uniqueIdOf(dockable);
            if (id != null) {
                expectedIds.add(id);
            }
        }
        Collections.sort(currentIds);
        Collections.sort(expectedIds);
        return currentIds.equals(expectedIds);
    }

    private static List<String> leafTabIds(final Leaf leaf) {
        final List<String> ids = new ArrayList<>();
        final Dockable top = leaf.getDockable();
        if (top == null) {
            return ids;
        }
        final DockStation nested = top.asDockStation();
        if (nested == null) {
            final String id = uniqueIdOf(top);
            if (id != null) {
                ids.add(id);
            }
        } else {
            for (int i = 0; i < nested.getDockableCount(); i++) {
                final String id = uniqueIdOf(nested.getDockable(i));
                if (id != null) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    private static void collectDividers(final SplitNode node, final Map<Long, Double> dividers) {
        if (node instanceof Root) {
            collectDividers(((Root) node).getChild(), dividers);
        } else if (node instanceof Node) {
            final Node split = (Node) node;
            if (isCanonicalNode(split)) {
                final double divider = split.getDivider();
                if (divider > 0.0 && divider < 1.0) {
                    dividers.put(Long.valueOf(split.getId()), Double.valueOf(divider));
                }
            }
            collectDividers(split.getLeft(), dividers);
            collectDividers(split.getRight(), dividers);
        }
    }

    private static boolean isCanonicalNode(final Node split) {
        final long id = split.getId();
        if (id == WorkingAreaLocation.NODE_NORTH || id == WorkingAreaLocation.NODE_SOUTH) {
            return split.getOrientation() == Orientation.VERTICAL;
        }
        if (id == WorkingAreaLocation.NODE_WEST || id == WorkingAreaLocation.NODE_EAST) {
            return split.getOrientation() == Orientation.HORIZONTAL;
        }
        return false;
    }

    private static double dividerOf(final Map<Long, Double> preservedDividers, final long nodeId,
            final double defaultDivider) {
        if (preservedDividers != null) {
            final Double saved = preservedDividers.get(Long.valueOf(nodeId));
            if (saved != null && saved.doubleValue() > 0.0 && saved.doubleValue() < 1.0) {
                return saved.doubleValue();
            }
        }
        return defaultDivider;
    }

    /**
     * The vertical outer splits and the horizontal middle row of the BorderLayout regions. Every ratio is the region's
     * fraction of the working area along its axis (the same contract {@link WorkingAreaLocation} documents): strips
     * keep their share, the centre gets what remains, and a side alone along an empty axis fills that axis (as
     * BorderLayout's EAST/WEST do when no CENTER is present).
     */
    private static DockableSplitDockTree.Key rootOf(final DockableSplitDockTree tree,
            final Map<WorkingAreaLocation, DockableSplitDockTree.Key> leaves,
            final Map<Long, Double> preservedDividers) {
        final DockableSplitDockTree.Key north = leaves.get(WorkingAreaLocation.North);
        final DockableSplitDockTree.Key south = leaves.get(WorkingAreaLocation.South);
        final DockableSplitDockTree.Key west = leaves.get(WorkingAreaLocation.West);
        final DockableSplitDockTree.Key center = leaves.get(WorkingAreaLocation.Center);
        final DockableSplitDockTree.Key east = leaves.get(WorkingAreaLocation.East);
        final DockableSplitDockTree.Key row = rowOf(tree, west, center, east, preservedDividers);
        if (row == null) {
            if (north == null) {
                return south;
            }
            if (south == null) {
                return north;
            }
            return tree.vertical(north, south,
                    dividerOf(preservedDividers, WorkingAreaLocation.NODE_NORTH, WorkingAreaLocation.RATIO_NORTH
                            / (WorkingAreaLocation.RATIO_NORTH + WorkingAreaLocation.RATIO_SOUTH)),
                    WorkingAreaLocation.NODE_NORTH);
        }
        if (north == null) {
            if (south == null) {
                return row;
            }
            //row is the top element here, its share is everything south does not take
            return tree.vertical(row, south,
                    dividerOf(preservedDividers, WorkingAreaLocation.NODE_SOUTH,
                            1.0 - WorkingAreaLocation.RATIO_SOUTH),
                    WorkingAreaLocation.NODE_SOUTH);
        }
        if (south == null) {
            return tree.vertical(north, row,
                    dividerOf(preservedDividers, WorkingAreaLocation.NODE_NORTH, WorkingAreaLocation.RATIO_NORTH),
                    WorkingAreaLocation.NODE_NORTH);
        }
        final double middleShare = 1.0 - WorkingAreaLocation.RATIO_NORTH - WorkingAreaLocation.RATIO_SOUTH;
        final double restShare = middleShare + WorkingAreaLocation.RATIO_SOUTH;
        final DockableSplitDockTree.Key belowNorth = tree.vertical(row, south,
                dividerOf(preservedDividers, WorkingAreaLocation.NODE_SOUTH, middleShare / restShare),
                WorkingAreaLocation.NODE_SOUTH);
        return tree.vertical(north, belowNorth,
                dividerOf(preservedDividers, WorkingAreaLocation.NODE_NORTH, WorkingAreaLocation.RATIO_NORTH),
                WorkingAreaLocation.NODE_NORTH);
    }

    private static DockableSplitDockTree.Key rowOf(final DockableSplitDockTree tree, final DockableSplitDockTree.Key west,
            final DockableSplitDockTree.Key center, final DockableSplitDockTree.Key east,
            final Map<Long, Double> preservedDividers) {
        if (center == null) {
            if (west == null) {
                return east;
            }
            if (east == null) {
                return west;
            }
            //no centre between two side columns: the row's width belongs to the sides alone
            return tree.horizontal(west, east,
                    dividerOf(preservedDividers, WorkingAreaLocation.NODE_WEST, WorkingAreaLocation.RATIO_WEST
                            / (WorkingAreaLocation.RATIO_WEST + WorkingAreaLocation.RATIO_EAST)),
                    WorkingAreaLocation.NODE_WEST);
        }
        if (west == null) {
            if (east == null) {
                return center;
            }
            //centre gets everything the east column leaves of the row
            return tree.horizontal(center, east,
                    dividerOf(preservedDividers, WorkingAreaLocation.NODE_EAST,
                            1.0 - WorkingAreaLocation.RATIO_EAST),
                    WorkingAreaLocation.NODE_EAST);
        }
        if (east == null) {
            return tree.horizontal(west, center,
                    dividerOf(preservedDividers, WorkingAreaLocation.NODE_WEST, WorkingAreaLocation.RATIO_WEST),
                    WorkingAreaLocation.NODE_WEST);
        }
        //all three columns: west outside, centre and east share the remaining row width
        final double centreShare = 1.0 - WorkingAreaLocation.RATIO_WEST - WorkingAreaLocation.RATIO_EAST;
        final double remainingShare = centreShare + WorkingAreaLocation.RATIO_EAST;
        final DockableSplitDockTree.Key centerAndEast = tree.horizontal(center, east,
                dividerOf(preservedDividers, WorkingAreaLocation.NODE_EAST, centreShare / remainingShare),
                WorkingAreaLocation.NODE_EAST);
        return tree.horizontal(west, centerAndEast,
                dividerOf(preservedDividers, WorkingAreaLocation.NODE_WEST, WorkingAreaLocation.RATIO_WEST),
                WorkingAreaLocation.NODE_WEST);
    }

}
