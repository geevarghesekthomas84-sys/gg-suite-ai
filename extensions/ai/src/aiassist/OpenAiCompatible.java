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
import java.util.function.Consumer;

/**
 * Any server that speaks the OpenAI chat-completions protocol: LM Studio's local
 * server, the OpenAI API (the models Codex uses), Ollama, llama.cpp and others.
 * Claude is never reached through here; it has its own provider.
 */
final class OpenAiCompatible implements Provider {

    /** The settings prefix, the label, the default address and the environment variable for the key. */
    record Preset(String id, String label, String defaultBase, String keyEnv) {}

    static final Preset LM_STUDIO = new Preset("lmstudio", "LM Studio (local)", "http://localhost:1234/v1", "LM_API_TOKEN");
    static final Preset OPENAI = new Preset("openai", "OpenAI API (Codex models)", "https://api.openai.com/v1", "OPENAI_API_KEY");
    static final Preset CUSTOM = new Preset("custom", "Other OpenAI-compatible server", "http://localhost:11434/v1", "OPENAI_COMPAT_API_KEY");

    private final Preset preset;
    private final AiConfig cfg;
    private final HttpClient http;

    OpenAiCompatible(Preset preset, AiConfig cfg, HttpClient http) { this.preset = preset; this.cfg = cfg; this.http = http; }

    Preset preset() { return preset; }
    String base() { return cfg.get(preset.id() + ".url", preset.defaultBase()).trim().replaceAll("/+$", ""); }
    String model() { return cfg.get(preset.id() + ".model", "").trim(); }
    String key() { return cfg.key(preset.id() + ".key", preset.keyEnv()); }

    @Override public String label() { return preset.label(); }

    @Override public boolean local() {
        String host = String.valueOf(URI.create(base()).getHost()).toLowerCase();
        return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1") || host.equals("[::1]");
    }

    @Override public String destination() {
        String m = model().isEmpty() ? "first loaded model" : model();
        return (local() ? "Stays on this computer: " : "Sends to ") + URI.create(base()).getHost() + " (" + m + ")";
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + path));
        if (!key().isEmpty()) b.header("Authorization", "Bearer " + key());
        return b;
    }

    /** The model ids the server offers. */
    List<String> models() throws Exception {
        HttpResponse<String> r = http.send(request("/models").timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new Failure(label() + " " + r.statusCode() + ": " + ClaudeApi.errorMessage(r.body()));
        List<String> ids = new ArrayList<>();
        for (Object m : Json.arr(Json.at(Json.parse(r.body()), "data"))) {
            String id = Json.str(Json.at(m, "id"));
            if (!id.isEmpty() && !id.contains("embed")) ids.add(id);
        }
        return ids;
    }

    @Override
    public Msg chat(String system, List<Msg> history, Consumer<String> onText, Call call) throws Exception {
        String model = model();
        if (model.isEmpty()) {
            List<String> ids;
            try { ids = models(); }
            catch (java.net.ConnectException e) { throw new Failure("Could not reach " + base() + ". " + (preset == LM_STUDIO ? "Start LM Studio's server (Developer tab, or `lms server start`) and load a model." : "Check the address.")); }
            if (ids.isEmpty()) throw new Failure(label() + " has no model loaded. Load one, or name one under Settings.");
            model = ids.get(0);
        }
        List<Object> messages = new ArrayList<>();
        if (!system.isBlank()) messages.add(Json.map("role", "system", "content", system));
        for (Msg m : history) messages.add(Json.map("role", m.role(), "content", m.text()));
        String body = Json.write(Json.map("model", model, "stream", true, "messages", messages));

        HttpResponse<InputStream> resp;
        try {
            resp = http.send(request("/chat/completions").timeout(Duration.ofMinutes(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (java.net.ConnectException e) {
            throw new Failure("Could not reach " + base() + ".");
        }
        InputStream in = resp.body();
        call.onCancel(() -> { try { in.close(); } catch (Exception ignored) { } });
        if (resp.statusCode() != 200) {
            throw new Failure(label() + " " + resp.statusCode() + ": " + ClaudeApi.errorMessage(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        }
        StringBuilder text = new StringBuilder();
        String[] error = {null}, finish = {""};
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            Sse.read(r, (event, data) -> {
                if (data.equals("[DONE]")) return;
                Object d;
                try { d = Json.parse(data); } catch (IllegalArgumentException e) { return; }
                Object err = Json.at(d, "error");
                if (err != null) { error[0] = err instanceof String s ? s : Json.str(Json.at(err, "message")); return; }
                String t = Json.str(Json.at(d, "choices", 0, "delta", "content"));
                if (!t.isEmpty()) { text.append(t); onText.accept(t); }
                Object f = Json.at(d, "choices", 0, "finish_reason");
                if (f != null) finish[0] = Json.str(f);
            });
        } catch (Exception e) {
            if (!call.cancelled()) throw e;
        }
        if (error[0] != null) throw new Failure(label() + ": " + error[0]);
        if ("length".equals(finish[0])) onText.accept("\n\n[The answer reached the output limit and was cut off.]");
        return new Msg("assistant", text.toString(), null);
    }
}
