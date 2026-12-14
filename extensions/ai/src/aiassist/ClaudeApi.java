package aiassist;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The Claude Messages API over plain HTTP with streaming.
 *
 * The official Anthropic Java SDK is the usual way to call it; it is not used
 * here because Open Suite takes no dependencies beyond the JDK and the jars it
 * vendors, and this extension keeps to that.
 *
 * Each assistant turn keeps its full list of content blocks (thinking blocks
 * with their signatures included) and sends it back unchanged, as the API asks.
 * On the models that support it, a request a safety classifier declines is
 * retried server-side on a fallback model ({@code fallbacks: "default"}).
 */
final class ClaudeApi implements Provider {
    static final String DEFAULT_MODEL = "claude-opus-5-5";
    static final String API_VERSION = "2026-10-21";
    static final String FALLBACK_BETA = "server-side-fallback-2026-07-01";
    /** Models that take the server-side {@code fallbacks: "default"} parameter. */
    static final Set<String> FALLBACK_MODELS = Set.of("claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5");

    private final AiConfig cfg;
    private final HttpClient http;

    ClaudeApi(AiConfig cfg, HttpClient http) { this.cfg = cfg; this.http = http; }

    String model() { return cfg.get("claude.model", DEFAULT_MODEL).trim(); }
    String base() { return cfg.get("claude.url", "https://api.anthropic.com").trim().replaceAll("/+$", ""); }

    @Override public String label() { return "Claude API"; }
    @Override public String destination() { return "Sends to " + URI.create(base()).getHost() + " (" + model() + ")"; }
    @Override public boolean local() { return false; }

    /** The request body for this conversation. */
    String body(String system, List<Msg> history) {
        List<Object> messages = new ArrayList<>();
        for (Msg m : history) messages.add(Json.map("role", m.role(), "content", m.raw() != null ? m.raw() : m.text()));
        Map<String, Object> b = Json.map("model", model(), "max_tokens", 64000L, "stream", true);
        if (!system.isBlank()) b.put("system", system);
        String effort = cfg.get(AiConfig.EFFORT, "medium");
        if (!effort.isBlank() && !effort.equals("default")) b.put("output_config", Json.map("effort", effort));
        if (FALLBACK_MODELS.contains(model())) b.put("fallbacks", "default");
        b.put("messages", messages);
        return Json.write(b);
    }

    @Override
    public Msg chat(String system, List<Msg> history, Consumer<String> onText, Call call) throws Exception {
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(base() + "/v1/messages"))
                .timeout(Duration.ofMinutes(30))
                .header("content-type", "application/json")
                .header("anthropic-version", API_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(body(system, history), StandardCharsets.UTF_8));
        if (FALLBACK_MODELS.contains(model())) rb.header("anthropic-beta", FALLBACK_BETA);
        String key = cfg.key("claude.key", "ANTHROPIC_API_KEY");
        if (!key.isEmpty()) rb.header("x-api-key", key);
        else {
            String token = antToken();
            if (token.isEmpty()) throw new Failure("No Claude API key. Set ANTHROPIC_API_KEY, sign in with `ant auth login`, or enter a key under Settings.");
            rb.header("authorization", "Bearer " + token);
        }

