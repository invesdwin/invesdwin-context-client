package de.invesdwin.context.client.swing.api.view;

import java.awt.Font;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;

import javax.annotation.concurrent.ThreadSafe;

import de.invesdwin.util.swing.Components;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Icon;
import javax.swing.SwingConstants;
import javax.swing.UIManager;

import de.invesdwin.util.swing.HiDPI;

@ThreadSafe
public class PlaceholderView extends AView<PlaceholderView, JPanel> {

    /**
     * The id prefix every placeholder declaration in this stack uses - the application's static
     * {@code IRichApplication.getPendingRegions()} and the trading app's dynamic pending-view declaration. It is a shared constant
     * because the read side has to recognise those ids without knowing which route declared them: a saved layout keeps
     * the records of placeholders the real views displaced, and no real view can ever answer to a prefixed id.
     */
    public static final String PLACEHOLDER_PREFIX = "pending:";

    private static final String CAPTION_TEXT = "waiting for this view";
    private static final int BORDER_PX = 12;
    private static final int PAD_PX = 14;
    private static final int GAP_PX = 6;
    private static final float MIN_CAPTION_FONT_PX = 9f;
    private static final int GLYPH_PX = 28;
    private static final int TAB_ICON_PX = 16;
    private static final float GLYPH_ALPHA = 0.3F;

    private final String placeholderId;

    public PlaceholderView(final String placeholderId) {
        this.placeholderId = placeholderId;
    }

    /**
     * The one spelling of a placeholder id, and the line between the two names this stack uses.
     * <p>
     * The <b>key</b> is what an application declares and what an arriving view announces - a bare name, the view's id
     * constant or its model's {@code @Title} ({@code PendingRegion.getPlaceholderKey()},
     * {@code AView.getPlaceholderKey()}). The <b>id</b> is the framework identity, always {@code PLACEHOLDER_PREFIX +
     * key}, and it is the only form {@code findView}, the visible-view map and {@code layout.xml} ever see. A key is
     * never a dockable id (a real view's id is a model-derived composite), and an id is never something an application
     * composes by hand: a literal "pending:" typed in a product is a bridge that breaks silently when the constant
     * moves - the space is still declared, it simply stops matching.
     */
    public static String placeholderId(final String placeholderKey) {
        return PLACEHOLDER_PREFIX + placeholderKey;
    }

    @Override
    public String getId() {
        return placeholderId;
    }

    /**
     * The tab shows the human form of the id; the binding key stays the raw id, because that is what
     * {@code ContentPane.showView} matches a restored or displaced placeholder against. Printing {@code pending:chart} in
     * a tab is an implementation detail the user has nothing to act on.
     */
    @Override
    public String getTitle() {
        return displayName();
    }

    @Override
    public String getDockableUniqueId() {
        return placeholderId;
    }

