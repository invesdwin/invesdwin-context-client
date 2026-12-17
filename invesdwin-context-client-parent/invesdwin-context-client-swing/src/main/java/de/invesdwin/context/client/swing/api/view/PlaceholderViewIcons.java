package de.invesdwin.context.client.swing.api.view;

import java.awt.Image;
import java.awt.Toolkit;
import java.net.URL;

import javax.annotation.concurrent.Immutable;
import javax.swing.ImageIcon;

import de.invesdwin.util.swing.HiDPI;
import de.invesdwin.util.swing.icon.AlphaImageIcon;

/**
 * The glyph a reserved space is drawn with. The PNG sits next to this class because that is how this stack ships
 * icons - generated from the icon fonts by the test-scope {@code ExportIcons}, loaded through the classloader - and the
 * house applies an alpha to outline glyphs so they read as quiet rather than as content.
 */
@Immutable
public enum PlaceholderViewIcons {

    SCHEDULE("placeholder_schedule.png");

    private final String name;

    PlaceholderViewIcons(final String name) {
        this.name = name;
    }

    public ImageIcon newIcon(final int size, final float alpha) {
        return new AlphaImageIcon(newIcon(size), alpha);
    }

    public ImageIcon newIcon(final int size) {
        final ImageIcon icon = newIcon();
        return new ImageIcon(
                icon.getImage().getScaledInstance(size, size, java.awt.Image.SCALE_SMOOTH));
    }

    public ImageIcon newIcon() {
        return HiDPI.scale(new ImageIcon(newURL()));
    }

    public Image newImage() {
        return Toolkit.getDefaultToolkit().getImage(newURL());
    }

    public URL newURL() {
        final URL resource = PlaceholderViewIcons.class.getResource(name);
        if (resource == null) {
            throw new IllegalArgumentException(name + " not found");
        }
        return resource;
    }

}