        HttpResponse<InputStream> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofInputStream());
        InputStream in = resp.body();
        call.onCancel(() -> { try { in.close(); } catch (Exception ignored) { } });
        if (resp.statusCode() != 200) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            throw new Failure("Claude API " + resp.statusCode() + ": " + errorMessage(text));
        }
        Stream s = new Stream(onText);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            Sse.read(r, s::event);
        } catch (Exception e) {
            if (call.cancelled()) return s.result();
            throw e;
        }
        if (s.error != null) throw new Failure("Claude API: " + s.error);
        if ("refusal".equals(s.stopReason)) {
            String why = s.refusalCategory.isEmpty() ? "" : " (" + s.refusalCategory + ")";
            onText.accept((s.text.isEmpty() ? "" : "\n\n") + "[The model declined this request" + why + ". Rephrase it, or try another model.]");
        } else if ("max_tokens".equals(s.stopReason)) {
            onText.accept("\n\n[The answer reached the output limit and was cut off.]");
        }
        return s.result();
    }

    /** Reads the stream's events into content blocks, in the order the API numbered them. */
    static final class Stream {
        final Consumer<String> onText;
        final TreeMap<Long, Map<String, Object>> blocks = new TreeMap<>();
        final StringBuilder text = new StringBuilder();
        String stopReason = "", refusalCategory = "", error;

        Stream(Consumer<String> onText) { this.onText = onText; }

        void event(String name, String data) {
            Object d;
            try { d = Json.parse(data); } catch (IllegalArgumentException e) { return; }
            String type = Json.str(Json.at(d, "type"));
            switch (type) {
                case "content_block_start" -> {
                    Map<String, Object> b = new java.util.LinkedHashMap<>(Json.obj(Json.at(d, "content_block")));
                    blocks.put(index(d), b);
                    if ("text".equals(b.get("type"))) emit(Json.str(b.get("text")));
                }
                case "content_block_delta" -> {
                    Map<String, Object> b = blocks.get(index(d));
                    if (b == null) return;
                    Object delta = Json.at(d, "delta");
                    switch (Json.str(Json.at(delta, "type"))) {
                        case "text_delta" -> {
                            String t = Json.str(Json.at(delta, "text"));
                            b.put("text", Json.str(b.get("text")) + t);
                            emit(t);
                        }
                        case "thinking_delta" -> b.put("thinking", Json.str(b.get("thinking")) + Json.str(Json.at(delta, "thinking")));
                        case "signature_delta" -> b.put("signature", Json.str(Json.at(delta, "signature")));
                        case "input_json_delta" -> b.put("_json", Json.str(b.get("_json")) + Json.str(Json.at(delta, "partial_json")));
                        default -> { }
                    }
                }
                case "message_delta" -> {
                    Object sr = Json.at(d, "delta", "stop_reason");
                    if (sr != null) stopReason = Json.str(sr);
                    Object cat = Json.at(d, "delta", "stop_details", "category");
                    if (cat != null) refusalCategory = Json.str(cat);
                }
                case "error" -> error = Json.str(Json.at(d, "error", "message"));
                default -> { }
            }
        }

        private void emit(String t) {
            if (t.isEmpty()) return;
            text.append(t);
            onText.accept(t);
        }

        private static long index(Object d) {
            Object i = Json.at(d, "index");
            return i instanceof Number n ? n.longValue() : 0L;
        }

        /** The assistant turn, its blocks kept whole for the next request. */
        Msg result() {
            List<Object> content = new ArrayList<>();
            for (Map<String, Object> b : blocks.values()) {
                if (b.containsKey("_json")) {
                    String j = Json.str(b.remove("_json"));
                    try { b.put("input", Json.parse(j.isEmpty() ? "{}" : j)); } catch (IllegalArgumentException ignored) { }
                }
                content.add(b);
            }
            return new Msg("assistant", text.toString(), content.isEmpty() ? null : content);
        }
    }

    static String errorMessage(String body) {
        try {
            Object m = Json.at(Json.parse(body), "error", "message");
            if (m != null) return Json.str(m);
        } catch (IllegalArgumentException ignored) { }
        return body.length() > 400 ? body.substring(0, 400) + "…" : body;
    }

    /** A short-lived token from the {@code ant} command-line tool, when it is installed and signed in. */
    private static String antToken() {
        try {
            String exe = Cli.find("ant");
            if (exe == null) return "";
            Process p = new ProcessBuilder(exe, "auth", "print-credentials", "--access-token").redirectErrorStream(false).start();
            p.getOutputStream().close();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!p.waitFor(20, TimeUnit.SECONDS)) { p.destroyForcibly(); return ""; }
            return p.exitValue() == 0 && !out.contains(" ") && !out.contains("\n") ? out : "";
        } catch (Exception e) {
            return "";
        }
    }
}
