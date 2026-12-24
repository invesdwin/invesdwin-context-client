package de.invesdwin.context.client.swing.api.view;

import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.concurrent.ThreadSafe;

import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import javax.swing.UIManager;

import de.invesdwin.util.swing.HiDPI;

@ThreadSafe
public class PlaceholderView extends AView<PlaceholderView, JPanel> {

    /**
     * A tab is sized by its title, and a stack leaf between two tabs of 240-character titles collapses: measured on a
     * colleague's live session 2026-12-19 01:1x, the east stack with two composite-id tabs rendered as an ~18 px sliver
     * although the file recorded a 0.30 split. The tab shows at most this many characters, ellipsised; the short name
     * stays in the body and the tooltip carries the full phrase and the technical id. The count is a backstop, not a
     * pixel bound: at 48 characters the text alone measured 291-311 px at Dialog 12 - with TAB_ICON_PX 16 plus tab
     * chrome above the ~306 px 0.30-split east leaf - so the cap sits at 28 (about 180 px of text; a restored slot
     * shows the view's own short title once one was saved, otherwise the deterministic short fallback).
     */
    public static final int TAB_TITLE_MAX_CHARS = 28;

    /**
     * The longest short name the body prints, ellipsised. The body is the readable presentation; the full
     * technical id belongs to the tooltip. 48 characters at Dialog 12 fit in two 320-px wrapped lines, against the
     * ten-line composite dump measured on the colleague's live session.
     */
    public static final int BODY_NAME_MAX_CHARS = 48;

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
    private static final int TOOLTIP_WRAP_PX = 480;
    private static final float GLYPH_ALPHA = 0.3F;

    /** Suffixes that mark a raw id segment as a class name rather than a view title. */
    private static final String[] CLASS_LIKE_SUFFIXES = {"ViewImpl", "View", "Impl", "Panel", "Page", "Frame", "Dialog",
            "Window", "Widget", "Layout", "Model", "Service", "Listener", "Controller", "Factory", "Adapter", "Provider",
            "Builder", "Config", "Settings", "Strategy"};

    private final String placeholderId;
    private final String explicitDisplayName;

    public PlaceholderView(final String placeholderId) {
        this(placeholderId, null);
    }

    /**
     * @param explicitDisplayName the short name saved for this view, or null to derive one from the raw id. The raw id
     *        remains the binding key either way.
     */
    public PlaceholderView(final String placeholderId, final String explicitDisplayName) {
        this.placeholderId = placeholderId;
        this.explicitDisplayName = normaliseExplicitName(explicitDisplayName);
    }

    private static String normaliseExplicitName(final String name) {
        if (name == null) {
            return null;
        }
        final String singleLine = name.replace('\n', ' ').replace('\r', ' ').trim();
        return singleLine.isEmpty() ? null : singleLine;
    }

    /**
     * The saved short title this placeholder carries, or null when it only has the deterministic fallback (or the
     * saved title merely repeated the raw id). A layout save while the slot is still waiting calls this so an autosave
     * during startup does not lose the friendly title before the real view arrives; the derived fallback is never
     * persisted as if it were a view title.
     */
    public String getSavedDisplayName() {
        if (explicitDisplayName != null && !explicitDisplayName.equals(placeholderId)) {
            return explicitDisplayName;
        }
        return null;
    }

    @Override
    public String getId() {
        return placeholderId;
    }

