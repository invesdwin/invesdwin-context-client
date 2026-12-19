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
     * A tab is sized by its title, and a stack leaf between two tabs of 240-character titles collapses: measured on a
     * colleague's live session 2026-12-19 01:1x, the east stack with two composite-id tabs rendered as an ~18 px sliver
     * although the file recorded a 0.30 split. The tab shows at most this many characters, ellipsised; the full name
     * stays in the body, the hover text and the tooltip. The count is a backstop, not a pixel bound: at 48 characters
     * the text alone measured 291-311 px at Dialog 12 - with TAB_ICON_PX 16 plus tab chrome above the ~306 px
     * 0.30-split east leaf - so the cap sits at 28 (about 180 px of text; the product views now hand their own short
     * @Title/name words, e.g. "Order Details" / "Strategy Details", which stay far below it).
     */
    public static final int TAB_TITLE_MAX_CHARS = 28;

    /**
     * Beyond this many characters the body caption is html-wrapped instead of clipped at the panel edge. Measured at
     * Dialog 12: the widest plain one-liner of 44 characters runs 528 px (44x'W') - over a narrow leaf - while a
     * 24-character worst case stays under 300 px.
     */
    public static final int BODY_WRAP_CHARS = 24;

    private static final String CAPTION_TEXT = "waiting for this view";
    private static final int BORDER_PX = 12;
    private static final int PAD_PX = 14;
    private static final int GAP_PX = 6;
    private static final float MIN_CAPTION_FONT_PX = 9f;

    /** The wrap width for the body caption, in pixels of the panel's centred column. */
    private static final int BODY_WRAP_PX = 320;
    private static final int GLYPH_PX = 28;
    private static final int TAB_ICON_PX = 16;
    private static final float GLYPH_ALPHA = 0.3F;

    private final String placeholderId;
    /**
     * Presentation only. A placeholder id is a real dockable id, and those are often internal composites
     * ({@code TradingChartView - ChartViewImpl - main - INV_PeakSearch - IB}); the label is the word the tab and the
     * hover text show instead. Null means "fall back to the humanised id" - which is all a restored layout can do,
     * since the file names ids and carries no friendly word.
     */
    private volatile String label;
    /**
     * The two surfaces the label is drawn on, kept so a later declaration can restate them. Null until the space's
     * component is built - {@code restateLabel} tolerates that, and the tab is re-stamped by the caller either way.
     */
    private volatile JLabel nameLabel;
    private volatile JPanel spacePanel;

    public PlaceholderView(final String placeholderId) {
        this(placeholderId, null);
    }

    public PlaceholderView(final String placeholderId, final String label) {
        this.placeholderId = placeholderId;
        this.label = label;
    }

    @Override
    public String getId() {
        return placeholderId;
    }

    /**
     * Give the space the friendly word a declaration knows and the layout file did not. False when nothing changed, so
     * the caller can skip re-stamping the tab.
     */
    public boolean restateLabel(final String newLabel) {
        if (newLabel == null || newLabel.equals(label)) {
            return false;
        }
        label = newLabel;
        if (nameLabel != null) {
            nameLabel.setText(bodyText(displayName()));
        }
        if (spacePanel != null) {
            //the same sentence the tab tooltip carries, recomputed from the new label
            Components.setToolTipText(spacePanel, description(), false);
        }
        return true;
    }

    /**
     * The tab shows the human form of the id; the binding key stays the raw id, because that is what
     * {@code ContentPane.showView} matches an arriving view against (the view's own {@code getId()} is the same string).
     * Printing a composite id like {@code TradingChartView - ChartViewImpl - main - INV_PeakSearch - IB} in a tab is an
     * implementation detail the user has nothing to act on - hence the label.
     */
    @Override
    public String getTitle() {
        return capForTab(displayName());
    }

    /**
     * The tab-safe form of a display name: {@link #TAB_TITLE_MAX_CHARS} at most, ellipsised. Public because that
     * transformation is exactly what a cell has to pin, and the cells live in another package.
     */
    public static String capForTab(final String name) {
        if (name == null || name.length() <= TAB_TITLE_MAX_CHARS) {
            return name;
        }
        return name.substring(0, TAB_TITLE_MAX_CHARS - 1) + "\u2026";
    }

    /**
     * The body form of a display name: plain text when short, an html-wrapped block when longer - a clipped
     * 247-character composite id in a 1000-px panel reads as a defect, wrapped it reads as a fact. The wrap width is
     * the html {@code width} attribute, measured to be exactly 320 px at Swing's font scale: the CSS form
     * {@code style='width: 320px'} rendered 416 px - over a narrow leaf. Public for the same reason as
     * {@link #capForTab}.
     */
    public static String bodyText(final String name) {
        if (name == null || name.length() <= BODY_WRAP_CHARS) {
            return name;
        }
        return "<html><body width='" + BODY_WRAP_PX + "'>" + escapeHtml(name) + "</body></html>";
    }

    private static String escapeHtml(final String name) {
        return name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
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
        spacePanel = panel;
        //GridBagLayout with no weights: the grid itself is what gets centred, so the two labels stay adjacent and
        //land in the middle of the reserved space - a stacking layout puts them under the tab strip, and a centred
        //single-slot layout pulls them apart. No filler component, which the binding walker cannot handle.
        panel.setLayout(new GridBagLayout());
        panel.setFocusable(false);
        panel.setBackground(UIManager.getColor("control"));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UIManager.getColor("controlShadow")),
                BorderFactory.createEmptyBorder(BORDER_PX, PAD_PX, BORDER_PX, PAD_PX)));

        final JLabel title = new JLabel(bodyText(displayName()));
        nameLabel = title;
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
        return "Reserved for [" + escapeHtml(displayName()) + "] - it opens as soon as that view is ready (placeholder id "
                + escapeHtml(placeholderId) + ")";
    }

    /**
     * {@code orderDetails} becomes {@code Order Details}: {@code :}, {@code -}, {@code _}, {@code .} and a space are
     * separators, and a camel-case boundary is a word. Only the fallback path uses it - a declaration with a label shows
     * the label - so it is a legibility net, not an identity rule. Public because that transformation is exactly what a
     * cell has to pin, and the cells live in another package.
     */
    public static String displayName(final String placeholderId) {
        final StringBuilder out = new StringBuilder(placeholderId.length() + 8);
        for (int i = 0; i < placeholderId.length(); i++) {
            final char c = placeholderId.charAt(i);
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
            if (Character.isUpperCase(c) && !Character.isUpperCase(placeholderId.charAt(i - 1))) {
                out.append(' ');
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    private String displayName() {
        return label != null ? label : displayName(placeholderId);
    }
}
