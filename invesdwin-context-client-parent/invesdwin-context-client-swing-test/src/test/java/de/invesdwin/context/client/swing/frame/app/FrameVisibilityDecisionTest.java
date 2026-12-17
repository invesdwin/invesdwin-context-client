package de.invesdwin.context.client.swing.frame.app;

import javax.annotation.concurrent.NotThreadSafe;

import org.junit.jupiter.api.Test;

import de.invesdwin.context.client.swing.api.RichApplicationSupport;
import de.invesdwin.context.client.swing.frame.app.RichApplicationStartupHook.FrameVisibility;
import de.invesdwin.util.assertions.Assertions;

/**
 * The two application flags that decide when the main frame appears, as one truth table. They used to be two separate
 * conditions at two different points of the startup hook, which is why the combination was never pinned: an application
 * that shows the frame during startup is also an application whose "hide on startup" path still runs afterwards, and the
 * interaction is the behaviour.
 * <p>
 * The early flag wins over hide-on-startup by construction rather than by an extra condition: {@code
 * DelegateRichApplication.showMainFrame} returns as soon as the frame is visible (DelegateRichApplication:150-152), so
 * the late path cannot un-show or double-show an early frame, and {@code showMainFrameDone} fires once.
 */
@NotThreadSafe
public class FrameVisibilityDecisionTest {

    @Test
    public void theEarlyFlagWinsWhicheverWayHideOnStartupReads() {
        Assertions.assertThat(RichApplicationStartupHook.frameVisibilityFor(true, true))
                .as("an application that asks for the skeleton on screen gets it even though it also hides on startup")
                .isSameAs(FrameVisibility.DURING_STARTUP);
        Assertions.assertThat(RichApplicationStartupHook.frameVisibilityFor(true, false))
                .isSameAs(FrameVisibility.DURING_STARTUP);
    }

    @Test
    public void theOldTwoAnswersStillApplyWithoutTheEarlyFlag() {
        Assertions.assertThat(RichApplicationStartupHook.frameVisibilityFor(false, false))
                .as("no early skeleton and no hide: shown after the startup hooks, as before this change")
                .isSameAs(FrameVisibility.AFTER_STARTUP);
        Assertions.assertThat(RichApplicationStartupHook.frameVisibilityFor(false, true))
                .as("hidden until a view opens it - the strategy-driven frame of the blocking design")
                .isSameAs(FrameVisibility.UNTIL_A_VIEW_OPENS);
    }

    @Test
    public void theDefaultDelegateKeepsTheBehaviourItHadBefore() {
        final RichApplicationSupport support = new RichApplicationSupport();
        Assertions.assertThat(support.isShowMainFrameDuringStartup())
                .as("nothing changes for an application that does not opt in").isFalse();
        Assertions.assertThat(RichApplicationStartupHook.frameVisibilityFor(support.isShowMainFrameDuringStartup(),
                support.isHideMainFrameOnStartup()))
                .as("the support defaults land on the same answer the single old if (!hide) produced")
                .isSameAs(FrameVisibility.AFTER_STARTUP);
    }

}
