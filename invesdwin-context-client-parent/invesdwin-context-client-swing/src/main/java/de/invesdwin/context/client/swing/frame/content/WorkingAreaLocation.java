package de.invesdwin.context.client.swing.frame.content;

import javax.annotation.concurrent.Immutable;

import bibliothek.gui.dock.common.CLocation;
import bibliothek.gui.dock.common.location.CWorkingAreaLocation;

/**
 * A region of the working area - the BorderLayout-like contract an application places its views into.
 * <p>
 * Two ids name a region and both matter. {@code AbstractTreeLocation.east(double size, long nodeId)} names the split
 * NODE it creates, and the framework generates its own node ids from a clock (a framework-written saved layout carries
 * ids such as {@code 1707682215959} sitting next to the {@code 2} and {@code 4} that our old enum ordinals wrote), so
 * these ids are ours, in a band that generator does not use. The {@code leaf(..)} id names the space inside that node which the views
 * of one region share as tabs; without it a second view asked into the same region splits it again instead of joining
 * it, which is what starved the second view of a pair - measured on this box, two views asked as {@code south(0.25, 2)}
 * came out 182 px and 22 px tall, and the points-of-interest ask {@code east(0, 4)} gave its dockable 22 px of a
 * 1600 px frame.
 * <p>
 * Every region here is asked directly from the working area, and that is deliberate: a location path that nests a
 * second split inside a region does not compose in this fork (measured - the nested east ask kept the full frame width
 * and squeezed the centre instead), so arrangements more complex than "centre plus sides" are not expressible as asks.
 * They are what the saved layout is for: {@code PersistentLayoutManager} applies a written layout tree, which the
 * framework does restore faithfully (verified by the round-trip cells), and a stack of detail panels inside one region
 * is written there rather than asked here.
 * <p>
 * {@link #Center} is the area the side regions leave over, which is why it asks the bare working area. The raw ask
 * alone composes incrementally and therefore depends on arrival order (measured 2026-12-20: asked views-first the
 * centre takes the full width and the sides collapse to 0 px tall); the canonical BorderLayout - centre beside the
 * side columns, strips outside them, in any arrival order - is composed by
 * {@link WorkingAreaRegionLayout#compose(bibliothek.gui.dock.common.CWorkingArea)}. The side node and leaf ids below
 * are the keys the composer writes for those regions; Center asks the bare working area and the composer gives its leaf
 * no region id. A restored layout keeps its own tree and is not re-composed: without a stable id the framework would
 * split the saved centre leaf when a late centre view arrives, so {@link WorkingAreaRegionLayout#centerLocation} finds
 * that leaf in the current tree and asks it directly.
 * <p>
 * Changing an id or a ratio changes the meaning of a previously written {@code layout.xml}; the version recorded by
 * {@code PersistentLayoutManager} is what detects that and falls back to these regions.
 */
@Immutable
public enum WorkingAreaLocation implements IReusingWorkingAreaLocation {

    Center {
        @Override
        public CLocation newLocation(final CWorkingAreaLocation base) {
            //the canonical centre leaf carries no stable id; a restored tree's existing centre leaf is targeted instead,
            //so a late centre view tabs into it rather than splitting the saved leaf
            return WorkingAreaRegionLayout.centerLocation(base);
        }
    },
    North {
        @Override
        public CLocation newLocation(final CWorkingAreaLocation base) {
            return base.north(RATIO_NORTH, NODE_NORTH).leaf(LEAF_NORTH);
        }
    },
    South {
        @Override
        public CLocation newLocation(final CWorkingAreaLocation base) {
            return base.south(RATIO_SOUTH, NODE_SOUTH).leaf(LEAF_SOUTH);
        }
    },
    West {
        @Override
        public CLocation newLocation(final CWorkingAreaLocation base) {
            return base.west(RATIO_WEST, NODE_WEST).leaf(LEAF_WEST);
        }
    },
    East {
        @Override
        public CLocation newLocation(final CWorkingAreaLocation base) {
            return base.east(RATIO_EAST, NODE_EAST).leaf(LEAF_EAST);
        }
    };
    //split node ids - stable across releases, ours by name, in a band the framework's clock-based generator does not
    //use (it stamps ids like 1707682215959)
    public static final long NODE_NORTH = 10_001L;
    public static final long NODE_SOUTH = 10_002L;
    public static final long NODE_WEST = 10_003L;
    public static final long NODE_EAST = 10_004L;

    //leaf ids - the space inside a region that several views of it share as tabs
    public static final long LEAF_NORTH = 20_001L;
    public static final long LEAF_SOUTH = 20_002L;
    public static final long LEAF_WEST = 20_003L;
    public static final long LEAF_EAST = 20_004L;

    //ratios of the working area, as the framework documents them: a number between 0 and 1
    public static final double RATIO_NORTH = 0.25;
    public static final double RATIO_SOUTH = 0.3;
    public static final double RATIO_WEST = 0.25;
    public static final double RATIO_EAST = 0.3;

    @Override
    public int getId() {
        //this id is OUR grouping key (which views belong to one region); it is no longer also a framework node id
        return ordinal();
    }

}
