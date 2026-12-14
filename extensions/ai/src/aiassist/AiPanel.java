package aiassist;

import opensuite.core.HttpMessage;
import opensuite.core.HttpService;
import opensuite.core.Issue;
import opensuite.core.SuiteContext;
import opensuite.ui.Sections;
import opensuite.ui.Theme;
import opensuite.ui.Ui;

import javax.swing.*;
import javax.swing.event.AncestorEvent;
import javax.swing.event.AncestorListener;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;

/** The extension's three pages: Assistant, Agents (MCP) and Settings. */
final class AiPanel {
    private final SuiteContext ctx;
    private final AiConfig cfg;
    private final Map<String, Provider> providers;
    private final ExecutorService work;
    private McpServer mcp;

    // Assistant
    private final List<Provider.Msg> history = new ArrayList<>();
    private final Set<String> confirmed = new HashSet<>();
    private JPanel assistant;
    private JComboBox<String> providerBox;
    private JLabel destination;
    private JTextPane transcript;
    private JTextArea input;
    private JButton send, stop;
    private JPanel attachRow;
    private JLabel attachLabel;
    private Attachment attachment;
    private JComboBox<IssueItem> issueBox;
    private JPanel payloadPane;
    private DefaultListModel<String> payloadModel;
    private JList<String> payloadList;
    private JButton toRepeater;
    private PayloadTarget payloadTarget;
    private volatile Provider.Call current;
    private JLabel working;
    private Timer clock;

    // Agents
    private JCheckBox mcpOn, mcpActions;
    private JTextField mcpPort;
    private JLabel mcpStatus;
    private JComboBox<String> clientBox;
    private JTextArea snippet;
    private JTextArea activity;

    private record Attachment(HttpService svc, HttpMessage req, HttpMessage resp) {}
    private record PayloadTarget(HttpService svc, HttpMessage req, int[] raw) {}
    private record IssueItem(int index, Issue issue) {
        @Override public String toString() {
            String sev = issue.severity() == null ? "" : issue.severity().label();
            String where = issue.service() == null ? "" : issue.service().host() + Prompts.nz(issue.path());
            return "[" + sev + "] " + issue.title() + "  ·  " + Ui.truncate(where, 60);
        }
    }

    AiPanel(SuiteContext ctx, AiConfig cfg, Map<String, Provider> providers, ExecutorService work) {
        this.ctx = ctx;
        this.cfg = cfg;
        this.providers = providers;
        this.work = work;
    }

    void attachMcp(McpServer m) { this.mcp = m; }

    private static void edt(Runnable r) {
        if (SwingUtilities.isEventDispatchThread()) r.run(); else SwingUtilities.invokeLater(r);
    }

    // ------------------------------------------------------------------ Assistant