    /**
     * A reserved space, drawn as one: centred, quiet, inert. It used to be an editable {@code JTextArea} reading
     * {@code Placeholder: <id>} - a component that could take focus, swallow keystrokes aimed at the view that owns the
     * region, and look like a debugging dump.
     * <p>
     * Two constraints of this stack shape the implementation, and both were learned by breaking it rather than by
     * reading it first: {@code GeneratedBindingGroup.bind} walks a view's component tree and throws
     * {@code UnknownArgumentException: Unknown Class} for a component it cannot bind - which rules out a wrapper
     * container for the vertical stacking (the stacking and the centring are the panel's own {@code GridBagLayout} and its
     * constraints, which are not components) - and it treats a
     * {@code name} on a component as a binding target, so setting one here turned an innocuous panel into a binding
     * failure. The labels therefore carry no names; a cell finds them by type.
     *
     * @wbp.parser.entryPoint
     */
    @Override
    protected JPanel initComponent() {
        final JPanel panel = new JPanel();
        //GridBagLayout with no weights: the grid itself is what gets centred, so the two labels stay adjacent and
        //land in the middle of the reserved space - a stacking layout puts them under the tab strip, and a centred
        //single-slot layout pulls them apart. No filler component, which the binding walker cannot handle.
        panel.setLayout(new GridBagLayout());
        panel.setFocusable(false);
        panel.setBackground(UIManager.getColor("control"));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UIManager.getColor("controlShadow")),
                BorderFactory.createEmptyBorder(BORDER_PX, PAD_PX, BORDER_PX, PAD_PX)));

        final JLabel title = new JLabel(displayName());
        title.setFocusable(false);
        title.setHorizontalAlignment(SwingConstants.CENTER);
        title.setForeground(UIManager.getColor("Label.foreground"));

        final JLabel caption = new JLabel(CAPTION_TEXT);
        caption.setFocusable(false);
        caption.setHorizontalAlignment(SwingConstants.CENTER);
        //clamped by hand rather than through the JDK helper the house style replaces with its own Doubles/Integers
        //wrappers - and a cast to satisfy them would be noisier than these two lines
        float captionSize = title.getFont().getSize2D() - 1f;
        if (captionSize < MIN_CAPTION_FONT_PX) {
            captionSize = MIN_CAPTION_FONT_PX;
        }
        caption.setFont(title.getFont().deriveFont(Font.ITALIC, captionSize));
        //the same ink as the name above it: the quietness of a placeholder comes from the glyph, the size and the
        //italic, not from faded text - disabledForeground rendered as near-white against the station's own panel
        //colour, which read as a disabled control rather than as a reserved space.
        caption.setForeground(UIManager.getColor("Label.foreground"));

        //hover text on the reserved space itself, not only on its tab: a user who sees an empty box asks what it is
        //for, and the answer is the same sentence the tab tooltip carries
        Components.setToolTipText(panel, description(), false);

        //the glyph says "this space is kept" before any word is read. Outline, at the house's quiet alpha - not a
        //spinner: there is no TaskInfo behind a placeholder, so a moving graphic would claim progress that does not exist.
        final JLabel glyph = new JLabel(PlaceholderViewIcons.SCHEDULE.newIcon(HiDPI.scale(GLYPH_PX), GLYPH_ALPHA));
        glyph.setFocusable(false);
        glyph.setHorizontalAlignment(SwingConstants.CENTER);

        final GridBagConstraints at = new GridBagConstraints();
        at.gridx = 0;
        at.gridy = 0;
        at.anchor = GridBagConstraints.CENTER;
        panel.add(glyph, at);
        at.gridy = 1;
        at.insets = new Insets(GAP_PX * 2, 0, 0, 0);
        panel.add(title, at);
        at.gridy = 2;
        at.insets = new Insets(GAP_PX, 0, 0, 0);
        panel.add(caption, at);

        return panel;
    }

    /**
     * The tab icon: the same quiet glyph, at tab scale. The framework draws this from {@code view.getIcon()} when it
     * builds the dockable, and the resource-bundle route it would otherwise use ({@code View.icon}) is as unused here
     * as {@code View.description} is, so this is the only way a placeholder can look different from a real tab.
     */
    @Override
    public Icon getIcon() {
        return PlaceholderViewIcons.SCHEDULE.newIcon(HiDPI.scale(TAB_ICON_PX), GLYPH_ALPHA);
    }

    /**
     * The hover text - on the tab AND on the space itself. This is the channel for the whole phrase, because a placeholder
     * is the only view in this stack whose visible label is deliberately an abbreviation of what will arrive: the chain
     * is live under the theme this application installs ({@code ContentPaneView} feeds {@code setTitleToolTip} from
     * this method, and in the vendored framework {@code CombinedStackDockComponent.setTooltipAt} hands it to
     * {@code BaseTabComponent.setToolTipText}, which sets it on the tab and on its overflow menu).
     */
    @Override
    public String getDescription() {
        return description();
    }

    private String description() {
        //one line, not three: the framework hands this string straight to setToolTipText, and Swing only honours
        //line breaks inside HTML - measured live, the newlines simply vanished and the sentences ran into each other.
        //The panel tooltip goes through Components.setToolTipText, which does html-ify, so both surfaces get the
        //same text without either depending on markup here.
        return "Reserved for [" + displayName() + "] - it opens as soon as that view is ready (placeholder id "
                + placeholderId + ")";
    }

    /**
     * {@code pending:orderDetails} becomes {@code Order Details}: the prefix is an internal marker; {@code :},
     * {@code -}, {@code _}, {@code .} and a space are separators; and a camel-case boundary is a word. Public because
     * that transformation is exactly what a cell has to pin, and the cells live in another package.
     */

    public static String displayName(final String placeholderId) {
        final String stripped = placeholderId.startsWith(PLACEHOLDER_PREFIX)
                ? placeholderId.substring(PLACEHOLDER_PREFIX.length())
                : placeholderId;
        final StringBuilder out = new StringBuilder(stripped.length() + 8);
        for (int i = 0; i < stripped.length(); i++) {
            final char c = stripped.charAt(i);
            if (c == ':' || c == '-' || c == '_' || c == '.' || c == ' ') {
                if (out.length() > 0 && out.charAt(out.length() - 1) != ' ') {
                    out.append(' ');
                }
                continue;
            }
            final boolean wordStart = out.length() == 0 || out.charAt(out.length() - 1) == ' ';
            if (wordStart) {
                out.append(Character.toUpperCase(c));
                continue;
            }
            if (Character.isUpperCase(c) && !Character.isUpperCase(stripped.charAt(i - 1))) {
                out.append(' ');
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    private String displayName() {
        return displayName(placeholderId);
    }
}
