package de.invesdwin.context.client.swing.api.guiservice;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import javax.annotation.concurrent.ThreadSafe;

import de.invesdwin.context.client.swing.frame.RichApplicationProperties;
import de.invesdwin.util.lang.Files;

/**
 * The named arrangements of one installation: a layout a user saved under a name, kept next to the automatic
 * {@code layout.xml} in the application's own storage directory. A named layout is the SAME document the automatic
 * save writes - same version stamp, same placeholder records, same restore guards - so everything below is naming,
 * enumeration and deletion; there is no second persistence path to drift.
 * <p>
 * One file per name rather than the framework's own multi-layout block inside a single file
 * ({@code CControl.save(name)/load(name)/delete(name)/layouts()}, which {@code DockFrontend} serialises as
 * {@code <settings><setting name=...>} before {@code <current>}): every guard this lane added is per-File - the version
 * stamp is appended to the document root, the placeholder refusal reads the placeholder elements of the file, and the
 * teardown publish stages beside the target. Those three would each have to learn to address one named block inside a
 * shared document, which costs more than a flat directory of files that also deletes and backs up with the tools the
 * rest of the house already uses.
 */
@ThreadSafe
public final class NamedLayouts {

    /** A named layout is {@code Layout-<name>.xml} in {@link #getDirectory()}. */
    public static final String PREFIX = "Layout-";
    public static final String EXTENSION = ".xml";

    private NamedLayouts() {}

    public static File getDirectory() {
        return RichApplicationProperties.getStorageDirectory();
    }

    /**
     * The file part a user-typed name may become, or null when it may not. A path separator is refused on what the
     * user typed rather than repaired: {@link Files#normalizeFileName(String)} maps {@code /} and {@code \} to
     * letters (measured in the util's own table: {@code ':'->'c', '/'->'s', '\\'->'b', '"'->the last}), so a name
     * carrying one would come back mangled AND collide with the unseparated spelling - "a/b" and "asb" would name the
     * same layout. A leading dot is refused too: {@code ..} would walk out of the application directory, and a hidden
     * entry is only invisible to {@link #listNames()} by convention.
     */
    public static String toFileName(final String rawName) {
        if (rawName == null) {
            return null;
        }
        final String trimmed = rawName.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.indexOf('/') >= 0 || trimmed.indexOf('\\') >= 0) {
            return null;
        }
        if (trimmed.charAt(0) == '.') {
            return null;
        }
        final String normalized = Files.normalizeFileName(trimmed);
        if (normalized == null || normalized.isEmpty() || normalized.charAt(0) == '.') {
            return null;
        }
        return normalized;
    }

    /** The file a name maps to, or null when the name is not usable. */
    public static File getFile(final String rawName) {
        final String fileName = toFileName(rawName);
        if (fileName == null) {
            return null;
        }
        final File directory = getDirectory();
        if (directory == null) {
            //a null directory must not become a current-directory path: the file would land wherever the process
            //started and would never be read back by the application that wrote it
            return null;
        }
        return new File(directory, PREFIX + fileName + EXTENSION);
    }

    /** The names on disk, prefix and extension stripped, sorted; the default {@code layout.xml} is not one of them. */
    public static List<String> listNames() {
        final List<String> names = new ArrayList<>();
        for (final File file : listFiles()) {
            names.add(toName(file));
        }
        names.sort(Comparator.naturalOrder());
        return names;
    }

    public static List<File> listFiles() {
        final List<File> files = new ArrayList<>();
        final File directory = getDirectory();
        if (directory == null) {
            return files;
        }
        final File[] found = directory.listFiles(
                (dir, name) -> name.startsWith(PREFIX) && name.length() > PREFIX.length() + EXTENSION.length()
                        && name.endsWith(EXTENSION));
        if (found != null) {
            for (final File file : found) {
                files.add(file);
            }
        }
        return files;
    }

    /** The name a file was written under. */
    public static String toName(final File file) {
        final String fileName = file.getName();
        return fileName.substring(PREFIX.length(), fileName.length() - EXTENSION.length());
    }

    /**
     * An existing entry whose FILE name this name would collide with, or null. Two spellings can map to one file even
     * though neither contains a separator: {@link Files#normalizeFileName(String)} rewrites {@code : * ? < > = ' | "} to
     * letters ("a:b" and "abc" are the same file), and a case-insensitive checkout (the colleagues on Windows) makes
     * "Desk A" and "desk a" one file. A silent replace is the wrong answer for both, so the save asks the caller to
     * refuse rather than overwrite.
     */
    public static String findCollidingName(final String rawName) {
        final File target = getFile(rawName);
        if (target == null) {
            return null;
        }
        for (final String existing : listNames()) {
            if (existing.equals(rawName.trim())) {
                //the user named this entry exactly - an intended overwrite of it, not a collision
                continue;
            }
            final File existingFile = getFile(existing);
            if (existingFile != null && existingFile.getName().equalsIgnoreCase(target.getName())) {
                return existing;
            }
        }
        return null;
    }

    public static boolean exists(final String rawName) {
        final File file = getFile(rawName);
        return file != null && file.isFile();
    }

    /**
     * Removes one named layout. Answers whether the entry is GONE, not whether a delete was attempted: every caller
     * reads this as the state of the list it is about to show again.
     */
    public static boolean delete(final String rawName) {
        final File file = getFile(rawName);
        if (file == null || !file.isFile()) {
            //nothing was there to remove; reporting the absence as a success would make the caller's list wrong twice
            return false;
        }
        Files.deleteQuietly(file);
        return !file.exists();
    }

    /** Whether this file is one of the named layouts (the default file and the staged teardown file are not). */
    public static boolean isNamedLayoutFile(final File file) {
        final String fileName = file.getName();
        return fileName.startsWith(PREFIX) && fileName.endsWith(EXTENSION);
    }
}
