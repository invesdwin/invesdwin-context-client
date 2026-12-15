package de.invesdwin.context.client.swing;

import javax.annotation.concurrent.Immutable;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

import de.invesdwin.context.client.swing.layout.WorkingAreaLayoutPersistenceTest;
import de.invesdwin.context.client.swing.layout.WorkingAreaRegionGeometryTest;

@Suite
@SelectClasses({ TestModelViewTest.class, BindingThreadAffinityTest.class,
        WorkingAreaRegionGeometryTest.class, WorkingAreaLayoutPersistenceTest.class })
@Immutable
public class ClientSwingTestSuite {

}
