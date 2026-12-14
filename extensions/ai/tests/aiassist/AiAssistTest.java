package aiassist;

import com.sun.net.httpserver.HttpServer;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.Issue;
import opensuite.core.LogEntry;
import opensuite.core.Scope;
import opensuite.core.SuiteContext;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Offline tests for the AI extension: JSON, both streaming protocols against
 * local stand-in servers, prompt building and redaction, and the MCP server
 * and bridge. Nothing here reaches a real model.
 *
 * Run with extensions/ai/test-ai.sh.
 */
public class AiAssistTest {
    static int passed, failed;

    static void check(String what, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL: " + what); }
    }

    static void eq(String what, Object want, Object got) {
        check(what + " (want " + want + ", got " + got + ")", java.util.Objects.equals(want, got));
    }

    public static void main(String[] args) throws Exception {
        json();
        prompts();
        claudeStream();
        claudeOverHttp();
        openAiOverHttp();
        cliPrompt();
        mcp(args.length > 0 ? args[0] : null);
        panelFormatting();
        System.out.println(passed + " passed, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    static void json() {
        Object o = Json.parse("{\"a\":[1,2.5,true,null,\"x\\n\\u00e9\\\"\"],\"b\":{}}");
        eq("json int", 1L, Json.at(o, "a", 0));
        eq("json double", 2.5, Json.at(o, "a", 1));
        eq("json escapes", "x\né\"", Json.at(o, "a", 4));
        eq("json round trip", "{\"a\":[1,2.5,true,null,\"x\\né\\\"\"],\"b\":{}}", Json.write(o));
        boolean threw = false;
        try { Json.parse("{\"a\":1,}"); } catch (IllegalArgumentException e) { threw = true; }
        check("json rejects a trailing comma", threw);
    }

    static void prompts() {
        String raw = "POST /login?next=/ HTTP/1.1\r\nHost: t.example\r\nCookie: sid=SECRET1\r\nAuthorization: Bearer SECRET2\r\nContent-Length: 13\r\n\r\nuser=admin&x=";
        HttpMessage m = new HttpMessage(raw.getBytes(StandardCharsets.ISO_8859_1));
        String text = Prompts.message(m, true, 10_000);
        check("cookie masked", !text.contains("SECRET1") && text.contains("Cookie: [redacted by Open Suite]"));
        check("authorization masked", !text.contains("SECRET2"));
        check("body kept", text.contains("user=admin"));
        check("unmasked when asked", Prompts.message(m, false, 10_000).contains("SECRET1"));
        check("cut is marked", Prompts.cut("abcdefghij", 4).contains("6 more characters not shown"));

        // "admin" as shown in an editor (LF line ends) maps back to the raw bytes (CR LF).
        String shown = raw.replace("\r\n", "\n");
        int s = shown.indexOf("admin");
        int[] r = Prompts.rawSelection(m, s, s + 5);
        eq("selection maps to raw", "admin", new String(m.raw(), r[0], r[1] - r[0], StandardCharsets.ISO_8859_1));
        HttpMessage spliced = Prompts.splice(m, r, "' OR 1=1--");
        check("payload spliced", new String(spliced.raw(), StandardCharsets.ISO_8859_1).endsWith("user=' OR 1=1--&x="));
        eq("content length fixed", "18", spliced.header("Content-Length"));
        String marked = Prompts.payloads(null, m, r, true, 10_000);
        check("insertion point marked", marked.contains("user=" + Prompts.MARK_START + "admin" + Prompts.MARK_END));
        check("secrets masked in the payload prompt", !marked.contains("SECRET1") && !marked.contains("SECRET2"));

        List<String> list = Prompts.payloadList("Here:\n```payloads\n' OR '1'='1\n\n<svg onload=alert(1)>\n../../etc/passwd\n```\nNotes.");
        eq("payloads parsed", List.of("' OR '1'='1", "<svg onload=alert(1)>", "../../etc/passwd"), list);
        check("no block, no payloads", Prompts.payloadList("nothing here").isEmpty());
    }

    static String sse(String... events) {
        StringBuilder sb = new StringBuilder();
        for (String e : events) {
            Object d = Json.parse(e);
            sb.append("event: ").append(Json.str(Json.at(d, "type"))).append('\n').append("data: ").append(e).append("\n\n");
        }
        return sb.toString();
    }

    static final String CLAUDE_STREAM = sse(
        "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"content\":[]}}",
        "{\"type\":\"ping\"}",
        "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}}",
        "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"signature_delta\",\"signature\":\"SIG123\"}}",
        "{\"type\":\"content_block_stop\",\"index\":0}",
        "{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}",
        "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello\"}}",
        "{\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\" world\"}}",
        "{\"type\":\"content_block_stop\",\"index\":1}",
        "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":5}}",
        "{\"type\":\"message_stop\"}");

    static void claudeStream() throws Exception {
        StringBuilder seen = new StringBuilder();
        ClaudeApi.Stream s = new ClaudeApi.Stream(seen::append);
        Sse.read(new java.io.BufferedReader(new java.io.StringReader(CLAUDE_STREAM)), s::event);
        Provider.Msg m = s.result();
        eq("streamed text", "Hello world", seen.toString());
        eq("answer text", "Hello world", m.text());
        List<Object> blocks = Json.arr(m.raw());
        eq("blocks kept", 2, blocks.size());
        eq("thinking kept with signature", "SIG123", Json.at(blocks, 0, "signature"));
        eq("text block whole", "Hello world", Json.at(blocks, 1, "text"));

        ClaudeApi.Stream refusal = new ClaudeApi.Stream(t -> { });
        refusal.event("message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\",\"stop_details\":{\"type\":\"refusal\",\"category\":\"cyber\"}}}");
        eq("refusal reason", "refusal", refusal.stopReason);
        eq("refusal category", "cyber", refusal.refusalCategory);
    }

    static HttpServer serve(String path, int status, String contentType, String body, AtomicReference<com.sun.net.httpserver.HttpExchange> seen, AtomicReference<String> sentBody) throws Exception {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext(path, x -> {
            seen.set(x);
            sentBody.set(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", contentType);
            x.sendResponseHeaders(status, b.length);
            try (OutputStream o = x.getResponseBody()) { o.write(b); }
        });
        srv.start();
        return srv;
    }

    static void claudeOverHttp() throws Exception {
        Path dir = Files.createTempDirectory("ai-test");
        AiConfig cfg = new AiConfig(dir.resolve("ai.properties"));
        AtomicReference<com.sun.net.httpserver.HttpExchange> x = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer srv = serve("/v1/messages", 200, "text/event-stream", CLAUDE_STREAM, x, body);
        try {
            cfg.set("claude.url", "http://127.0.0.1:" + srv.getAddress().getPort());
            cfg.set("claude.key", "sk-test");
            ClaudeApi c = new ClaudeApi(cfg, HttpClient.newHttpClient());
            StringBuilder out = new StringBuilder();
            List<Provider.Msg> history = new ArrayList<>(List.of(Provider.Msg.user("hi")));
            Provider.Msg m = c.chat("sys", history, out::append, new Provider.Call());
            eq("claude answer", "Hello world", m.text());
            eq("api key header", "sk-test", x.get().getRequestHeaders().getFirst("x-api-key"));
            eq("api version header", "2026-10-21", x.get().getRequestHeaders().getFirst("anthropic-version"));
            eq("fallback beta header", "server-side-fallback-2026-07-01", x.get().getRequestHeaders().getFirst("anthropic-beta"));
            Object sent = Json.parse(body.get());
            eq("model", "claude-opus-5-5", Json.at(sent, "model"));
            eq("fallbacks", "default", Json.at(sent, "fallbacks"));
            eq("effort explicit", "medium", Json.at(sent, "output_config", "effort"));
            eq("streaming", true, Json.at(sent, "stream"));
            check("no sampling parameters", Json.at(sent, "temperature") == null && Json.at(sent, "top_p") == null);
            check("no thinking override", Json.at(sent, "thinking") == null);

            // The next turn sends the assistant's blocks back unchanged, signature included.
            history.add(m);
            history.add(Provider.Msg.user("more"));
            Object again = Json.parse(c.body("sys", history));
            eq("replayed signature", "SIG123", Json.at(again, "messages", 1, "content", 0, "signature"));

            cfg.set("claude.model", "claude-haiku-4-5");
            check("no fallbacks for other models", Json.at(Json.parse(c.body("", history)), "fallbacks") == null);
        } finally {
            srv.stop(0);
        }

        HttpServer bad = serve("/v1/messages", 400, "application/json", "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad thing\"}}", x, body);
        try {
            cfg.set("claude.url", "http://127.0.0.1:" + bad.getAddress().getPort());
            String err = "";
            try { new ClaudeApi(cfg, HttpClient.newHttpClient()).chat("", List.of(Provider.Msg.user("x")), t -> { }, new Provider.Call()); }
            catch (Provider.Failure f) { err = f.getMessage(); }
            eq("api error shown", "Claude API 400: bad thing", err);
        } finally {
            bad.stop(0);
        }
    }

    static void openAiOverHttp() throws Exception {
        Path dir = Files.createTempDirectory("ai-test");
        AiConfig cfg = new AiConfig(dir.resolve("ai.properties"));
        String stream = "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hmm\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"Local\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\" answer\"},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n";
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> sent = new AtomicReference<>();
        srv.createContext("/v1/models", ex -> {
            byte[] b = "{\"data\":[{\"id\":\"qwen3-8b\"},{\"id\":\"text-embedding-nomic\"}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream o = ex.getResponseBody()) { o.write(b); }
        });
        srv.createContext("/v1/chat/completions", ex -> {
            sent.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] b = stream.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream o = ex.getResponseBody()) { o.write(b); }
        });
        srv.start();
        try {
            cfg.set("lmstudio.url", "http://localhost:" + srv.getAddress().getPort() + "/v1");
            OpenAiCompatible lm = new OpenAiCompatible(OpenAiCompatible.LM_STUDIO, cfg, HttpClient.newHttpClient());
            check("lm studio counts as local", lm.local());
            eq("embedding models left out", List.of("qwen3-8b"), lm.models());
            StringBuilder out = new StringBuilder();
            Provider.Msg m = lm.chat("sys", List.of(Provider.Msg.user("hi")), out::append, new Provider.Call());
            eq("openai-compatible answer", "Local answer", m.text());
            Object b = Json.parse(sent.get());
            eq("first loaded model used", "qwen3-8b", Json.at(b, "model"));
            eq("system message first", "system", Json.at(b, "messages", 0, "role"));
        } finally {
            srv.stop(0);
        }
        cfg.set("lmstudio.url", "http://127.0.0.1:9/v1");
        String err = "";
        try { new OpenAiCompatible(OpenAiCompatible.LM_STUDIO, cfg, HttpClient.newHttpClient()).chat("", List.of(Provider.Msg.user("x")), t -> { }, new Provider.Call()); }
        catch (Provider.Failure f) { err = f.getMessage(); }
        check("lm studio not running is explained: " + err, err.contains("Start LM Studio's server"));
        check("openai is remote", !new OpenAiCompatible(OpenAiCompatible.OPENAI, cfg, HttpClient.newHttpClient()).local());
    }

    static void cliPrompt() throws Exception {
        String one = Cli.prompt("SYS", List.of(Provider.Msg.user("Q1")));
        eq("one-turn prompt", "SYS\n\nQ1", one);
        String many = Cli.prompt("SYS", List.of(Provider.Msg.user("Q1"), new Provider.Msg("assistant", "A1", null), Provider.Msg.user("Q2")));
        check("history flattened", many.contains("### User\nQ1") && many.contains("### Assistant\nA1") && many.endsWith("### User\nQ2\n\n"));
        Path dir = Files.createTempDirectory("ai-test");
        AiConfig cfg = new AiConfig(dir.resolve("ai.properties"));
        List<String> codex = new Cli(Cli.Kind.CODEX, cfg).command(dir.resolve("a.txt"));
        check("codex read-only, prompt from stdin: " + codex, codex.containsAll(List.of("exec", "--sandbox", "read-only", "--ephemeral")) && codex.get(codex.size() - 1).equals("-"));
        List<String> claude = new Cli(Cli.Kind.CLAUDE, cfg).command(dir.resolve("a.txt"));
        int t = claude.indexOf("--tools");
        check("claude tools off: " + claude, t > 0 && claude.get(t + 1).isEmpty() && claude.contains("--strict-mcp-config"));
    }

    static void mcp(String bridgeClasspath) throws Exception {
        Path dir = Files.createTempDirectory("ai-test");
        AiConfig cfg = new AiConfig(dir.resolve("ai.properties"));
        SuiteContext ctx = new SuiteContext();
        HttpService in = new HttpService("in.example", 443, true), out = new HttpService("out.example", 443, true);
        ctx.scope().include().add(Scope.Rule.prefix("https://in.example/", false));
        LogEntry e = new LogEntry("proxy", in, new HttpMessage("GET /account HTTP/1.1\r\nHost: in.example\r\nCookie: sid=TOPSECRET\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1)));
        e.setResponse(new HttpMessage("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 5\r\n\r\nhello".getBytes(StandardCharsets.ISO_8859_1)));
        ctx.store().add(e);
        ctx.addIssue(new Issue("SQL Injection", Issue.Severity.HIGH, Issue.Confidence.FIRM, in, "/item", "id",
                "The id parameter <b>appears</b> injectable.", "bg", "Use parameterised queries.", null, null));

        List<String> log = new ArrayList<>();
        McpServer server = new McpServer(ctx, cfg, log::add);
        server.start(0);
        try {
            String url = "http://127.0.0.1:" + server.port() + "/mcp";
            HttpClient http = HttpClient.newHttpClient();
            String token = cfg.mcpToken();

            eq("no token refused", 401, post(http, url, null, null, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}").statusCode());
            eq("web page refused", 403, post(http, url, token, "https://evil.example", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}").statusCode());
            eq("notification accepted", 202, post(http, url, token, null, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}").statusCode());

            Object init = rpc(http, url, token, "initialize", Json.map("protocolVersion", "2025-03-26", "capabilities", Json.map(), "clientInfo", Json.map("name", "t", "version", "1")));
            eq("protocol version echoed", "2025-03-26", Json.at(init, "result", "protocolVersion"));
            eq("server name", "open-suite", Json.at(init, "result", "serverInfo", "name"));

            Object tools = rpc(http, url, token, "tools/list", Json.map());
            eq("tool count", 8, Json.arr(Json.at(tools, "result", "tools")).size());

            String history = text(rpc(http, url, token, "tools/call", Json.map("name", "list_history", "arguments", Json.map())));
            check("history lists the request: " + history, history.contains(e.number() + "\tGET\thttps://in.example/account\t200"));
            String msg = text(rpc(http, url, token, "tools/call", Json.map("name", "get_message", "arguments", Json.map("number", (long) e.number()))));
            check("message cookie masked", msg.contains("hello") && !msg.contains("TOPSECRET"));
            String issues = text(rpc(http, url, token, "tools/call", Json.map("name", "list_issues", "arguments", Json.map("min_severity", "High"))));
            check("issues listed: " + issues, issues.contains("[High/Firm]\tSQL Injection"));
            String issue = text(rpc(http, url, token, "tools/call", Json.map("name", "get_issue", "arguments", Json.map("index", 0L))));
            check("issue detail without tags: " + issue, issue.contains("appears injectable") && issue.contains("parameterised"));
            String scope = text(rpc(http, url, token, "tools/call", Json.map("name", "get_scope", "arguments", Json.map("url", "https://out.example/x"))));
            check("scope check", scope.contains("https://out.example/x is NOT in scope."));

            Object refused = rpc(http, url, token, "tools/call", Json.map("name", "send_request",
                    "arguments", Json.map("url", "https://in.example", "raw_request", "GET / HTTP/1.1\nHost: in.example\n\n")));
            eq("actions off by default", true, Json.at(refused, "result", "isError"));
            check("refusal says how to allow", text(refused).contains("Let agents send requests"));
            cfg.set(AiConfig.MCP_ACTIONS, "true");
            Object outOfScope = rpc(http, url, token, "tools/call", Json.map("name", "start_scan", "arguments", Json.map("url", "https://out.example/")));
            check("out of scope refused: " + text(outOfScope), text(outOfScope).contains("not in the target scope"));
            Object unknown = rpc(http, url, token, "nope", Json.map());
            eq("unknown method", -32601L, Json.at(unknown, "error", "code"));

            // The bridge carries stdin to the server and its answers to stdout, without Open Suite's classes.
            if (bridgeClasspath != null) {
                Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                        "-cp", bridgeClasspath, "aiassist.McpBridge", "--endpoint", McpServer.endpointFile(cfg).toString()).start();
                try (OutputStream o = p.getOutputStream()) {
                    o.write(("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}\n"
                            + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n"
                            + "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/list\"}\n").getBytes(StandardCharsets.UTF_8));
                }
                String[] lines = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip().split("\n");
                String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
                p.waitFor();
                eq("bridge answers each request, not the notification (stderr: " + err + ")", 2, lines.length);
                eq("bridge initialize", 7L, Json.at(Json.parse(lines[0]), "id"));
                eq("bridge tools", 8, Json.arr(Json.at(Json.parse(lines[1]), "result", "tools")).size());
            }
        } finally {
            server.stop();
        }
        check("endpoint file removed when stopped", !Files.exists(McpServer.endpointFile(cfg)));
        String offline = McpBridge.failure("{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/list\"}", "off");
        eq("bridge reports a stopped server", 3L, Json.at(Json.parse(offline), "id"));
    }

    /** A finished answer's Markdown is shown formatted, and the model's turn is kept for the next question. */
    static void panelFormatting() throws Exception {
        Path dir = Files.createTempDirectory("ai-test");
        AiConfig cfg = new AiConfig(dir.resolve("ai.properties"));
        String md = "## Checks\n\n* **Body** differs\n---\nRun `curl -i`:\n```bash\ncurl -i https://t.example/login\n```\nDone.";
        Provider fake = new Provider() {
            public String label() { return "Fake"; }
            public String destination() { return "Stays here"; }
            public boolean local() { return true; }
            public Msg chat(String system, List<Msg> h, java.util.function.Consumer<String> onText, Call call) {
                for (String part : md.split("(?<=\\n)")) onText.accept(part);
                return new Msg("assistant", md, null);
            }
        };
        java.util.Map<String, Provider> providers = new java.util.LinkedHashMap<>();
        providers.put("fake", fake);
        java.util.concurrent.ExecutorService work = java.util.concurrent.Executors.newSingleThreadExecutor();
        AiPanel panel = new AiPanel(new SuiteContext(), cfg, providers, work);
        javax.swing.JComponent[] root = new javax.swing.JComponent[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> root[0] = panel.assistant());
        java.lang.reflect.Method ask = AiPanel.class.getDeclaredMethod("ask", String.class, String.class, java.util.function.Consumer.class);
        ask.setAccessible(true);
        javax.swing.SwingUtilities.invokeAndWait(() -> { try { ask.invoke(panel, "q", "q", null); } catch (Exception e) { throw new RuntimeException(e); } });
        work.shutdown();
        work.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
        javax.swing.text.StyledDocument[] doc = new javax.swing.text.StyledDocument[1];
        javax.swing.SwingUtilities.invokeAndWait(() -> doc[0] = find(root[0], javax.swing.JTextPane.class).getStyledDocument());
        String text = doc[0].getText(0, doc[0].getLength());
        check("markdown marks removed: " + text, !text.contains("**") && !text.contains("```") && !text.contains("## ") && !text.contains("---"));
        check("bullet shown", text.contains("• Body differs"));
        int b = text.indexOf("Body");
        check("bold kept as formatting", javax.swing.text.StyleConstants.isBold(doc[0].getCharacterElement(b).getAttributes()));
        int c = text.indexOf("curl -i https");
        check("code block in a fixed font", javax.swing.text.StyleConstants.getFontFamily(doc[0].getCharacterElement(c).getAttributes()).equals(opensuite.ui.Ui.MONO.getFamily()));
    }

    @SuppressWarnings("unchecked")
    static <T> T find(java.awt.Component c, Class<T> type) {
        if (type.isInstance(c)) return (T) c;
        if (c instanceof java.awt.Container k) for (java.awt.Component x : k.getComponents()) { T t = find(x, type); if (t != null) return t; }
        return null;
    }

    static HttpResponse<String> post(HttpClient http, String url, String token, String origin, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (origin != null) b.header("Origin", origin);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static int ids;
    static Object rpc(HttpClient http, String url, String token, String method, Map<String, Object> params) throws Exception {
        HttpResponse<String> r = post(http, url, token, null, Json.write(Json.map("jsonrpc", "2.0", "id", (long) ++ids, "method", method, "params", params)));
        return Json.parse(r.body());
    }

    static String text(Object rpcResult) { return Json.str(Json.at(rpcResult, "result", "content", 0, "text")); }
}
