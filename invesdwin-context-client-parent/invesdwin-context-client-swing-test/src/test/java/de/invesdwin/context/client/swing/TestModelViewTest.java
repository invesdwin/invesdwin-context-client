package de.invesdwin.context.client.swing;

import javax.annotation.concurrent.ThreadSafe;

import org.assertj.swing.fixture.JTextComponentFixture;
import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.api.guiservice.ContentPane;
import de.invesdwin.context.client.swing.api.guiservice.GuiService;
import de.invesdwin.context.client.swing.frame.content.WorkingAreaLocation;
import de.invesdwin.context.client.swing.test.FrameFixtureStub;
import de.invesdwin.context.test.ATest;
import de.invesdwin.context.test.ITestContextSetup;
import de.invesdwin.util.assertions.Assertions;
import de.invesdwin.util.swing.EventDispatchThreadUtil;
import jakarta.inject.Inject;

@ThreadSafe
public class TestModelViewTest extends ATest {

    private TestModelView view;
    @Inject
    private ContentPane contentPane;
    @Inject
    private FrameFixtureStub frameFixtureTestStub;

    @Override
    public void setUpContext(final ITestContextSetup ctx) throws Exception {
        super.setUpContext(ctx);
        ctx.activateBean(TestRichApplication.class);
    }

    @Override
    public void setUp() throws Exception {
        super.setUp();
        view = new TestModelView(new TestModel("Test Model"));
        EventDispatchThreadUtil.invokeAndWait(() -> contentPane.showView(view, WorkingAreaLocation.Center));
    }

    @Test
    public void testBeanBinding() {
        final JTextComponentFixture tf_name = frameFixtureTestStub.getFrameFixture().textBox("name");
        Assertions.assertThat(tf_name.text()).isEqualTo(view.getModel().getName());
        view.getModel().setName("newName");
        GuiService.get().updateAllViews(view);
        Assertions.assertThat(tf_name.text()).isEqualTo(view.getModel().getName());
    }

    @Test
    public void testBeanBindingAgain() {
        final JTextComponentFixture tf_name = frameFixtureTestStub.getFrameFixture().textBox("name");
        Assertions.assertThat(tf_name.text()).isEqualTo(view.getModel().getName());
        view.getModel().setName("newName2");
        GuiService.get().updateAllViews(view);
        Assertions.assertThat(tf_name.text()).isEqualTo(view.getModel().getName());
    }

}
