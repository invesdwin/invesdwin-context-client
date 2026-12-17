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
        //the same leaf and the framework tabs them together there. The previous rule asked
        //CDockable.setLocationsAside(Filter), which searches the FOCUS HISTORY - whether two views shared a region then
        //depended on which of them had been focused last, so the arrangement changed with the order the views happened
        //to open in. That was tolerable while strategy initialisation blocked and the open order was fixed; with
        //non-blocking initialisation it is not, and it is the reason the app needed a priority ladder and a
        //setMinimumSize workaround to get the layout it wanted.
        dockable.setLocation(location.newLocation(CLocation.working(workingArea)));
    }

}
