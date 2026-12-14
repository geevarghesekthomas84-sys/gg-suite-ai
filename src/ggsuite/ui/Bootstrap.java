package ggsuite.ui;

import ggsuite.core.SuiteContext;
import javax.swing.SwingUtilities;
import java.nio.file.Path;

/** Registers every tool with the suite shell, in tab order. */
public final class Bootstrap {
    private Bootstrap() {}

    /** Registers every tool with the suite shell, in tab order, and returns the loader that runs extensions loaded at run time. */
    public static ggsuite.extensions.ExtensionLoader registerTools(SuiteContext ctx, SuiteFrame frame, Path home) throws Exception {
        // Extensions loaded at run time come and go after the window is built; their loader is made here so it lives as long as the shell,
        // and keeps its list under the home folder so the extensions load again next time.
        ggsuite.extensions.ExtensionLoader extensions =
                new ggsuite.extensions.ExtensionLoader(ctx, frame, home.resolve("extensions.tsv"));

        // Top-level tabs, one per tool. WebSockets lives
        // under Proxy; session handling is a window from the menu; CSRF PoC and
        // content discovery are right-click engagement tools (registered below).
        frame.register(new ggsuite.dashboard.DashboardTool());
        frame.register(new ggsuite.target.TargetTool());
        frame.register(new ggsuite.proxy.ProxyTool());
        frame.register(new ggsuite.scanner.ScannerTool());
        frame.register(new ggsuite.intruder.IntruderTool(ctx));
        frame.register(new ggsuite.repeater.RepeaterTool());
        frame.register(new ggsuite.collaborator.CollaboratorTool());
        frame.register(new ggsuite.sequencer.SequencerTool());
        frame.register(new ggsuite.decoder.DecoderTool());
        frame.register(new ggsuite.comparer.ComparerTool());
        frame.register(new ggsuite.logger.LoggerTool());
        frame.register(new ggsuite.organizer.OrganizerTool());
        frame.register(new ggsuite.locator.LocatorTool());
        frame.register(new ggsuite.extensions.ExtensionsTool(extensions));
        frame.register(new ggsuite.discover.DiscoverTool());

        registerEngagementActions(ctx);
        return extensions;
    }

    /**
     * Right-click actions that open their own window (engagement tools),
     * plus the session-macro recorder, all surfaced through the "send to ..."
     * context menu rather than as main tabs.
     */
    private static void registerEngagementActions(SuiteContext ctx) {
        // Registered in the order the submenu lists them.
        ctx.registerSink("find references", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new ggsuite.engagement.FindWindow(ctx, ggsuite.engagement.FindWindow.Kind.REFERENCES, svc, req).setVisible(true)));
        ctx.registerSink("find comments", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new ggsuite.engagement.FindWindow(ctx, ggsuite.engagement.FindWindow.Kind.COMMENTS, svc, req).setVisible(true)));
        ctx.registerSink("find scripts", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new ggsuite.engagement.FindWindow(ctx, ggsuite.engagement.FindWindow.Kind.SCRIPTS, svc, req).setVisible(true)));
        ctx.registerSink("analyse target", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new ggsuite.engagement.AnalysisWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("compare site maps", (svc, req, resp, cap) -> SwingUtilities.invokeLater(() ->
                new ggsuite.engagement.CompareSiteMapsWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("CSRF PoC", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new ggsuite.csrf.CsrfWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("clickjacking PoC", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new ggsuite.clickjack.ClickjackWindow(ctx, svc, req).setVisible(true)));
        ctx.registerSink("content discovery", (svc, req, resp, cap) ->
                SwingUtilities.invokeLater(() -> new ggsuite.discovery.DiscoveryWindow(ctx, svc).setVisible(true)));
        ctx.registerSink("session macro", (svc, req, resp, cap) ->
                ctx.sessions().recordToMacro(svc, req));
    }
}
