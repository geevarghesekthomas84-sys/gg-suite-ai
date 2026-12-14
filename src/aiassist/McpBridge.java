package aiassist;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Connects an MCP client that starts a program (standard input and output) to
 * the MCP server inside a running Open Suite. Run it as
 * {@code java -cp opensuite-ai.jar aiassist.McpBridge}.
 *
 * It finds the server's address and token in {@code ~/.opensuite/ai-mcp.json},
 * which Open Suite writes while the server runs, so client configurations hold no
 * secret. It needs only the JDK: Open Suite's own classes are not on its path.
 * Standard output carries protocol messages only; anything else goes to standard error.
 */
public final class McpBridge {
    private McpBridge() {}

    public static void main(String[] args) throws Exception {
        PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        Path endpoint = Path.of(System.getProperty("user.home"), ".opensuite", "ai-mcp.json");
        for (int i = 0; i + 1 < args.length; i++) if (args[i].equals("--endpoint")) endpoint = Path.of(args[i + 1]);
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) continue;
            String answer;
            try {
                answer = forward(http, endpoint, line);
            } catch (Exception e) {
                System.err.println("open-suite bridge: " + e.getMessage());
                answer = failure(line, "Open Suite is not reachable: start it, then turn on the MCP server under ai > Agents. (" + e.getMessage() + ")");
            }
            if (answer != null && !answer.isBlank()) out.println(answer.replace("\r", "").replace("\n", ""));
        }
    }

    private static String forward(HttpClient http, Path endpoint, String line) throws Exception {
        if (!Files.isRegularFile(endpoint)) throw new IllegalStateException("the MCP server is off");
        Object e = Json.parse(Files.readString(endpoint));
        String url = Json.str(Json.at(e, "url")), token = Json.str(Json.at(e, "token"));
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(line, StandardCharsets.UTF_8)).build();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (r.statusCode() == 202) return null;
        if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode());
        return r.body();
    }

    /** A JSON-RPC error answer. Kept here, not in the server, so the bridge loads without Open Suite's classes. */
    static String rpcError(Object id, int code, String message) {
        return Json.write(Json.map("jsonrpc", "2.0", "id", id, "error", Json.map("code", (long) code, "message", message)));
    }

    /** A JSON-RPC error for each request in the line, none for notifications. */
    static String failure(String line, String message) {
        Object msg;
        try { msg = Json.parse(line); } catch (IllegalArgumentException ex) { return rpcError(null, -32700, "Parse error"); }
        if (msg instanceof List<?> batch) {
            StringBuilder sb = new StringBuilder("[");
            for (Object m : batch) {
                Map<String, Object> o = Json.obj(m);
                if (!o.containsKey("id")) continue;
                if (sb.length() > 1) sb.append(',');
                sb.append(rpcError(o.get("id"), -32000, message));
            }
            return sb.length() == 1 ? null : sb.append(']').toString();
        }
        Map<String, Object> o = Json.obj(msg);
        return o.containsKey("id") ? rpcError(o.get("id"), -32000, message) : null;
    }
}