    JComponent assistant() {
        assistant = new JPanel(new BorderLayout());
        assistant.setBackground(Theme.BG);

        List<String> ids = new ArrayList<>(providers.keySet());
        String[] labels = ids.stream().map(id -> providers.get(id).label()).toArray(String[]::new);
        providerBox = Ui.comboAsWritten(labels);
        int chosen = ids.indexOf(cfg.get(AiConfig.PROVIDER, OpenAiCompatible.LM_STUDIO.id()));
        providerBox.setSelectedIndex(Math.max(0, chosen));
        providerBox.addActionListener(e -> {
            cfg.set(AiConfig.PROVIDER, ids.get(providerBox.getSelectedIndex()));
            showDestination();
        });
        destination = new JLabel();
        destination.setFont(Ui.PLAIN);
        JButton newChat = Ui.button("New chat", "Clear the conversation");
        newChat.addActionListener(e -> newChat());
        JPanel top = new JPanel(new BorderLayout(10, 0));
        top.setOpaque(false);
        top.setBorder(Ui.pad(8, 10, 6, 10));
        JPanel left = Ui.row(Ui.label("Model:"), providerBox, destination);
        top.add(left, BorderLayout.CENTER);
        top.add(newChat, BorderLayout.EAST);

        issueBox = new JComboBox<>();
        issueBox.setFont(Ui.PLAIN);
        issueBox.setPrototypeDisplayValue(null);
        JButton triage = Ui.button("Triage finding", "Ask whether the chosen finding is real, how to confirm it and how to fix it");
        triage.addActionListener(e -> triageChosen());
        JButton reload = Ui.button("Reload", "Reload the list of findings");
        reload.addActionListener(e -> reloadIssues());
        JPanel issues = new JPanel(new BorderLayout(8, 0));
        issues.setOpaque(false);
        issues.setBorder(Ui.pad(0, 10, 6, 10));
        issues.add(Ui.label("Finding:"), BorderLayout.WEST);
        issues.add(issueBox, BorderLayout.CENTER);
        issues.add(Ui.row(triage, reload), BorderLayout.EAST);
        JPanel north = new JPanel(new BorderLayout());
        north.setOpaque(false);
        north.add(top, BorderLayout.NORTH);
        north.add(issues, BorderLayout.SOUTH);
        assistant.add(north, BorderLayout.NORTH);

        transcript = new JTextPane();
        transcript.setEditable(false);
        transcript.setFont(Ui.PLAIN);
        transcript.setBorder(Ui.pad(10, 12, 10, 12));
        JScrollPane ts = new JScrollPane(transcript);
        ts.setBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, Theme.BORDER));

        payloadModel = new DefaultListModel<>();
        payloadList = new JList<>(payloadModel);
        payloadList.setFont(Ui.MONO);
        toRepeater = Ui.button("Open in Repeater", "Put the chosen payload at the marked insertion point and open the request in Repeater");
        toRepeater.addActionListener(e -> payloadToRepeater());
        JButton copy = Ui.button("Copy all", "Copy every payload, one per line");
        copy.addActionListener(e -> copy(String.join("\n", java.util.Collections.list(payloadModel.elements()))));
        payloadPane = new JPanel(new BorderLayout(0, 6));
        payloadPane.setBackground(Theme.BG);
        payloadPane.setBorder(Ui.pad(8, 8, 8, 10));
        payloadPane.add(Ui.bold("Payloads"), BorderLayout.NORTH);
        JScrollPane ps = new JScrollPane(payloadList);
        ps.setPreferredSize(new Dimension(Ui.wide(260), 100));
        payloadPane.add(ps, BorderLayout.CENTER);
        payloadPane.add(Ui.vbox(toRepeater, copy), BorderLayout.SOUTH);
        payloadPane.setVisible(false);

        JPanel center = new JPanel(new BorderLayout());
        center.add(ts, BorderLayout.CENTER);
        center.add(payloadPane, BorderLayout.EAST);
        assistant.add(center, BorderLayout.CENTER);

        attachLabel = new JLabel();
        attachLabel.setFont(Ui.PLAIN);
        JButton drop = Ui.button("Remove", "Don't include this exchange");
        drop.addActionListener(e -> setAttachment(null));
        attachRow = new JPanel(new BorderLayout(8, 0));
        attachRow.setOpaque(false);
        attachRow.setBorder(Ui.pad(6, 10, 0, 10));
        attachRow.add(attachLabel, BorderLayout.CENTER);
        attachRow.add(drop, BorderLayout.EAST);
        attachRow.setVisible(false);

        input = new JTextArea(3, 40);
        input.setFont(Ui.PLAIN);
        input.setLineWrap(true);
        input.setWrapStyleWord(true);
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), "send");
        input.getActionMap().put("send", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { sendTyped(); } });
        send = Ui.button("Send", "Send (Ctrl+Enter)");
        send.addActionListener(e -> sendTyped());
        stop = Ui.button("Stop", "Stop the answer (Esc)");
        stop.setEnabled(false);
        stop.addActionListener(e -> cancel());
        // Neither button keeps the focus: disabling a focused one would push the focus,
        // and with it the visible page, onto another tab. The keyboard uses Ctrl+Enter and Esc.
        send.setFocusable(false);
        stop.setFocusable(false);
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "stop");
        input.getActionMap().put("stop", new AbstractAction() { @Override public void actionPerformed(ActionEvent e) { cancel(); } });
        JScrollPane is = new JScrollPane(input);
        JPanel buttons = new JPanel(new GridLayout(2, 1, 0, 6));
        buttons.setOpaque(false);
        buttons.add(send);
        buttons.add(stop);
        working = new JLabel(" ");
        working.setFont(Ui.PLAIN);
        working.setForeground(Theme.MUTED);
        working.setBorder(Ui.pad(0, 10, 0, 10));
        JPanel inputRow = new JPanel(new BorderLayout(8, 0));
        inputRow.setOpaque(false);
        inputRow.setBorder(Ui.pad(6, 10, 10, 10));
        inputRow.add(is, BorderLayout.CENTER);
        inputRow.add(buttons, BorderLayout.EAST);
        JPanel south = new JPanel(new BorderLayout());
        south.setOpaque(false);
        JPanel above = new JPanel(new BorderLayout());
        above.setOpaque(false);
        above.add(attachRow, BorderLayout.CENTER);
        above.add(working, BorderLayout.SOUTH);
        south.add(above, BorderLayout.NORTH);
        south.add(inputRow, BorderLayout.CENTER);
        assistant.add(south, BorderLayout.SOUTH);

        assistant.addAncestorListener(new AncestorListener() {
            @Override public void ancestorAdded(AncestorEvent e) { reloadIssues(); showDestination(); }
            @Override public void ancestorRemoved(AncestorEvent e) { }
            @Override public void ancestorMoved(AncestorEvent e) { }
        });
        showDestination();
        note("Ask about traffic, or right-click a request in the history, site map or an editor and choose Extensions > ai. "
                + "Credential headers are masked before anything is sent (Settings). Nothing is sent until you ask.");
        return assistant;
    }

    private Provider provider() {
        List<String> ids = new ArrayList<>(providers.keySet());
        int i = providerBox == null ? Math.max(0, ids.indexOf(cfg.get(AiConfig.PROVIDER, ""))) : providerBox.getSelectedIndex();
        return providers.get(ids.get(Math.max(0, i)));
    }

    private String providerId(Provider p) {
        for (Map.Entry<String, Provider> e : providers.entrySet()) if (e.getValue() == p) return e.getKey();
        return "";
    }

    private void showDestination() {
        if (destination == null) return;
        Provider p = provider();
        destination.setText(p.destination());
        destination.setForeground(p.local() ? Theme.OK : new Color(0xB0, 0x60, 0x00));
        destination.setToolTipText(p.local() ? "Nothing leaves this computer." : "The question, with any attached request and response, leaves this computer.");
    }

    private void newChat() {
        cancel();
        history.clear();
        transcript.setText("");
        payloadPane.setVisible(false);
        payloadTarget = null;
        setAttachment(null);
    }

    private void reloadIssues() {
        if (issueBox == null) return;
        Object was = issueBox.getSelectedItem();
        List<Issue> all = ctx.issues();
        DefaultComboBoxModel<IssueItem> m = new DefaultComboBoxModel<>();
        for (int i = 0; i < all.size(); i++) m.addElement(new IssueItem(i, all.get(i)));
        issueBox.setModel(m);
        if (was instanceof IssueItem w) for (int i = 0; i < m.getSize(); i++) if (m.getElementAt(i).issue() == w.issue()) issueBox.setSelectedIndex(i);
        issueBox.setEnabled(m.getSize() > 0);
    }

    private void triageChosen() {
        if (!(issueBox.getSelectedItem() instanceof IssueItem item)) {
            note("No findings yet. Run a scan, then choose a finding here.");
            return;
        }
        newChat();
        ask("Triage: " + item.issue().title(), Prompts.triage(item.issue(), redact(), maxChars()), null);
    }

    private boolean redact() { return cfg.bool(AiConfig.REDACT, true); }
    private int maxChars() { return Math.max(4000, cfg.integer(AiConfig.MAX_CHARS, 60000)); }

    /** Brings the ai tab to the front: each tabbed pane above the panel selects the branch holding it. */
    private void reveal() {
        Component c = assistant;
        while (c != null && c.getParent() != null) {
            if (c.getParent() instanceof JTabbedPane tp) tp.setSelectedComponent(c);
            c = c.getParent();
        }
        if (input != null) input.requestFocusInWindow();
    }

    void explain(HttpService svc, HttpMessage req, HttpMessage resp) {
        edt(() -> {
            reveal();
            newChat();
            String what = req != null ? req.method() + " " + (svc == null ? "" : svc.url()) + Prompts.nz(req.path()) : "a response";
            ask("Explain " + what, Prompts.explain(svc, req, resp, redact(), maxChars()), null);
        });
    }

    void payloads(HttpService svc, HttpMessage req, int[] raw) {
        edt(() -> {
            reveal();
            newChat();
            PayloadTarget t = new PayloadTarget(svc, req.copy(), raw);
            String what = raw != null
                    ? "Payloads for “" + Ui.truncate(new String(req.raw(), raw[0], raw[1] - raw[0], java.nio.charset.StandardCharsets.UTF_8), 60)
                      + "” (if that is not what you selected, select it again in the Raw view)"
                    : "Payloads for " + req.method() + " " + Prompts.nz(req.path());
            ask(what, Prompts.payloads(svc, req, raw, redact(), maxChars()), answer -> showPayloads(t, answer));
        });
    }

    void attach(HttpService svc, HttpMessage req, HttpMessage resp) {
        edt(() -> {
            reveal();
            setAttachment(new Attachment(svc, req == null ? null : req.copy(), resp == null ? null : resp.copy()));
        });
    }

    private void setAttachment(Attachment a) {
        attachment = a;
        if (attachRow == null) return;
        if (a == null) attachRow.setVisible(false);
        else {
            String what = a.req() != null ? a.req().method() + " " + (a.svc() == null ? "" : a.svc().url()) + Prompts.nz(a.req().path()) : "a response";
            attachLabel.setText("Included with your next question: " + Ui.truncate(what, 90));
            attachRow.setVisible(true);
        }
        attachRow.revalidate();
    }

    private void sendTyped() {
        String q = input.getText().strip();
        if (q.isEmpty() || current != null) return;
        input.setText("");
        String prompt = q;
        if (attachment != null) {
            prompt = q + "\n\n" + Prompts.exchange(attachment.svc(), attachment.req(), attachment.resp(), redact(), maxChars());
            setAttachment(null);
        }
        ask(q, prompt, null);
    }

    /** Sends one question: shows {@code shown}, sends {@code prompt}, and streams the answer in. */
    private void ask(String shown, String prompt, Consumer<String> after) {
        Provider p = provider();
        if (!p.local() && !confirm(p)) return;
        heading("You");
        body(shown + "\n");
        history.add(Provider.Msg.user(prompt));
        List<Provider.Msg> sent = List.copyOf(history);
        heading(p.label());
        int start = transcript.getDocument().getLength();
        Provider.Call call = new Provider.Call();
        current = call;
        send.setEnabled(false);
        stop.setEnabled(true);
        long began = System.currentTimeMillis();
        int[] seen = {0};
        if (clock != null) clock.stop();
        clock = new Timer(1000, e -> {
            long secs = (System.currentTimeMillis() - began) / 1000;
            working.setText((seen[0] == 0 ? p.label() + " is working… " : "Answering… ") + secs + " s");
        });
        clock.setInitialDelay(0);
        clock.start();
        work.submit(() -> {
            try {
                Provider.Msg answer = p.chat(Prompts.SYSTEM, sent, t -> edt(() -> { seen[0]++; body(t); }), call);
                edt(() -> {
                    if (call.cancelled() || answer.text().isBlank()) {
                        // A stopped or empty answer is not kept: a half-streamed turn (a thinking block
                        // without its signature, an empty text) would be rejected on the next question.
                        history.remove(history.size() - 1);
                        note(call.cancelled() ? "Stopped. Ask again to continue." : "The model gave no answer.");
                        return;
                    }
                    history.add(answer);
                    format(start);
                    body("\n");
                    if (after != null && !call.cancelled()) after.accept(answer.text());
                });
            } catch (Provider.Failure f) {
                edt(() -> { history.remove(history.size() - 1); error(f.getMessage()); });
            } catch (Exception e) {
                edt(() -> {
                    history.remove(history.size() - 1);
                    if (call.cancelled()) note("Stopped.");
                    else error(e.getClass().getSimpleName() + ": " + e.getMessage());
                });
            } finally {
                edt(() -> {
                    if (current == call) {
                        current = null;
                        clock.stop();
                        working.setText(" ");
                    }
                    send.setEnabled(true);
                    stop.setEnabled(false);
                });
            }
        });
    }

    /** Asks once per provider before traffic leaves the computer. */
    private boolean confirm(Provider p) {
        String id = providerId(p);
        if (confirmed.contains(id) || cfg.bool("confirmed." + id, false)) return true;
        JCheckBox remember = new JCheckBox("Don't ask again for " + p.label());
        Object[] body = {
            "This question, with any request and response it includes, will be sent to:",
            p.destination(),
            redact() ? "Authorization, Cookie and similar headers are masked first." : "Credential headers are NOT masked (Settings).",
            " ", remember
        };
        int r = JOptionPane.showConfirmDialog(assistant, body, "Send to " + p.label() + "?", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (r != JOptionPane.OK_OPTION) return false;
        confirmed.add(id);
        if (remember.isSelected()) cfg.set("confirmed." + id, "true");
        return true;
    }

    void cancel() {
        Provider.Call c = current;
        if (c != null) c.cancel();
    }

    private void showPayloads(PayloadTarget t, String answer) {
        List<String> list = Prompts.payloadList(answer);
        payloadModel.clear();
        for (String s : list) payloadModel.addElement(s);
        payloadTarget = t;
        toRepeater.setEnabled(t.raw() != null && !list.isEmpty());
        toRepeater.setToolTipText(t.raw() != null ? "Put the chosen payload at the marked insertion point and open the request in Repeater"
                : "Select text in a request editor before asking, to mark where payloads go");
        if (!list.isEmpty()) payloadList.setSelectedIndex(0);
        payloadPane.setVisible(!list.isEmpty());
        payloadPane.revalidate();
    }

    private void payloadToRepeater() {
        PayloadTarget t = payloadTarget;
        String p = payloadList.getSelectedValue();
        if (t == null || t.raw() == null || p == null) return;
        ctx.sendTo("repeater", t.svc(), Prompts.splice(t.req(), t.raw(), p), null, "ai payload");
    }

    private static void copy(String s) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
    }

    /**
     * Shows a finished answer's Markdown as formatting: headings and **bold** in
     * bold, `code` and fenced blocks in a fixed font on a tint, rules dropped.
     * The answer streams in as plain text; this runs once it is complete.
     */
    private void format(int start) {
        StyledDocument d = transcript.getStyledDocument();
        String text;
        try { text = d.getText(start, d.getLength() - start); } catch (BadLocationException e) { return; }
        if (text.isBlank()) return;
        try { d.remove(start, d.getLength() - start); } catch (BadLocationException e) { return; }
        boolean code = false;
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String nl = i < lines.length - 1 ? "\n" : "";
            if (line.strip().startsWith("```")) { code = !code; continue; }
            if (code) { insert(line + nl, codeStyle(true)); continue; }
            if (line.strip().matches("(-{3,}|\\*{3,}|_{3,})")) continue;
            java.util.regex.Matcher h = java.util.regex.Pattern.compile("^#{1,6}\\s+(.*)").matcher(line);
            if (h.find()) {
                SimpleAttributeSet a = plain();
                StyleConstants.setBold(a, true);
                insert(h.group(1).replace("**", "") + nl, a);
                continue;
            }
            inline(line.replaceFirst("^(\\s*)[-*] ", "$1• ") + nl);
        }
        transcript.setCaretPosition(d.getLength());
    }

    /** One line's **bold** and `code` spans. */
    private void inline(String line) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\*\\*(.+?)\\*\\*|`([^`]+)`").matcher(line);
        int at = 0;
        while (m.find()) {
            insert(line.substring(at, m.start()), plain());
            if (m.group(1) != null) {
                SimpleAttributeSet b = plain();
                StyleConstants.setBold(b, true);
                insert(m.group(1), b);
            } else insert(m.group(2), codeStyle(false));
            at = m.end();
        }
        insert(line.substring(at), plain());
    }

    private static SimpleAttributeSet plain() {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, Theme.TEXT);
        return a;
    }

    private static SimpleAttributeSet codeStyle(boolean block) {
        SimpleAttributeSet a = plain();
        StyleConstants.setFontFamily(a, Ui.MONO.getFamily());
        StyleConstants.setBackground(a, block ? Theme.SURFACE : Theme.SURFACE_2);
        return a;
    }

    private void heading(String who) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setBold(a, true);
        StyleConstants.setForeground(a, Theme.ACCENT);
        insert((transcript.getDocument().getLength() == 0 ? "" : "\n") + who + "\n", a);
    }

    private void body(String text) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, Theme.TEXT);
        insert(text, a);
    }

    private void note(String text) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setItalic(a, true);
        StyleConstants.setForeground(a, Theme.MUTED);
        insert((transcript.getDocument().getLength() == 0 ? "" : "\n") + text + "\n", a);
    }

    private void error(String text) {
        SimpleAttributeSet a = new SimpleAttributeSet();
        StyleConstants.setForeground(a, Ui.ERROR_RED);
        insert(text + "\n", a);
    }

    private void insert(String s, SimpleAttributeSet a) {
        StyledDocument d = transcript.getStyledDocument();
        try { d.insertString(d.getLength(), s, a); } catch (BadLocationException ignored) { }
        transcript.setCaretPosition(d.getLength());
    }

    // ------------------------------------------------------------------ Agents (MCP)

    JComponent agents() {
        mcpOn = Ui.check("Run the MCP server", cfg.bool(AiConfig.MCP_ON, false));
        mcpPort = Ui.field(String.valueOf(cfg.integer(AiConfig.MCP_PORT, 8770)), 6);
        mcpStatus = new JLabel();
        mcpStatus.setFont(Ui.PLAIN);
        mcpOn.addActionListener(e -> toggleMcp());
        mcpActions = Ui.check("Let agents send requests and start scans (in-scope targets only)", cfg.bool(AiConfig.MCP_ACTIONS, false));
        mcpActions.addActionListener(e -> cfg.set(AiConfig.MCP_ACTIONS, String.valueOf(mcpActions.isSelected())));

        JPanel server = Sections.section("MCP server",
                "Lets coding agents in your IDE or terminal (Claude Code, Codex, Antigravity, VS Code) read Open Suite's history, "
                        + "scope and findings, and open requests in Repeater. It listens on this computer only and needs a token.",
                Ui.row(mcpOn, Ui.label("Port:"), mcpPort, mcpStatus), Sections.gap(6), mcpActions, Sections.gap(4),
                Sections.text("With the second box ticked, agents may also send requests and start scans, but only to targets in "
                        + "Target > Scope. Everything they send is recorded in the history under the tool \"ai agent\"."));

        String[] clients = {"Claude Code", "Codex", "Antigravity", "VS Code / Cursor", "Any client over HTTP"};
        clientBox = Ui.comboAsWritten(clients);
        snippet = new JTextArea(9, 70);
        snippet.setFont(Ui.MONO);
        snippet.setEditable(false);
        snippet.setLineWrap(true);
        clientBox.addActionListener(e -> showSnippet());
        JButton copy = Ui.button("Copy", "Copy this setup");
        copy.addActionListener(e -> copy(snippet.getText()));
        JScrollPane ss = new JScrollPane(snippet);
        JPanel connect = Sections.section("Connect a client",
                "Add Open Suite to the agent once. It starts a small bridge that finds the running server by itself, so these settings hold no secret.",
                Ui.row(Ui.label("Client:"), clientBox, copy), Sections.gap(6), Sections.fill(ss));

        activity = new JTextArea(8, 70);
        activity.setFont(Ui.MONO);
        activity.setEditable(false);
        JPanel log = Sections.section("Activity", "What agents asked for, newest last.", Sections.fill(new JScrollPane(activity)));

        showSnippet();
        refreshMcp();
        return top(Sections.page(server, connect, log));
    }

    private void toggleMcp() {
        boolean on = mcpOn.isSelected();
        int port;
        try { port = Integer.parseInt(mcpPort.getText().trim()); } catch (NumberFormatException e) { port = 8770; }
        cfg.set(AiConfig.MCP_ON, String.valueOf(on));
        cfg.set(AiConfig.MCP_PORT, String.valueOf(port));
        int p = port;
        work.submit(() -> {
            try {
                if (on) mcp.start(p); else mcp.stop();
            } catch (Exception e) {
                log("MCP server could not start on port " + p + ": " + e.getMessage());
            }
            refreshMcp();
        });
    }

    void refreshMcp() {
        edt(() -> {
            if (mcpStatus == null || mcp == null) return;
            boolean running = mcp.running();
            mcpOn.setSelected(running);
            mcpStatus.setText(running ? "Running at http://127.0.0.1:" + mcp.port() + "/mcp" : "Off");
            mcpStatus.setForeground(running ? Theme.OK : Theme.MUTED);
            mcpPort.setEnabled(!running);
            showSnippet();
        });
    }

    void log(String line) {
        String stamped = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + "  " + line + "\n";
        edt(() -> {
            if (activity == null) return;
            activity.append(stamped);
            String t = activity.getText();
            if (t.length() > 40_000) activity.setText(t.substring(t.length() - 30_000));
            activity.setCaretPosition(activity.getDocument().getLength());
        });
    }

    private static boolean windows() { return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"); }

    static String javaExe() { return Path.of(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString(); }

    static String jarPath() {
        try {
            return Path.of(AiExtension.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        } catch (Exception e) {
            return "opensuite-ai.jar";
        }
    }

    private void showSnippet() {
        if (snippet == null) return;
        String java = javaExe(), jar = jarPath();
        List<String> args = List.of("-cp", jar, "aiassist.McpBridge");
        String text = switch (clientBox.getSelectedIndex()) {
            case 0 -> "# Run once in a terminal:\nclaude mcp add --scope user open-suite -- \"" + java + "\" -cp \"" + jar + "\" aiassist.McpBridge\n\n"
                    + "# Then in Claude Code: /mcp shows open-suite; ask, for example,\n# \"use open-suite to list the high findings and confirm the first one\".";
            case 1 -> "# Add to ~/.codex/config.toml (" + Path.of(System.getProperty("user.home"), ".codex", "config.toml") + "):\n\n"
                    + "[mcp_servers.open-suite]\ncommand = '" + java + "'\nargs = ['-cp', '" + jar + "', 'aiassist.McpBridge']\n"
                    + "startup_timeout_sec = 20\n";
            case 2 -> "// Add under \"mcpServers\" in Antigravity's mcp_config.json\n// ("
                    + Path.of(System.getProperty("user.home"), ".gemini", "antigravity", "mcp_config.json")
                    + "; Agent panel > ⋯ > MCP Servers > Manage > View raw config):\n\n"
                    + "\"open-suite\": " + Json.write(Json.map("command", java, "args", args)) + "\n";
            case 3 -> "// .vscode/mcp.json in a workspace, or the user mcp.json (Command Palette: MCP: Open User Configuration).\n"
                    + "// Cursor: ~/.cursor/mcp.json, under \"mcpServers\" instead of \"servers\".\n\n"
                    + Json.write(Json.map("servers", Json.map("open-suite", Json.map("type", "stdio", "command", java, "args", args)))) + "\n";
            default -> {
                String url = mcp != null && mcp.running() ? "http://127.0.0.1:" + mcp.port() + "/mcp" : "http://127.0.0.1:" + cfg.integer(AiConfig.MCP_PORT, 8770) + "/mcp";
                yield "# Streamable HTTP, for clients that connect to a URL. This text holds the token: keep it private.\n"
                        + "URL:     " + url + "\nHeader:  Authorization: Bearer " + cfg.mcpToken() + "\n\n"
                        + "# Claude Code over HTTP:\nclaude mcp add --scope user --transport http open-suite " + url
                        + " --header \"Authorization: Bearer " + cfg.mcpToken() + "\"\n";
            }
        };
        snippet.setText(text);
        snippet.setCaretPosition(0);
    }

    // ------------------------------------------------------------------ Settings

    JComponent settings() {
        JCheckBox redact = Ui.check("Mask Authorization, Cookie, Set-Cookie and API-key headers before sending", cfg.bool(AiConfig.REDACT, true));
        redact.addActionListener(e -> cfg.set(AiConfig.REDACT, String.valueOf(redact.isSelected())));
        JTextField max = bind(Ui.field("", 8), AiConfig.MAX_CHARS, "60000");
        JPanel data = Sections.section("What is sent",
                "Applies to every provider and to the MCP server. Long bodies are cut to the limit, and the cut is marked so the model knows.",
                Sections.column(6, redact, Ui.form("Most characters of traffic per question:", max)));

        OpenAiCompatible lm = (OpenAiCompatible) providers.get(OpenAiCompatible.LM_STUDIO.id());
        JComboBox<String> lmModel = modelCombo(lm);
        JPanel lmSection = Sections.section("LM Studio",
                "A model running in LM Studio on this computer; nothing leaves it. Start the server in LM Studio's Developer tab "
                        + "(or run `lms server start`) and load a model. With no model named, the first loaded one is used.",
                Ui.form("Server:", bind(Ui.field("", 30), "lmstudio.url", OpenAiCompatible.LM_STUDIO.defaultBase()),
                        "Model:", Ui.row(lmModel, loadModels(lm, lmModel))));

        JComboBox<String> effort = Ui.comboAsWritten(new String[]{"low", "medium", "high", "xhigh", "max", "default"});
        effort.setSelectedItem(cfg.get(AiConfig.EFFORT, "medium"));
        effort.addActionListener(e -> cfg.set(AiConfig.EFFORT, String.valueOf(effort.getSelectedItem())));
        JPanel claude = Sections.section("Claude API",
                "Anthropic's API, billed to your Console account. Leave the key empty to use ANTHROPIC_API_KEY, or the sign-in from `ant auth login`. "
                        + "On models that support it, a request a safety filter declines is retried on a fallback model.",
                Ui.form("Model:", bind(Ui.field("", 24), "claude.model", ClaudeApi.DEFAULT_MODEL),
                        "Effort:", effort,
                        "API key:", bindSecret(Ui.passwordField(""), "claude.key"),
                        "Server:", bind(Ui.field("", 30), "claude.url", "https://api.anthropic.com")));

        OpenAiCompatible oa = (OpenAiCompatible) providers.get(OpenAiCompatible.OPENAI.id());
        JComboBox<String> oaModel = modelCombo(oa);
        JPanel openai = Sections.section("OpenAI API",
                "OpenAI's API (the models Codex uses), billed to your OpenAI account. Leave the key empty to use OPENAI_API_KEY. "
                        + "Name a model, or load the list once the key is set.",
                Ui.form("Model:", Ui.row(oaModel, loadModels(oa, oaModel)),
                        "API key:", bindSecret(Ui.passwordField(""), "openai.key"),
                        "Server:", bind(Ui.field("", 30), "openai.url", OpenAiCompatible.OPENAI.defaultBase())));

        List<Object> cliRows = new ArrayList<>();
        for (Cli.Kind k : Cli.Kind.values()) {
            String found = Cli.find(k.exe);
            JTextField path = bind(Ui.field("", 30), k.id + ".path", "");
            path.setToolTipText(found == null ? "Not found on the PATH" : "Found: " + found + " (leave empty to use it)");
            cliRows.add(k.label + " path:");
            cliRows.add(Ui.row(path, statusLabel(found)));
            cliRows.add("Model:");
            cliRows.add(bind(Ui.field("", 18), k.id + ".model", ""));
        }
        JPanel cli = Sections.section("Command-line agents",
                "Claude Code (`claude -p`), Codex (`codex exec`) and Antigravity (`agy -p`), with the accounts they are signed in to. "
                        + "Each question runs in an empty temporary folder with the agent's tools off or read-only. Leave the model empty for the tool's default.",
                Ui.form(cliRows.toArray()));

        OpenAiCompatible other = (OpenAiCompatible) providers.get(OpenAiCompatible.CUSTOM.id());
        JComboBox<String> otherModel = modelCombo(other);
        JPanel custom = Sections.section("Other OpenAI-compatible server",
                "Ollama, llama.cpp, vLLM or a gateway that speaks the OpenAI chat API. Leave the key empty if it needs none.",
                Ui.form("Server:", bind(Ui.field("", 30), "custom.url", OpenAiCompatible.CUSTOM.defaultBase()),
                        "Model:", Ui.row(otherModel, loadModels(other, otherModel)),
                        "API key:", bindSecret(Ui.passwordField(""), "custom.key")));

        JPanel where = Sections.section("Where settings are kept",
                "In " + cfg.file() + ", outside your projects, so keys never travel in a saved project. Keep that file private.");
        return top(Sections.page(data, lmSection, claude, openai, cli, custom, where));
    }

    /** Opens a page at its top, whichever field took the focus while it was built. */
    private static JComponent top(JComponent page) {
        page.addAncestorListener(new AncestorListener() {
            @Override public void ancestorAdded(AncestorEvent e) {
                if (page instanceof JScrollPane sp) SwingUtilities.invokeLater(() -> sp.getViewport().setViewPosition(new Point(0, 0)));
                page.removeAncestorListener(this);
            }
            @Override public void ancestorRemoved(AncestorEvent e) { }
            @Override public void ancestorMoved(AncestorEvent e) { }
        });
        return page;
    }

    private static JLabel statusLabel(String found) {
        JLabel l = new JLabel(found == null ? "not found" : "found");
        l.setFont(Ui.PLAIN);
        l.setForeground(found == null ? Theme.MUTED : Theme.OK);
        return l;
    }

    private JComboBox<String> modelCombo(OpenAiCompatible p) {
        JComboBox<String> box = new JComboBox<>();
        box.setEditable(true);
        box.setFont(Ui.PLAIN);
        box.setPrototypeDisplayValue("a-model-name-of-some-length-here");
        String key = p.preset().id() + ".model";
        box.setSelectedItem(cfg.get(key, ""));
        box.addActionListener(e -> cfg.set(key, String.valueOf(box.getSelectedItem() == null ? "" : box.getSelectedItem()).trim()));
        Component editor = box.getEditor().getEditorComponent();
        if (editor instanceof JTextComponent t) t.getDocument().addDocumentListener(onChange(() -> cfg.set(key, t.getText().trim())));
        return box;
    }

    private JButton loadModels(OpenAiCompatible p, JComboBox<String> box) {
        JButton b = Ui.button("Load", "Ask the server which models it offers");
        b.addActionListener(e -> {
            b.setEnabled(false);
            work.submit(() -> {
                try {
                    List<String> ids = p.models();
                    edt(() -> {
                        Object was = box.getEditor().getItem();
                        box.removeAllItems();
                        for (String id : ids) box.addItem(id);
                        box.setSelectedItem(was == null || String.valueOf(was).isBlank() ? (ids.isEmpty() ? "" : ids.get(0)) : was);
                        if (ids.isEmpty()) JOptionPane.showMessageDialog(box, "The server offers no models. Load one first.");
                    });
                } catch (Exception ex) {
                    edt(() -> JOptionPane.showMessageDialog(box, "Could not list models: " + ex.getMessage(), "Models", JOptionPane.WARNING_MESSAGE));
                } finally {
                    edt(() -> b.setEnabled(true));
                }
            });
        });
        return b;
    }

    private JTextField bind(JTextField f, String key, String def) {
        f.setText(cfg.get(key, def));
        f.getDocument().addDocumentListener(onChange(() -> {
            String v = f.getText().trim();
            cfg.set(key, v.equals(def) ? "" : v);
            showDestination();
        }));
        return f;
    }

    private JPasswordField bindSecret(JPasswordField f, String key) {
        f.setText(cfg.get(key, ""));
        f.getDocument().addDocumentListener(onChange(() -> cfg.set(key, new String(f.getPassword()).trim())));
        return f;
    }

    private static DocumentListener onChange(Runnable r) {
        return new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { r.run(); }
            @Override public void removeUpdate(DocumentEvent e) { r.run(); }
            @Override public void changedUpdate(DocumentEvent e) { r.run(); }
        };
    }
}
