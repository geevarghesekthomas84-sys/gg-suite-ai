package aiassist;

import opensuite.core.ExtensionHooks;
import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.LogEntry;
import opensuite.core.SuiteContext;
import opensuite.core.ToolModule;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Optional AI assistant for Open Suite. Open Suite itself ships no AI features;
 * this extension adds them for those who want them, and nothing is sent anywhere
 * until it is loaded and asked.
 *
 * <ul>
 *   <li>An "ai" tab: chat, and in the right-click menus of the history, the site
 *       map and the message editors: explain an exchange, suggest payloads for a
 *       marked insertion point, or ask about it. Findings are triaged from the tab.</li>
 *   <li>Providers: LM Studio and other OpenAI-compatible servers (local by default),
 *       the Claude API, the OpenAI API, and the Claude Code, Codex and Antigravity
 *       command-line tools.</li>
 *   <li>An MCP server, off until turned on, so Claude Code, Codex, Antigravity and
 *       IDEs can read traffic and findings and, when allowed, act on in-scope targets.</li>
 * </ul>
 */
public class AiExtension implements ToolModule {
    private final AiConfig cfg = new AiConfig();
    private final ExecutorService work = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("opensuite-ai-", 0).factory());
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final Map<String, Provider> providers = new LinkedHashMap<>();
    private SuiteContext ctx;
    private AiPanel panel;
    private McpServer mcp;
    private ExtensionHooks.MenuItemsProvider menu;

    @Override public String name() { return "ai"; }

    @Override public void init(SuiteContext ctx) {
        this.ctx = ctx;
        OpenAiCompatible lm = new OpenAiCompatible(OpenAiCompatible.LM_STUDIO, cfg, http);
        providers.put(OpenAiCompatible.LM_STUDIO.id(), lm);
        providers.put("claude", new ClaudeApi(cfg, http));
        providers.put(OpenAiCompatible.OPENAI.id(), new OpenAiCompatible(OpenAiCompatible.OPENAI, cfg, http));
        providers.put(Cli.Kind.CLAUDE.id, new Cli(Cli.Kind.CLAUDE, cfg));
        providers.put(Cli.Kind.CODEX.id, new Cli(Cli.Kind.CODEX, cfg));
        providers.put(Cli.Kind.AGY.id, new Cli(Cli.Kind.AGY, cfg));
        providers.put(OpenAiCompatible.CUSTOM.id(), new OpenAiCompatible(OpenAiCompatible.CUSTOM, cfg, http));

        panel = new AiPanel(ctx, cfg, providers, work);
        mcp = new McpServer(ctx, cfg, panel::log);
        panel.attachMcp(mcp);
        if (cfg.bool(AiConfig.MCP_ON, false)) {
            work.submit(() -> {
                try { mcp.start(cfg.integer(AiConfig.MCP_PORT, 8770)); }
                catch (Exception e) { panel.log("MCP server could not start: " + e.getMessage()); }
                panel.refreshMcp();
            });
        }

        menu = context -> {
            List<ExtensionHooks.MenuItem> items = new ArrayList<>();
            HttpService svc;
            HttpMessage req, resp = null;
            int[] raw = null;
            if (context.message() != null) {
                svc = context.service();
                HttpMessage m = context.message();
                if (m.isRequest()) {
                    req = m;
                    if (context.selectionEnd() > context.selectionStart()) raw = Prompts.rawSelection(m, context.selectionStart(), context.selectionEnd());
                } else {
                    resp = m;
                    req = null;
                }
            } else if (context.selected().size() == 1) {
                LogEntry e = context.selected().get(0);
                svc = e.service();
                req = e.request();
                resp = e.response();
            } else {
                return items;
            }
            HttpService s = svc;
            HttpMessage q = req, r = resp;
            int[] point = raw;
            items.add(new ExtensionHooks.MenuItem("Explain with AI", () -> panel.explain(s, q, r)));
            if (q != null) items.add(new ExtensionHooks.MenuItem(point != null ? "Suggest payloads for the selection" : "Suggest payloads with AI",
                    () -> panel.payloads(s, q, point)));
            items.add(new ExtensionHooks.MenuItem("Ask AI about this…", () -> panel.attach(s, q, r)));
            return items;
        };
        ctx.registerMenuItems(menu);
    }

    @Override public Tab[] tabs() {
        return new Tab[]{
            new Tab("Assistant", panel.assistant()),
            new Tab("Agents (MCP)", panel.agents()),
            new Tab("Settings", panel.settings())
        };
    }

    @Override public void shutdown() {
        if (menu != null) ctx.unregisterMenuItems(menu);
        if (panel != null) panel.cancel();
        if (mcp != null) mcp.stop();
        work.shutdownNow();
        try { work.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        http.shutdownNow();
    }
}
