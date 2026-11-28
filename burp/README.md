# Insomnia MCP — Burp Suite Extension

A Burp Suite extension (Java / **Montoya API**) that bridges Burp to the
**Insomnia / Dominator MCP server** (`mcp.insom.ai`). Any request or response you
capture in Burp can be sent straight to the full Insomnia offensive toolkit —
the full live toolkit (≈118 tools on the hosted cloud, more on a local server — the live tools/list is the source of truth): web scan, SQLi/NoSQLi, `webexploit` (XSS/RCE/SSRF/LFI/SSTI/XXE),
1‑day/N‑day sweep, GraphQL/API audit, JWT, CSRF PoC, request replay, recon, and
everything else the MCP exposes — and every tool is also runnable ad‑hoc from a
dedicated **Insomnia** suite tab.

It talks the standard **MCP Streamable‑HTTP** transport (JSON‑RPC 2.0 over
`POST /mcp`), so it works against the hosted `mcp.insom.ai` or any self‑hosted
Insomnia MCP server.

---

## What you can do

**From the context menu** (right‑click any request/response in Proxy history,
Site map, Repeater, Intruder, or a message editor):

- **Send to Insomnia ▸ `<tool>`** — curated quick‑send list (scan, sqli,
  webexploit, graphql, api, oneday, jwt, csrf, apikey, audit, cve, passive,
  request, http). The captured URL / method / headers / body are auto‑mapped
  onto the tool's parameters.
- **Open in Insomnia tab (choose tool)…** — loads the request into the tab so
  you can pick *any* of the the live toolkit and edit parameters before running.
- **Replay via `insomnia_request` (run now)** — one‑click replay of the exact
  request through the Insomnia HTTP client.

**From the Insomnia suite tab:**

- Configure the **MCP endpoint** (default `https://mcp.insom.ai/mcp`) and your
  **API key** (Bearer `insom_…`). Settings persist across Burp restarts.
- **Connect / Refresh tools** — handshakes with the server and lists every tool
  live (so you always see exactly what your account/tier exposes).
- **Searchable tool list** with descriptions; a **dynamic parameter form** built
  from each tool's input schema (required fields flagged, booleans as
  checkboxes, headers/body as text areas, defaults pre‑filled).
- **Run tool** and read the streamed result in the output console.
- **Copy call JSON** — copies the exact `tools/call` payload for reuse elsewhere.

Auto‑mapping of a captured request → tool arguments:

| Captured | Mapped onto tool params named |
|----------|-------------------------------|
| full URL | `target`, `url`, `t` |
| host     | `host` |
| method   | `method` |
| headers  | `headers` (`K: V` newline block) |
| body     | `body`, `data`, `d` |
| 1st param| `param` |

Anything a tool declares that can't be auto‑filled is left for you to edit in
the form before running.

---

## Build

You need a **JDK 17+** (the repo was built/tested with Temurin 25). No Burp
install is needed to build — the Montoya API jar is fetched from Maven Central
as a *compile‑only* dependency (Burp provides it at runtime).

### Option A — no build tool (just a JDK)

Windows (PowerShell):

```powershell
cd integrations\burp
powershell -ExecutionPolicy Bypass -File build.ps1
# -> dist\insomnia-burp.jar
```

Linux / macOS / WSL:

```bash
cd integrations/burp
./build.sh
# -> dist/insomnia-burp.jar
```

Both scripts download `montoya-api-<ver>.jar` into `lib/`, compile with `javac`,
copy the `META-INF/services` descriptor, and package `dist/insomnia-burp.jar`.
Pass a different API version as the first argument (e.g. `./build.sh 2026.7`).

### Option B — Gradle

```bash
cd integrations/burp
gradle jar            # or: ./gradlew jar  if you add a wrapper
# -> build/libs/insomnia-burp-1.0.0.jar
```

---

## Load into Burp

1. **Burp → Extensions → Installed → Add**
2. **Extension type: Java**
3. Select the built `insomnia-burp.jar`.
4. A new **Insomnia** tab appears. Open it, paste your `insom_…` API key, set the
   endpoint if self‑hosting, and click **Connect / Refresh tools**.

Works in Burp **Community and Professional**.

---

## API key

The hosted server authenticates every `/mcp` request with
`Authorization: Bearer insom_…`. Get a key from your Insomnia account /
`mcp.insom.ai` dashboard and paste it into the **API key** field. The key is
stored in Burp's per‑extension persistence (not in plaintext project files).

For a **self‑hosted** server started without auth, leave the key blank and point
the endpoint at e.g. `http://127.0.0.1:8765/mcp`.

> Tool availability depends on your tier — the cloud server strips a set of
> dangerous/local‑only tools, so the live `tools/list` is the source of truth for
> what you can run. Some long tools (full scan, 1‑day sweep, SAST) run as
> background jobs; use `insomnia_job_result` with the returned `job_id` to poll.

---

## Design notes

- **Zero runtime dependencies** beyond the Montoya API that Burp already
  provides. JSON parsing/writing and the MCP client are hand‑rolled
  (`Json.java`, `McpClient.java`) so the jar is ~40 KB and self‑contained.
- The MCP client handles responses framed as **either** `application/json`
  **or** `text/event-stream` (SSE), negotiates the protocol version the server
  reports, and replays the `Mcp-Session-Id`.
- `HTTP/1.1` is forced to avoid HTTP/2 keep‑alive stalls behind Cloudflare.

### Source layout

```
integrations/burp/
├── build.gradle / settings.gradle   # Gradle build
├── build.ps1 / build.sh             # no-build-tool builds (JDK only)
├── README.md
└── src/main/
    ├── java/ai/insomnia/burp/
    │   ├── InsomniaBurpExtension.java  # entry point + context menu
    │   ├── InsomniaPanel.java          # the Insomnia suite tab (Swing UI)
    │   ├── McpClient.java              # MCP Streamable-HTTP JSON-RPC client
    │   ├── Json.java                   # tiny JSON parser/writer (no deps)
    │   ├── ToolDef.java                # tool + input-schema model
    │   ├── ToolCallResult.java         # tools/call result flattener
    │   └── RequestAdapter.java         # Burp request -> tool-args mapping
    └── resources/META-INF/services/
        └── burp.api.montoya.BurpExtension
```

### Self-test

`test/McpClientSelfTest.java` stands up a local mock MCP server (no auth) and
exercises the full handshake, SSE parsing, schema unwrapping and `tools/call`
flattening without touching the real server or spending an API key:

```bash
# after building build/classes
javac --release 17 -cp "lib/montoya-api-2025.5.jar;build/classes" -d build/test test/McpClientSelfTest.java
java -cp "build/classes;build/test;lib/montoya-api-2025.5.jar" ai.insomnia.burp.McpClientSelfTest
```
