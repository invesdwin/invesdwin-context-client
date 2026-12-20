package de.invesdwin.context.client.swing;

import javax.annotation.concurrent.Immutable;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

import de.invesdwin.context.client.swing.api.guiservice.PlaceholderBindingTest;
import de.invesdwin.context.client.swing.frame.app.FrameVisibilityDecisionTest;
import de.invesdwin.context.client.swing.layout.PendingPlaceholderSkeletonTest;
import de.invesdwin.context.client.swing.layout.RegionLayoutOrderIndependenceTest;
import de.invesdwin.context.client.swing.layout.WorkingAreaLayoutPersistenceTest;
import de.invesdwin.context.client.swing.layout.WorkingAreaRegionGeometryTest;

@Suite
@SelectClasses({ TestModelViewTest.class, BindingThreadAffinityTest.class,
        WorkingAreaRegionGeometryTest.class, WorkingAreaLayoutPersistenceTest.class,
        PendingPlaceholderSkeletonTest.class, RegionLayoutOrderIndependenceTest.class, FrameVisibilityDecisionTest.class,
        PlaceholderBindingTest.class })
@Immutable
public class ClientSwingTestSuite {

}
