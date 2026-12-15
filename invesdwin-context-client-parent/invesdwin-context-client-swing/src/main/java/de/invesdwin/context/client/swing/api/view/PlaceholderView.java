package de.invesdwin.context.client.swing.api.view;

import java.awt.GridLayout;

import javax.annotation.concurrent.ThreadSafe;
import javax.swing.JPanel;
import javax.swing.JTextArea;

@ThreadSafe
public class PlaceholderView extends AView<PlaceholderView, JPanel> {

    /**
     * The id prefix every stand-in declaration in this stack uses - the application's static
     * {@code getPreliminaryRegions()} and the trading app's dynamic pending-view declaration. It is a shared constant
     * because the read side has to recognise those ids without knowing which route declared them: a saved layout keeps
     * the records of stand-ins the real views displaced, and no real view can ever answer to a prefixed id.
     */
    public static final String STAND_IN_PREFIX = "pending:";

    private final String placeholderId;

    public PlaceholderView(final String placeholderId) {
        this.placeholderId = placeholderId;
    }

    @Override
    public String getId() {
        return placeholderId;
    }

    /**
     * @wbp.parser.entryPoint
     */
    @Override
    protected JPanel initComponent() {
        final JPanel panel = new JPanel();
        panel.setLayout(new GridLayout(1, 0, 0, 0));

        final JTextArea textArea = new JTextArea();
        panel.add(textArea);
        textArea.setText("Placeholder: " + this.placeholderId);

        return panel;
    }

    @Override
    public String getTitle() {
        return this.placeholderId;
    }

    @Override
    public String getDockableUniqueId() {
        return this.placeholderId;
    }
}
