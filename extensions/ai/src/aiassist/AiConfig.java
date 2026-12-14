package aiassist;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Properties;

/**
 * The extension's own settings, in {@code ~/.opensuite/ai-assist.properties}.
 * They are kept out of the suite's settings, which travel inside saved project
 * files: API keys must never end up in a project someone shares. On systems with
 * POSIX permissions the file is readable by its owner only.
 */
public final class AiConfig {
    public static final String PROVIDER = "provider", EFFORT = "claude.effort", REDACT = "redact", MAX_CHARS = "maxChars",
            MCP_ON = "mcp.enabled", MCP_PORT = "mcp.port", MCP_ACTIONS = "mcp.allowActions", MCP_TOKEN = "mcp.token";

    private final Path file;
    private final Properties p = new Properties();

    public AiConfig() { this(Path.of(System.getProperty("user.home"), ".opensuite", "ai-assist.properties")); }

    public AiConfig(Path file) {
        this.file = file;
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) { p.load(in); } catch (IOException ignored) { }
        }
    }

    public Path file() { return file; }
    public Path folder() { return file.getParent(); }

    public synchronized String get(String k, String def) {
        String v = p.getProperty(k);
        return v == null ? def : v;
    }
    public boolean bool(String k, boolean def) { return Boolean.parseBoolean(get(k, String.valueOf(def))); }
    public int integer(String k, int def) {
        try { return Integer.parseInt(get(k, String.valueOf(def)).trim()); } catch (NumberFormatException e) { return def; }
    }

    public synchronized void set(String k, String v) {
        if (v == null || v.isEmpty()) p.remove(k); else p.setProperty(k, v);
        save();
    }

    /** The token MCP clients must present, made on first use. */
    public synchronized String mcpToken() {
        String t = p.getProperty(MCP_TOKEN);
        if (t == null || t.length() < 32) {
            byte[] b = new byte[24];
            new SecureRandom().nextBytes(b);
            t = HexFormat.of().formatHex(b);
            p.setProperty(MCP_TOKEN, t);
            save();
        }
        return t;
    }

    /** A key typed in the settings, else the environment variable named. */
    public String key(String setting, String env) {
        String v = get(setting, "").trim();
        if (!v.isEmpty()) return v;
        String e = System.getenv(env);
        return e == null ? "" : e.trim();
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) { p.store(out, "Open Suite AI assistant: provider settings and keys. Keep this file private."); }
            try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException | IOException ignored) { }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) { }
    }
}
