# Open Suite AI

An optional extension for [Open Suite](https://github.com/geevarghesekthomas84-sys/open-suite).

Open Suite ships no AI features, and this extension does not change that: it
lives in its own repository and is a separate jar that Open Suite never builds,
packages or loads unless you add it.
Load it on a machine and network where sending traffic to a model is allowed.
With LM Studio, nothing leaves the computer.

It adds two things:

- **An `ai` tab inside Open Suite.** It has a chat, and in the right-click menus of
  the history, the site map and every message editor, **Extensions > ai** offers:
  - **Explain with AI**: what the request does, and what to test.
  - **Suggest payloads**: select the value in a request editor first, so the
    payloads fit its context. *Open in Repeater* then puts the chosen payload in
    place.
  - **Ask AI about this…**: attaches the exchange to your next question.

  To triage a finding (is it real, how to confirm it, how to fix it), pick it on
  the tab.
- **An MCP server**, so coding agents can use Open Suite's traffic and findings
  from your IDE or terminal: Claude Code, Codex, Antigravity, VS Code and Cursor.

## Models it can use

| Choice | Reaches | Account |
|---|---|---|
| LM Studio (local), the default | `http://localhost:1234/v1`; nothing leaves the computer | none |
| Claude API | `api.anthropic.com`, model `claude-opus-5-5` by default | `ANTHROPIC_API_KEY`, `ant auth login`, or a key in Settings |
| OpenAI API (Codex models) | `api.openai.com` | `OPENAI_API_KEY` or a key in Settings |
| Claude Code CLI | `claude -p` | whatever `claude` is signed in with |
| Codex CLI | `codex exec` | whatever `codex` is signed in with |
| Antigravity CLI | `agy -p` | whatever `agy` is signed in with |
| Other OpenAI-compatible server | Ollama, llama.cpp, vLLM, a gateway | optional key |

The Claude API is called over plain HTTP, not through Anthropic's Java SDK,
because Open Suite takes no dependencies beyond the JDK. Requests use streaming,
an explicit effort level, and the server-side refusal fallback
(`fallbacks: "default"`) on the models that support it. Each answer's thinking
blocks are sent back unchanged on the next turn.

**What is sent.** By default, `Authorization`, `Cookie`, `Set-Cookie` and API-key
headers are masked, and long bodies are cut to 60,000 characters with the cut
marked. The first time you use a provider that leaves the computer, Open Suite
asks before sending. Settings and keys are kept in
`~/.opensuite/ai-assist.properties`, never in a project file, so a shared
project never carries a key.

**Command-line agents** run in an empty temporary folder with their tools off
(`claude --tools ""`) or read-only (`codex --sandbox read-only`, `agy --sandbox`).
The prompt goes in on standard input. They are killed, with their child
processes, when you press Stop. Captured traffic is text an attacker can write,
so treat any agent's answer with that in mind.

## Build and load

The extension compiles against Open Suite's own jar. Check out both
repositories side by side and build Open Suite first:

```sh
git clone https://github.com/geevarghesekthomas84-sys/open-suite.git
git clone https://github.com/geevarghesekthomas84-sys/open-suite-ai.git
(cd open-suite && ./build.sh)    # makes open-suite/dist/opensuite.jar
cd open-suite-ai
./build.sh                       # makes dist/opensuite-ai.jar
./test.sh                        # offline tests; nothing reaches a real model
```

For an Open Suite checkout elsewhere, set `OPENSUITE=/path/to/open-suite`, or
point `OPENSUITE_JAR` at the jar. The JDK in Open Suite's `jdk/` is used when
present; otherwise you need JDK 25 on the PATH. On Windows, run the scripts in
Git Bash.

In Open Suite, choose **Extensions > Installed > Add**, pick Java, and choose
`dist/opensuite-ai.jar`. Tick Auto-reload to keep it loaded at every start.

## Connect a coding agent (MCP)

Turn on **ai > Agents (MCP) > Run the MCP server**. It listens on `127.0.0.1`
only (port 8770 by default), needs a token, and refuses requests from web pages.

Clients start a small bridge, `java -cp opensuite-ai.jar aiassist.McpBridge`.
The bridge reads the server's address and token from `~/.opensuite/ai-mcp.json`,
so client settings hold no secret. The Agents page shows the exact lines for
this machine; in outline:

**Claude Code**

```sh
claude mcp add --scope user open-suite -- "<java>" -cp "<path>/opensuite-ai.jar" aiassist.McpBridge
```

**Codex**, in `~/.codex/config.toml`:

```toml
[mcp_servers.open-suite]
command = '<java>'
args = ['-cp', '<path>/opensuite-ai.jar', 'aiassist.McpBridge']
```

**Antigravity**, in `~/.gemini/antigravity/mcp_config.json` under `mcpServers`:

```json
"open-suite": {"command": "<java>", "args": ["-cp", "<path>/opensuite-ai.jar", "aiassist.McpBridge"]}
```

**VS Code** (`.vscode/mcp.json`) and **Cursor** (`~/.cursor/mcp.json`) take the
same command and args. Clients that connect to a URL can use
`http://127.0.0.1:8770/mcp` with `Authorization: Bearer <token>`; the Agents page
shows the token.

### Tools

| Tool | What it does |
|---|---|
| `list_history` | The proxy history, newest last, filterable |
| `get_message` | One request and response in full; long bodies are cut, and the cut is marked |
| `list_issues`, `get_issue` | Scanner findings, and one in full with evidence |
| `get_scope` | The scope rules, and whether a URL is in scope |
| `send_to_repeater` | Opens a request in Repeater for you to review and send |
| `send_request` | Sends a request and returns the response (see below) |
| `start_scan` | Starts a crawl and audit (see below) |

`send_request` and `start_scan` stay refused until you tick **Let agents send
requests and start scans**, and even then they work only on targets in
**Target > Scope**. Everything an agent sends is recorded in the history under
the tool `ai agent`, and the Agents page logs every call.

## Files

```
open-suite-ai/
  build.sh, test.sh         build and offline tests
  src/aiassist/
    AiExtension.java        entry point: tab, menu items, start and stop
    AiPanel.java            the Assistant, Agents and Settings pages
    ClaudeApi.java          Claude Messages API (streaming, fallbacks, block replay)
    OpenAiCompatible.java   LM Studio, OpenAI, Ollama and other compatible servers
    Cli.java                claude -p, codex exec, agy -p
    Prompts.java            prompts, header masking, cutting, payload splicing
    McpServer.java          MCP over HTTP on the loopback address, with the tools
    McpBridge.java          stdio-to-HTTP bridge (needs only the JDK)
    Json.java, Sse.java     JSON and server-sent events, no dependencies
  tests/aiassist/AiAssistTest.java
```

## License

AGPL-3.0, the same as Open Suite. See [LICENSE](LICENSE).
