package de.invesdwin.context.client.swing.jfreechart.util;

import javax.annotation.concurrent.Immutable;

import de.invesdwin.context.integration.retry.Retries;
import de.invesdwin.context.log.Log;
import de.invesdwin.context.log.error.Err;

/**
 * One law for a failed background chart task: a supply that refused is a wait, not a closed chart.
 */
@Immutable
public final class LoadFailures {

    private static final Log LOG = new Log(LoadFailures.class);

    private LoadFailures() {
        //statics only
    }

    public static void handle(final Throwable t, final String what) {
        if (Retries.shouldRetry(t)) {
            LOG.warn("Deferring %s, the supply refused: %s", what, t.getMessage());
        } else {
            Err.process(new RuntimeException("Ignoring, " + what + " might have been closed", t));
        }
    }

}
