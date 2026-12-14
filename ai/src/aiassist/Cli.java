package aiassist;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * A coding agent's command-line tool, run once per question: Claude Code
 * ({@code claude -p}), Codex ({@code codex exec}) or Antigravity ({@code agy -p}).
 * It uses the account the tool is already signed in with.
 *
 * The prompt goes in on standard input, never on the command line, which is
 * short on Windows and would need quoting for raw HTTP. Captured traffic is
 * text an attacker may have written, and these tools are agents that can act,
 * so each runs in an empty temporary folder with its tools off or read-only,
 * and is killed with its child processes when the question is cancelled.
 */
final class Cli implements Provider {

    enum Kind {
        CLAUDE("claude-cli", "Claude Code CLI", "claude"),
        CODEX("codex-cli", "Codex CLI", "codex"),
        AGY("agy-cli", "Antigravity CLI (agy)", "agy");

        final String id, label, exe;
        Kind(String id, String label, String exe) { this.id = id; this.label = label; this.exe = exe; }
    }

    private final Kind kind;
    private final AiConfig cfg;

    Cli(Kind kind, AiConfig cfg) { this.kind = kind; this.cfg = cfg; }

    Kind kind() { return kind; }
    String model() { return cfg.get(kind.id + ".model", "").trim(); }
    String executable() {
        String p = cfg.get(kind.id + ".path", "").trim();
        return p.isEmpty() ? find(kind.exe) : p;
    }

    @Override public String label() { return kind.label; }
    @Override public boolean local() { return false; }
    @Override public String destination() {
        String who = switch (kind) { case CLAUDE -> "Anthropic"; case CODEX -> "OpenAI"; case AGY -> "Google"; };
        return "Sends to " + who + " through `" + kind.exe + "`, with its signed-in account" + (model().isEmpty() ? "" : " (" + model() + ")");
    }

    /** The full path of a program on the PATH, trying Windows' executable extensions; null when absent. */
    static String find(String name) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
        String[] exts = windows ? new String[]{".exe", ".cmd", ".bat", ".com"} : new String[]{""};
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isBlank()) continue;
            for (String ext : exts) {
                File f = new File(dir.trim(), name + ext);
                if (f.isFile() && f.canExecute()) return f.getAbsolutePath();
            }
        }
        return null;
    }

    /** The whole conversation as one prompt, since each run starts afresh. */
    static String prompt(String system, List<Msg> history) {
        StringBuilder sb = new StringBuilder();
        if (!system.isBlank()) sb.append(system.strip()).append("\n\n");
        if (history.size() == 1) return sb.append(history.get(0).text()).toString();
        sb.append("The conversation so far follows. Answer the last user message.\n\n");
        for (Msg m : history) sb.append(m.role().equals("user") ? "### User\n" : "### Assistant\n").append(m.text().strip()).append("\n\n");
        return sb.toString();
    }

    List<String> command(Path outFile) {
        String exe = executable();
        // Not on the PATH: the bare name, so the command can still be shown (send() refuses before running it).
        List<String> c = new ArrayList<>(List.of(exe == null ? kind.exe : exe));
        String m = model();
        switch (kind) {
            case CLAUDE -> {
                c.addAll(List.of("-p", "--output-format", "text", "--no-session-persistence", "--tools", "",
                        "--strict-mcp-config", "--disable-slash-commands"));
                if (!m.isEmpty()) c.addAll(List.of("--model", m));
            }
            case CODEX -> {
                c.addAll(List.of("exec", "--sandbox", "read-only", "--ephemeral", "--skip-git-repo-check", "--color", "never",
                        "-o", outFile.toString()));
                if (!m.isEmpty()) c.addAll(List.of("-m", m));
                c.add("-");
            }
            case AGY -> {
                c.addAll(List.of("--sandbox", "--disable-slash-commands", "--input-format", "stream-json", "--output-format", "stream-json"));
                if (!m.isEmpty()) c.addAll(List.of("--model", m));
                c.addAll(List.of("-p", ""));
            }
        }
        return c;
    }

    @Override
    public Msg chat(String system, List<Msg> history, Consumer<String> onText, Call call) throws Exception {
        if (executable() == null) throw new Failure("`" + kind.exe + "` was not found on the PATH. Install it, or give its full path under Settings.");
        String text = prompt(system + "\n\nAnswer in text only. Do not run commands, open files or use tools.", history);
        String stdin = kind == Kind.AGY
                ? Json.write(Json.map("event", "user", "message", Json.map("content", text))) + "\n"
                : text;

        Path work = Files.createTempDirectory("ggsuite-ai-");
        Path out = work.resolve("answer.txt");
        Process p = new ProcessBuilder(command(out)).directory(work.toFile()).start();
        call.onCancel(() -> kill(p));
        StringBuilder err = new StringBuilder();
        Thread errReader = Thread.ofVirtual().start(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
                String l;
                while ((l = r.readLine()) != null) synchronized (err) { if (err.length() < 8000) err.append(l).append('\n'); }
            } catch (IOException ignored) { }
        });
        Thread.ofVirtual().start(() -> {
            try (OutputStream o = p.getOutputStream()) { o.write(stdin.getBytes(StandardCharsets.UTF_8)); } catch (IOException ignored) { }
        });

        StringBuilder answer = new StringBuilder();
        String[] failure = {null};
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            boolean first = true;
            while ((line = r.readLine()) != null) {
                if (kind == Kind.AGY) {
                    agyLine(line, answer, onText, failure);
                } else {
                    String t = (first ? "" : "\n") + line;
                    first = false;
                    answer.append(t);
                    onText.accept(t);
                }
            }
            if (!p.waitFor(20, TimeUnit.MINUTES)) kill(p);
            errReader.join(2000);
        } finally {
            kill(p);
            deleteQuietly(work);
        }
        if (call.cancelled()) return new Msg("assistant", answer.toString(), null);
        if (failure[0] != null) throw new Failure(kind.label + ": " + failure[0]);
        if (answer.toString().isBlank()) {
            String e;
            synchronized (err) { e = err.toString().strip(); }
            if (e.length() > 1200) e = "…" + e.substring(e.length() - 1200);
            throw new Failure(kind.label + " gave no answer (exit " + p.exitValue() + ")" + (e.isEmpty() ? "." : ":\n" + e));
        }
        return new Msg("assistant", answer.toString().strip(), null);
    }

    /** One line of {@code agy}'s stream-json output: the agent's text arrives as deltas, failures in the result. */
    private static void agyLine(String line, StringBuilder answer, Consumer<String> onText, String[] failure) {
        Object d;
        try { d = Json.parse(line); } catch (IllegalArgumentException e) { return; }
        String event = Json.str(Json.at(d, "event"));
        if (event.equals("step_update") && "agent_response".equals(Json.str(Json.at(d, "step_update", "step_type")))) {
            String t = Json.str(Json.at(d, "step_update", "text_delta"));
            if (!t.isEmpty()) { answer.append(t); onText.accept(t); }
        } else if (event.equals("result")) {
            Object r = Json.at(d, "result");
            if ("ERROR".equals(Json.str(Json.at(r, "status")))) failure[0] = Json.str(Json.at(r, "error"));
            else if (answer.isEmpty()) {
                String t = Json.str(Json.at(r, "response"));
                answer.append(t);
                onText.accept(t);
            }
        }
    }

    static void kill(Process p) {
        try {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        } catch (Exception ignored) { }
    }

    private static void deleteQuietly(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(f -> { try { Files.deleteIfExists(f); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
    }
}
