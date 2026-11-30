<h1 align="center">Insomnia MCP — Proxy Plugins</h1>

<p align="center">
  <img src="assets/burp-logo.png" alt="Burp Suite" height="88">
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="assets/caido-logo.png" alt="Caido" height="88">
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="assets/zap-logo.png" alt="OWASP ZAP" height="88">
</p>

<p align="center">
  <b>Burp Suite</b> extension &nbsp;·&nbsp; <b>Caido</b> plugin &nbsp;·&nbsp;
  <b>OWASP ZAP</b> add-on &nbsp;·&nbsp;
  one‑click bridge from your intercepting proxy to the Insomnia / Dominator MCP toolkit
</p>

<p align="center">
  <a href="https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/latest"><img alt="Release" src="https://img.shields.io/github/v/release/CQR-Cybersecurity-LLC/insomnia-proxy-plugins?sort=semver"></a>
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/License-MIT-blue.svg"></a>
</p>

---

Bridge your intercepting proxy to the **Insomnia / Dominator MCP** offensive
toolkit. Right‑click any captured request and send it straight to the Insomnia
scanner — port scan, alive check, subdomain & DNS enumeration, service
enumeration, quick/full scan, 1‑day/N‑day sweep, SQLi, `webexploit`
(XSS/RCE/SSRF/LFI/SSTI/XXE), GraphQL/API audit, JWT, CSRF, request replay — and
run any live MCP tool from a dedicated panel.

This repo ships **three sibling plugins** that speak the same standard
[MCP](https://modelcontextprotocol.io) Streamable‑HTTP transport (JSON‑RPC 2.0
over `POST /mcp`):

| | Plugin | Stack | Package | Folder |
|---|---|---|---|---|
| <img src="assets/burp-logo.png" height="22"> | **Burp Suite** extension | Java / PortSwigger **Montoya** API | `burp/dist/insomnia-burp.jar` | [`burp/`](burp/) |
| <img src="assets/caido-logo.png" height="22"> | **Caido** plugin | TypeScript (frontend + backend) | `caido/dist/plugin_package.zip` | [`caido/`](caido/) |
| <img src="assets/zap-logo.png" height="22"> | **OWASP ZAP** add-on | Java / ZAP add-on API | `zap/dist/insomnia-alpha-1.zap` | [`zap/`](zap/) |

They work against the hosted **`https://mcp.insom.ai/mcp`** (with an `insom_…`
API key) **or** a self‑hosted / local Insomnia MCP server (key optional).

> **Logos** © PortSwigger (Burp Suite), Caido, and OWASP ZAP respectively, used
> here only to identify the host application each plugin targets. This project is
> an independent integration and is not affiliated with or endorsed by any of
> them.

---

## ⬇️ Download

**[Latest release → download page](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/latest)**

| <img src="assets/burp-logo.png" height="20"> Burp Suite | <img src="assets/caido-logo.png" height="20"> Caido | <img src="assets/zap-logo.png" height="20"> OWASP ZAP |
|---|---|---|
| **[insomnia-burp.jar](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/insomnia-burp.jar)** | **[plugin_package.zip](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/plugin_package.zip)** + [`.sig`](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/plugin_package.zip.sig) | **[insomnia-alpha-1.zap](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/insomnia-alpha-1.zap)** |
| Load in Burp → Extensions → Add → Java | Install in Caido → Plugins → Install Package | Load in ZAP → File → Load Add-on File |

Or clone the repo and use the pre‑built artifact in each plugin's `dist/` folder.

---

## What each plugin does

### <img src="assets/burp-logo.png" height="20" valign="middle"> Burp Suite extension
A native Montoya‑API extension. It adds a **"Send to Insomnia"** context menu on
any request (Proxy history, Repeater, target tree, anywhere Burp shows a request)
and a dedicated **Insomnia** tab. From the menu you pick an MCP tool; the captured
request is mapped to that tool's target shape and dispatched. Results come back
into the Insomnia tab, and any vulnerabilities the scan returns are written into
Burp's **native Issues / Vulnerability tab** as `AuditIssue`s (full
severity / confidence / detail / evidence / remediation), so they live alongside
Burp's own findings. Long‑running tools are auto‑polled with a progress bar. Your
endpoint + API key persist in Burp's per‑extension storage.

