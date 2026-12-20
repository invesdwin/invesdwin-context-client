package de.invesdwin.context.client.swing.frame.content;

import javax.annotation.concurrent.Immutable;

import bibliothek.gui.dock.common.CLocation;
import bibliothek.gui.dock.common.CWorkingArea;
import bibliothek.gui.dock.common.location.CWorkingAreaLocation;

@Immutable
public interface IReusingWorkingAreaLocation extends IWorkingAreaLocation {

    CLocation newLocation(CWorkingAreaLocation base);

    @Override
    default void setLocation(final ContentPaneDockable dockable, final CWorkingArea workingArea) {
        setLocation(dockable, workingArea, this);
    }

    static void setLocation(final ContentPaneDockable dockable, final CWorkingArea workingArea,
            final IReusingWorkingAreaLocation location) {
        //Deterministic on purpose: the region names both its split node and its leaf, so every view of a region lands in
        //the same leaf and the framework tabs them together there; the previous rule asked
        //CDockable.setLocationsAside(Filter), which searched the FOCUS HISTORY. This single ask still composes
        //incrementally in the framework, so which side of a split an earlier view ends up on depends on the arrival
        //order. WorkingAreaRegionLayout.compose builds the whole canonical BorderLayout tree at once and deploys it,
        //which ContentPaneView uses for region-addressed arrivals while the programmed regions own the arrangement
        //(a restored layout, or a working area holding a view outside the region contract, is left to the framework);
        //addView still issues this single ask first and composes afterwards. This primitive remains for callers that
        //place one dockable on an otherwise arranged station.
        dockable.setLocation(location.newLocation(CLocation.working(workingArea)));
    }

}