    /**
     * The tab shows the shortest available human form of the view name; the binding key stays the raw id, because that
     * is what {@code ContentPane.showView} matches an arriving view against (the view's own {@code getId()} is the same
     * string). Printing a composite id like
     * {@code TradingChartView - ChartViewImpl - main - INV_PeakSearch - IB} in a tab is an implementation detail the
     * user has nothing to act on - hence the label; the tooltip keeps the whole id.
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
     * The body-safe short name: {@link #BODY_NAME_MAX_CHARS} at most, ellipsised. Public for the same reason as
     * {@link #capForTab}.
     */
    public static String capForBody(final String name) {
        if (name == null || name.length() <= BODY_NAME_MAX_CHARS) {
            return name;
        }
        return name.substring(0, BODY_NAME_MAX_CHARS - 1) + "\u2026";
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
        //the fixed-width html body centres its text explicitly: an unaligned body lays the wrapped name out from the
        //left edge, while the glyph and caption around it centre on the panel - measured at a 320 px column, the name's
        //ink centre sat 72.5 px left of the label centre in the live chart placeholder
        return "<html><body width='" + BODY_WRAP_PX + "'><div align='center'>" + escapeHtml(name) + "</div></body></html>";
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
        //GridBagLayout with no weights: the grid itself is what gets centred, so the two labels stay adjacent and
        //land in the middle of the reserved space - a stacking layout puts them under the tab strip, and a centred
        //single-slot layout pulls them apart. No filler component, which the binding walker cannot handle.
        panel.setLayout(new GridBagLayout());
        panel.setFocusable(false);
        panel.setBackground(UIManager.getColor("control"));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(UIManager.getColor("controlShadow")),
                BorderFactory.createEmptyBorder(BORDER_PX, PAD_PX, BORDER_PX, PAD_PX)));

        final JLabel title = new JLabel(bodyText(capForBody(displayName())));
        title.setFocusable(false);
        title.setHorizontalAlignment(SwingConstants.CENTER);
        title.setForeground(UIManager.getColor("Label.foreground"));
        //the short name is the primary ink of the reservation: bold at the theme's own size gives the eye a name to
        //land on without turning the quiet placeholder into a headline; the caption stays smaller and italic below it
        title.setFont(title.getFont().deriveFont(Font.BOLD));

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

        //no hover text on the reserved space body: the tooltip belongs to the pane title, so hovering inside the empty
        //box does not pop a long technical id over the area the user is trying to read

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
     * The tab hover text, and nothing on the reserved-space body: the tooltip belongs to the pane title. This is the
     * channel for the whole phrase, because a placeholder is the only view in this stack whose visible label is
     * deliberately an abbreviation of what will arrive: the chain is live under the theme this application installs
     * ({@code ContentPaneView} feeds {@code setTitleToolTip} from this method, and in the vendored framework
     * {@code CombinedStackDockComponent.setTooltipAt} hands it to {@code BaseTabComponent.setToolTipText}, which sets
     * it on the tab and on its overflow menu).
     */
    @Override
    public String getDescription() {
        return description();
    }

    private String description() {
        //html with explicit line breaks and a bounded body width: the framework hands this string straight to
        //setToolTipText, and Swing only honours line breaks and wrapping inside HTML - plain newlines vanished live and
        //the long composite id stretched across the screen. The display name and raw id stay separate lines so the
        //title can be scanned first and the support id read second.
        return "<html><body width='" + TOOLTIP_WRAP_PX + "'><b>Reserved for [" + escapeHtml(displayName()) + "]</b><br>"
                + "It opens as soon as that view is ready.<br>Placeholder id: <code>" + escapeHtml(placeholderId)
                + "</code></body></html>";
    }

    /**
     * The deterministic fallback short name when no saved view title is available. Separators and camel-case
     * boundaries become words; class-name segments ({@code ...View}, {@code ...Impl}, {@code ...Model}, ...) and
     * technical identity segments ({@code INV_...}, broker ids, bracketed ids) are skipped; a concatenated model name
     * plus title whose humanised edge phrase repeats is collapsed ({@code Order Details Points Of Interest Order
     * Details} becomes {@code Order Details}); and a single class-like id such as {@code TradeAlertsView} loses its
     * {@code View} suffix ({@code Trade Alerts}). Public because that transformation is exactly what a cell has to pin,
     * and the cells live in another package.
     */
    public static String displayName(final String placeholderId) {
        final List<String> segments = splitOnCompositeSeparator(placeholderId);
        if (segments.isEmpty()) {
            return "";
        }
        if (segments.size() == 1) {
            final String single = segments.get(0);
            if (isClassName(single)) {
                return stripViewSuffix(humanise(single));
            }
            return humanise(single);
        }
        String firstClassName = null;
        for (final String segment : segments) {
            if (isClassName(segment)) {
                if (firstClassName == null) {
                    firstClassName = segment;
                }
                continue;
            }
            if (isTechnicalSegment(segment)) {
                continue;
            }
            return collapseRepeatedEdges(humanise(segment));
        }
        if (firstClassName != null) {
            return stripViewSuffix(humanise(firstClassName));
        }
        return humanise(placeholderId);
    }

    private static List<String> splitOnCompositeSeparator(final String id) {
        final List<String> segments = new ArrayList<>();
        int start = 0;
        while (start <= id.length()) {
            final int separator = id.indexOf(" - ", start);
            final String part = separator < 0 ? id.substring(start) : id.substring(start, separator);
            final String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                segments.add(trimmed);
            }
            if (separator < 0) {
                break;
            }
            start = separator + 3;
        }
        return segments;
    }

    private static boolean isClassName(final String segment) {
        if (segment.isEmpty() || segment.indexOf(' ') >= 0 || !Character.isUpperCase(segment.charAt(0))) {
            return false;
        }
        for (int i = 0; i < segment.length(); i++) {
            final char c = segment.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '$' && c != '.') {
                return false;
            }
        }
        for (final String suffix : CLASS_LIKE_SUFFIXES) {
            if (segment.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTechnicalSegment(final String segment) {
        boolean hasLowercase = false;
        for (int i = 0; i < segment.length(); i++) {
            if (Character.isLowerCase(segment.charAt(i))) {
                hasLowercase = true;
                break;
            }
        }
        if (!hasLowercase) {
            return true;
        }
        //a title may carry spacing or parentheses; only compact identifier-shaped segments are technical
        if (segment.indexOf(' ') >= 0) {
            return false;
        }
        if (Character.isUpperCase(segment.charAt(0)) && segment.indexOf('_') >= 0) {
            return true;
        }
        for (int i = 0; i < segment.length(); i++) {
            final char c = segment.charAt(i);
            if (c == '[' || c == ']' || c == '{' || c == '}') {
                return true;
            }
        }
        return false;
    }

    private static String collapseRepeatedEdges(final String humanised) {
        final String[] words = humanised.split(" ");
        for (int count = words.length / 2; count >= 2; count--) {
            boolean repeated = true;
            for (int i = 0; i < count; i++) {
                if (!words[i].equals(words[words.length - count + i])) {
                    repeated = false;
                    break;
                }
            }
            if (repeated) {
                final StringBuilder out = new StringBuilder();
                for (int i = 0; i < count; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    out.append(words[i]);
                }
                return out.toString();
            }
        }
        return humanised;
    }

    private static String stripViewSuffix(final String humanised) {
        if (humanised.endsWith(" View")) {
            return humanised.substring(0, humanised.length() - " View".length());
        }
        return humanised;
    }

    private static String humanise(final String value) {
        final StringBuilder out = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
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
            if (Character.isUpperCase(c) && !Character.isUpperCase(value.charAt(i - 1))) {
                out.append(' ');
            }
            out.append(c);
        }
        return out.toString().trim();
    }

    private String displayName() {
        final String saved = getSavedDisplayName();
        if (saved != null) {
            return saved;
        }
        return displayName(placeholderId);
    }
}
