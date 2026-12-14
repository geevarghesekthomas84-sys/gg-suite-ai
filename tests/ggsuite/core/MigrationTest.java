package ggsuite.core;

import ggsuite.testkit.Expect;
import ggsuite.testkit.Harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.prefs.Preferences;

/** Data kept under the product's former name comes across on the first start under the new one. */
public final class MigrationTest {

    private interface Throwing<T> { T get() throws Exception; }
    private static <T> T unchecked(Throwing<T> t) {
        try { return t.get(); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public void run() {
        Harness.suite("migration from the former name");

        Harness.test("the settings folder moves once and is never overwritten", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("otmig"));
            Path from = dir.resolve("old"), to = dir.resolve("new");
            unchecked(() -> Files.createDirectories(from.resolve("logs")));
            unchecked(() -> Files.writeString(from.resolve("ca.pem"), "certificate"));
            Expect.isTrue(unchecked(() -> Migration.moveFolder(from, to)), "moved");
            Expect.equal(unchecked(() -> Files.readString(to.resolve("ca.pem"))), "certificate", "contents kept");
            Expect.isFalse(Files.exists(from), "old folder gone");
            unchecked(() -> Files.createDirectories(from));
            unchecked(() -> Files.writeString(from.resolve("ca.pem"), "older"));
            Expect.isFalse(unchecked(() -> Migration.moveFolder(from, to)), "not moved over existing data");
            Expect.equal(unchecked(() -> Files.readString(to.resolve("ca.pem"))), "certificate", "new data untouched");
            Expect.isFalse(unchecked(() -> Migration.moveFolder(dir.resolve("absent"), dir.resolve("x"))), "nothing to move");
        });

        Harness.test("the engine add-on built under the former name is taken out", () -> {
            Path dir = unchecked(() -> Files.createTempDirectory("otmig"));
            Path plugins = unchecked(() -> Files.createDirectories(dir.resolve("engine").resolve("plugin")));
            unchecked(() -> Files.writeString(plugins.resolve(Migration.OLD[0] + "gate-release-8.zap"), "old"));
            unchecked(() -> Files.writeString(plugins.resolve(Migration.NOW + "gate-release-8.zap"), "new"));
            unchecked(() -> Files.writeString(plugins.resolve("ascanrules-release-78.zap"), "engine's own"));
            unchecked(() -> { Migration.dropOldGate(dir, Migration.OLD[0]); return null; });
            Expect.isFalse(Files.exists(plugins.resolve(Migration.OLD[0] + "gate-release-8.zap")), "old gate gone");
            Expect.isTrue(Files.exists(plugins.resolve(Migration.NOW + "gate-release-8.zap")), "new gate kept");
            Expect.isTrue(Files.exists(plugins.resolve("ascanrules-release-78.zap")), "other add-ons kept");
        });

        Harness.test("saved preferences are copied, children included, unless new ones exist", () -> {
            Preferences root = Preferences.userRoot().node("ggsuite-test-" + System.nanoTime());
            try {
                Preferences from = root.node("from"), to = root.node("to");
                from.put("ui.theme", "dark");
                from.node("child").put("k", "v");
                Expect.isTrue(unchecked(() -> Migration.copyPreferences(from, to)), "copied");
                Expect.equal(to.get("ui.theme", ""), "dark", "key");
                Expect.equal(to.node("child").get("k", ""), "v", "child key");
                from.put("ui.theme", "light");
                Expect.isFalse(unchecked(() -> Migration.copyPreferences(from, to)), "not copied twice");
                Expect.equal(to.get("ui.theme", ""), "dark", "newer settings kept");
            } finally {
                unchecked(() -> { root.removeNode(); return null; });
            }
        });
    }
}
