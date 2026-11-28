<p align="center">
  <img src="../assets/zap-logo.png" alt="OWASP ZAP" height="80">
</p>

<h1 align="center">Insomnia (MCP) — OWASP ZAP add-on</h1>

<p align="center">
  Right-click any HTTP message in ZAP and send it to the Insomnia / Dominator
  MCP offensive toolkit — findings land in ZAP's native <b>Alerts</b> tab.
</p>

---

## What it does

A ZAP add-on (`org.parosproxy.paros.extension.ExtensionAdaptor`) that bridges ZAP
to the Insomnia MCP server (`mcp.insom.ai` or a local/self-hosted server) over the
standard [MCP](https://modelcontextprotocol.io) Streamable-HTTP transport
(JSON-RPC 2.0 over `POST /mcp`). It mirrors the Burp and Caido plugins:

- A **"Send to Insomnia"** right-click menu on any HTTP message, grouped into
  categories (Recon/Network, Scan, Web attacks, Replay). Each category sends the
  **right shape of target** automatically — a bare host/IP for network tools, a
  full URL for web tools, a site origin for scan/CVE tools. The menu only lists
  tools the connected server actually exposes.
- A dedicated **Insomnia** results tab (bottom panel) with a searchable live tool
  list, a simplified parameter form (Essential vs. a collapsible Advanced group,
  enum dropdowns, humanized labels), a cleaned output console, and a live
  **progress bar** for long/backgrounded jobs (determinate when the server
  reports a percentage).
- **Findings → ZAP Alerts.** Any vulnerabilities a scan returns are raised as
  native ZAP `Alert`s (`ExtensionAlert.alertFound`) with full
  risk / confidence / description / solution / evidence / CWE / CVE, deduplicated
  so re-running a scan doesn't stack duplicates.
- **Clean, parsed output.** Each result is stripped of transport noise (the
  `$ cmd` echo, `[exit=N]`, scan-id markers, the two container boot warnings, and
  the big ASCII-art banner) while preserving the readable scanner tables.
- **MCP credit balance** in the connection bar; settings persist in ZAP's config.

All MCP HTTP runs on a background thread; every Swing update is marshalled back to
the EDT via `ThreadUtils.invokeLater` (ZAP's threading rule). Outbound calls use a
plain JDK `HttpClient` and go **straight to your MCP endpoint — not through ZAP's
proxy**.

## Where to call it from

Right-click an HTTP message in any of these and pick **Send to Insomnia**:

- **History** tab (bottom)
- **Sites** tree
- **Search** results
- a **Request**/**Response** view
- any other panel that shows an HTTP message

Then either run a tool directly (`▸ run <tool> now`) or **Open in Insomnia tab** to
pick any live tool and edit parameters first. The **Insomnia** tab (bottom work
area) is always available for ad-hoc runs and shows results + the balance.

## Install

### Pre-built add-on

Download **[`dist/insomnia-alpha-1.zap`](dist/insomnia-alpha-1.zap)** →
ZAP → **File → Load Add-on File…** → select the `.zap`. A new **Insomnia** tab
appears in the bottom panel; set your endpoint + `insom_…` key and click
**Connect**.

### Build from source

**Canonical (Gradle, for publishing to the ZAP Marketplace):**

```bash
./gradlew buildZapAddOn     # -> build/zapAddOn/bin/insomnia-*.zap
./gradlew copyZapAddOn      # also copies it into your ZAP home dir
```

**JDK-only (no Gradle):**

```bash
./build.sh                  # downloads the ZAP core jar + deps, compiles,
                            # -> dist/insomnia-alpha-1.zap
```

Requires **ZAP 2.16+** and **Java 17**.

## Configuration

| Setting | Default | Notes |
|---|---|---|
| MCP endpoint | `https://mcp.insom.ai/mcp` | or your local server, e.g. `http://127.0.0.1:8765/mcp` |
| API key (Bearer) | — | your `insom_…` key for the cloud; optional for a local server |

Settings persist in ZAP's configuration across restarts.

## Data handling

The add-on sends the captured request data (URL, headers, body) and tool
parameters **only** to the MCP endpoint you configure, with your API key as the
`Authorization: Bearer` header. No telemetry; scans only start when you explicitly
send a request or run a tool. Outbound HTTP is a direct JDK `HttpClient` call and
is **not** routed through the ZAP proxy.

---

Maintained by **CQR Cybersecurity LLC** · `red@cqr.company` · [insom.ai](https://insom.ai)