### <img src="assets/caido-logo.png" height="20" valign="middle"> Caido plugin
A frontend + backend Caido plugin (Caido SDK). It adds the same categorized
**"Send to Insomnia"** menu on request rows and a sidebar **Insomnia** page (moon
icon). The backend speaks MCP over `caido:http` (so outbound calls do **not** loop
back through the Caido proxy), runs the chosen tool, and streams parsed output +
a colour‑coded **Findings** table into the page. Findings also land in Caido's
**native Findings view** (with a dedupe key), and the menu offers **Send to
Replay** (Caido's hand-off) alongside the scanner actions. Status is shown with
toasts. Settings live in Caido's plugin KV store.

### <img src="assets/zap-logo.png" height="20" valign="middle"> OWASP ZAP add-on
A ZAP add-on (`ExtensionAdaptor`). It adds a **"Send to Insomnia"** right-click
menu on any HTTP message (History, Sites, Search, request/response views) and a
dedicated **Insomnia** tab in the bottom panel. The chosen tool is dispatched over
a plain JDK `HttpClient` (straight to your MCP endpoint, **not** through ZAP's
proxy), and any vulnerabilities the scan returns are raised as native ZAP
**Alerts** (`ExtensionAlert.alertFound`) with full
risk / confidence / description / solution / evidence / CWE, deduplicated. All MCP
I/O runs off the EDT; settings persist in ZAP's config.

All three share the exact same tool catalog, target‑aware mapping, job‑polling
(with live structured progress), and output cleaning — they only differ where the
host proxy's API differs (findings → Burp Issues / Caido Findings / ZAP Alerts).

---

## How it looks

Right‑click any captured request → **Send to Insomnia** → pick a categorized tool
(or "run now"). The menu only lists tools your connected server actually exposes.

<table>
<tr>
<td align="center" width="33%"><img src="assets/burp-logo.png" height="20"><br><b>Burp Suite</b></td>
<td align="center" width="33%"><img src="assets/caido-logo.png" height="20"><br><b>Caido</b></td>
<td align="center" width="33%"><img src="assets/zap-logo.png" height="20"><br><b>OWASP ZAP</b></td>
</tr>
<tr>
<td><img src="assets/menu-burp.png" alt="Send to Insomnia menu in Burp Suite"></td>
<td><img src="assets/menu-caido.png" alt="Send to Insomnia menu in Caido"></td>
<td><img src="assets/menu-zap.png" alt="Send to Insomnia menu in OWASP ZAP"></td>
</tr>
</table>

Results come back as a **rich visualization** — a severity breakdown, expandable
finding cards (with a confidence meter, CVE/CWE/module tags and evidence), a
live scan panel while a job runs, and an open‑ports table — not a raw text dump:

<p align="center">
  <img src="assets/viz-findings.png" alt="Insomnia plugin result visualization: severity breakdown bar and finding cards with confidence meters" width="760">
</p>

---

## Features (all three plugins)

- **Categorized, target‑aware "Send to Insomnia" menu.** Each tool receives the
  right shape of target automatically:
  - **Recon / Network** (alive, portscan, network, **subdomain**, **dns**, enum,
    surface, osint, hosting) → bare **host / IP / domain**
  - **Scan** (scan quick·full, oneday/1day, cve, passive) → site **origin**
  - **Web attacks** (sqli, nosqli, webexploit, graphql, api, csrf, jwt, apikey,
    cms) → full **URL**
  - **Replay / Request** (request, http) → full **URL**
  - Network tools never get a full URL; `portscan` pre‑fills the captured port.
  - The menu only lists tools the **connected server actually exposes** (the cloud
    build gates some local‑only tools), so you never get "tool not found".
- **Active scan with Insomnia** — a one‑click prompt to run the Insomnia
  vulnerability scan (`insomnia_scan`) on the selected request.
- **Simplified input.** The parameter form splits into **Essential** vs a
  collapsible **Advanced** group, turns schema enums into **dropdowns**, and
  humanizes labels (`user_agent` → "User agent") — the common case is just the
  target field + Run.
- **Live, structured progress.** Long/backgrounded tools return a `job_id` and are
  **auto‑polled to completion**; the progress strip shows the current **phase,
  percentage, findings‑so‑far and open‑ports** (a **determinate** bar when the
  server reports a percent) — not an opaque spinner.
- **Findings, in each host's native store:**
  - **Burp** → native **Issues (Vulnerability) tab** as `AuditIssue`s with full
    detail / severity / confidence / evidence / remediation (deduplicated).
  - **Caido** → native **Findings view** (with a dedupe key) **and** an in‑page
    colour‑coded table.
  - **ZAP** → native **Alerts tab** as `Alert`s with risk / confidence /
    description / solution / evidence / CWE (deduplicated).
- **Host‑native hand‑off.** **Burp** adds **Send to Repeater**; **Caido** adds
  **Send to Replay** — alongside (not replacing) the scanner actions.
- **Rich result visualizations — not a raw dump.** Each result is parsed into a
  readable view:
  - a **live scan panel** while a background job runs — current **phase**, a
    determinate/indeterminate bar, findings & open‑port counters, **per‑severity
    chips that fill as the scan runs**, and an **error banner** if the scanner
    trips (all from the server's structured `progress` object);
  - a **severity breakdown bar** + **expandable finding cards** on completion
    (severity‑coloured, with a **confidence meter**, CVE/CWE/module tags, and
    evidence);
  - an **open‑ports table** for port‑scan / network results;
  - a tool/target/duration **metadata strip**, with the cleaned raw log one click
    away. (Caido can also pull the full JSON report via `insomnia_report`.)
- **Clean, parsed output.** Transport noise is stripped (the `$ cmd` echo,
  `[exit=N]`, scan‑id markers, the container boot warnings, and the big ASCII‑art
  banner) while the readable scanner tables are preserved.
- **MCP credit balance.** The settings bar shows your tier + remaining credits.
- **Settings** persist across restarts; supports both **cloud** and **local**
  servers.

---

## Install

### Burp Suite

Pre‑built jar: **`burp/dist/insomnia-burp.jar`** →
Burp → **Extensions → Add → Java** → select the jar. A new **Insomnia** tab
appears; set your endpoint + `insom_…` key and click **Connect**.

Build from source (JDK 17+, no Burp needed — the Montoya API is fetched from
Maven Central as a compile‑only dep):

```bash
cd burp && ./build.sh        # or: powershell -File build.ps1   →  dist/insomnia-burp.jar
```

### Caido

Pre‑built package: **`caido/dist/plugin_package.zip`** →
Caido → **Plugins → Install Package** → select the zip. A new **Insomnia**
item (moon icon) appears in the sidebar.

Build from source (Node 18+):

```bash
cd caido && npm install && npm run build   #  →  dist/plugin_package.zip
```

### OWASP ZAP

Pre‑built add-on: **`zap/dist/insomnia-alpha-1.zap`** →
ZAP → **File → Load Add-on File…** → select the `.zap`. A new **Insomnia** tab
appears in the bottom panel; set your endpoint + `insom_…` key and click
**Connect**. Requires **ZAP 2.16+** / **Java 17**.

Build from source — canonical (Gradle, for the ZAP Marketplace) or JDK‑only:

```bash
cd zap && ./gradlew buildZapAddOn     #  →  build/zapAddOn/bin/insomnia-*.zap
# or, with only a JDK (downloads the ZAP core jar from Maven Central):
cd zap && ./build.sh                  #  →  dist/insomnia-alpha-1.zap
```

---

## How it works

All three plugins are thin MCP clients. The captured request is mapped onto the chosen
tool's parameters (target‑aware), sent as a `tools/call`, and the result is
parsed and displayed. Backgrounded tools are polled via `insomnia_job_result`.
The three client implementations
([`burp/.../McpClient.java`](burp/src/main/java/ai/insomnia/burp/McpClient.java),
[`caido/.../mcpClient.ts`](caido/src/backend/src/mcpClient.ts), and
[`zap/.../McpClient.java`](zap/src/main/java/ai/insomnia/zap/McpClient.java))
behave identically: they handle `application/json` **and** `text/event-stream`
(SSE) framing, negotiate the protocol version, and replay the `Mcp-Session-Id`.

For the full server protocol — transports, the job system, the structured
`progress` schema these plugins visualize, the findings schema, and cloud‑vs‑local
behaviour — see the **[Insomnia MCP Protocol Reference](https://github.com/CQR-Cybersecurity-LLC/insomnia-mcp/blob/main/PROTOCOL.md)**.

See each folder's README for details.

---

## Data handling & network behavior

- The plugins send captured request data (URL, headers, body) and the tool
  parameters **only** to the MCP endpoint you configure (default
  `https://mcp.insom.ai/mcp`, or your own local/self‑hosted server). Nothing is
  sent anywhere else.
- Your **API key** is stored locally — in Burp's per‑extension persistence, in
  Caido's plugin KV store, or in ZAP's config — and sent only as the
  `Authorization: Bearer` header
  to that endpoint.
- In **Caido**, outbound HTTP uses the backend `caido:http` fetch, and in **ZAP**
  a plain JDK `HttpClient` — in both cases the call goes straight to your MCP
  endpoint and is **not** routed through the host proxy.
- No telemetry, analytics, or third‑party calls. Only you choose what gets
  scanned, and scans only start when you explicitly send a request or run a tool.

---

## License

MIT — see [LICENSE](LICENSE).

Maintained by **CQR Cybersecurity LLC** · `red@cqr.company` ·
[insom.ai](https://insom.ai)
