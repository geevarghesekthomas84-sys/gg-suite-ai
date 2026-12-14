package ggsuite.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.prefs.Preferences;

/**
 * Carries a user's data over from the product's former names. The settings
 * folder and the saved preferences were kept under those names; the first
 * start under the new one moves the folder and copies the preferences, so
 * nothing a user had set up (certificate, projects list, extensions, settings)
 * is lost.
 */
public final class Migration {

    /**
     * The former names, newest first: Open Suite, and before it opentrap. Kept
     * only here so old data can be found, and spelled in parts so a rename
     * cannot rewrite them.
     */
    static final String[] OLD = { "open" + "suite", "open" + "trap" };

    /** The name the folder and the preferences are kept under now. */
    static final String NOW = "ggsuite";

    private Migration() {}

    /** Run once at startup, before anything reads a setting. */
    public static void run() {
        Path home = Path.of(System.getProperty("user.home", "."));
        for (String old : OLD) {
            try {
                if (moveFolder(home.resolve("." + old), home.resolve("." + NOW))) dropOldGate(home.resolve("." + NOW), old);
            } catch (Exception ignored) {}
        }
        for (String old : OLD) {
            try {
                Preferences root = Preferences.userRoot();
                if (root.nodeExists(old + ".v1")) copyPreferences(root.node(old + ".v1"), root.node(NOW + ".v1"));
            } catch (Exception ignored) {}
        }
    }

    /**
     * The engine add-on built under a former name ("opensuitegate-release-8.zap") would
     * load beside the one under the new name; it is taken out of the moved folder.
     */
    static void dropOldGate(Path folder, String old) throws IOException {
        for (String sub : new String[] {"engine/plugin", "engine-addons"}) {
            Path dir = folder.resolve(sub);
            if (!Files.isDirectory(dir)) continue;
            try (var files = Files.list(dir)) {
                for (Path f : files.toList()) {
                    if (f.getFileName().toString().startsWith(old + "gate-")) Files.deleteIfExists(f);
                }
            }
        }
    }

    /** Move the old folder to the new place, unless the new one is already there. Returns whether it moved. */
    static boolean moveFolder(Path from, Path to) throws IOException {
        if (!Files.isDirectory(from) || Files.exists(to)) return false;
        Files.move(from, to);
        return true;
    }

    /** Copy every key and child node, unless the new node already holds settings. Returns whether it copied. */
    static boolean copyPreferences(Preferences from, Preferences to) throws java.util.prefs.BackingStoreException {
        if (to.keys().length > 0 || to.childrenNames().length > 0) return false;
        copyNode(from, to);
        to.flush();
        return true;
    }

    private static void copyNode(Preferences from, Preferences to) throws java.util.prefs.BackingStoreException {
        for (String k : from.keys()) {
            String v = from.get(k, null);
            if (v != null) to.put(k, v);
        }
        for (String child : from.childrenNames()) copyNode(from.node(child), to.node(child));
    }
}
