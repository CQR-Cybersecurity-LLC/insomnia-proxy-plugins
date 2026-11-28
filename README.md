<h1 align="center">Insomnia MCP — Proxy Plugins</h1>

<p align="center">
  <img src="assets/burp-logo.png" alt="Burp Suite" height="90">
  &nbsp;&nbsp;&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="assets/caido-logo.png" alt="Caido" height="90">
</p>

<p align="center">
  <b>Burp Suite</b> extension &nbsp;·&nbsp; <b>Caido</b> plugin &nbsp;·&nbsp;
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

This repo ships **two sibling plugins** that speak the same standard
[MCP](https://modelcontextprotocol.io) Streamable‑HTTP transport (JSON‑RPC 2.0
over `POST /mcp`):

| | Plugin | Stack | Package | Folder |
|---|---|---|---|---|
| <img src="assets/burp-logo.png" height="22"> | **Burp Suite** extension | Java / PortSwigger **Montoya** API | `burp/dist/insomnia-burp.jar` | [`burp/`](burp/) |
| <img src="assets/caido-logo.png" height="22"> | **Caido** plugin | TypeScript (frontend + backend) | `caido/dist/plugin_package.zip` | [`caido/`](caido/) |

They work against the hosted **`https://mcp.insom.ai/mcp`** (with an `insom_…`
API key) **or** a self‑hosted / local Insomnia MCP server (key optional).

> **Logos** © PortSwigger (Burp Suite) and Caido respectively, used here only to
> identify the host application each plugin targets. This project is an
> independent integration and is not affiliated with or endorsed by either.

---

## ⬇️ Download

**[Latest release → download page](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/latest)**

| <img src="assets/burp-logo.png" height="20"> Burp Suite | <img src="assets/caido-logo.png" height="20"> Caido |
|---|---|
| **[insomnia-burp.jar](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/insomnia-burp.jar)** | **[plugin_package.zip](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/plugin_package.zip)** + [`.sig`](https://github.com/CQR-Cybersecurity-LLC/insomnia-proxy-plugins/releases/download/1.0.0/plugin_package.zip.sig) |
| Load in Burp → Extensions → Add → Java | Install in Caido → Plugins → Install Package |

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
a colour‑coded **Findings** table into the page. Settings live in Caido's plugin
KV store.

Both share the exact same tool catalog, target‑aware mapping, job‑polling, and
output cleaning — they only differ where the host proxy's API differs.

---

## How it looks

Right‑click any captured request → **Send to Insomnia** → pick a categorized tool
(or "run now"). The menu only lists tools your connected server actually exposes.

<table>
<tr>
<td align="center" width="50%"><img src="assets/burp-logo.png" height="20"><br><b>Burp Suite</b></td>
<td align="center" width="50%"><img src="assets/caido-logo.png" height="20"><br><b>Caido</b></td>
</tr>
<tr>
<td><img src="assets/menu-burp.png" alt="Send to Insomnia menu in Burp Suite"></td>
<td><img src="assets/menu-caido.png" alt="Send to Insomnia menu in Caido"></td>
</tr>
</table>

---

## Features (both plugins)

- **Categorized, target‑aware "Send to Insomnia" menu.** Each tool receives the
  right shape of target automatically:
  - **Recon / Network** (alive, portscan, network, **subdomain**, **dns**, enum,
    surface, osint, hosting) → bare **host / IP / domain**
  - **Scan** (scan quick·full, oneday/1day, cve, passive) → site **origin**
  - **Web attacks** (sqli, nosqli, webexploit, graphql, api, csrf, jwt, apikey,
    cms) → full **URL**
  - **Replay / Request** (request, http) → full **URL**
  - Network tools never get a full URL; `portscan` pre‑fills the captured port.
- **⚡ Active scan with Insomnia** — a one‑click prompt to run the Insomnia
  vulnerability scan (`insomnia_scan`) on the selected request.
- **Live progress.** Long/backgrounded tools (full scan, 1‑day, SAST) return a
  `job_id` and are **auto‑polled to completion** with a live progress indicator.
- **Findings.** In **Burp**, findings are added to the native **Issues
  (Vulnerability) tab** as `AuditIssue`s with full detail/severity/confidence/
  evidence/remediation. In **Caido**, a dedicated **Findings panel** shows a
  colour‑coded severity table.
- **Clean, parsed output.** Each command's result is cleaned of transport noise
  and rendered in a tidy per‑command block (ASCII tables/banners preserved).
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

---

## How it works

Both plugins are thin MCP clients. The captured request is mapped onto the chosen
tool's parameters (target‑aware), sent as a `tools/call`, and the result is
parsed and displayed. Backgrounded tools are polled via `insomnia_job_result`.
The two client implementations
([`burp/.../McpClient.java`](burp/src/main/java/ai/insomnia/burp/McpClient.java)
and [`caido/.../mcpClient.ts`](caido/src/backend/src/mcpClient.ts)) behave
identically: they handle `application/json` **and** `text/event-stream` (SSE)
framing, negotiate the protocol version, and replay the `Mcp-Session-Id`.

See each folder's README for details.

---

## Data handling & network behavior

- The plugins send captured request data (URL, headers, body) and the tool
  parameters **only** to the MCP endpoint you configure (default
  `https://mcp.insom.ai/mcp`, or your own local/self‑hosted server). Nothing is
  sent anywhere else.
- Your **API key** is stored locally — in Burp's per‑extension persistence, or in
  Caido's plugin KV store — and sent only as the `Authorization: Bearer` header
  to that endpoint.
- In **Caido**, outbound HTTP uses the backend `caido:http` fetch and is **not**
  routed through the Caido proxy.
- No telemetry, analytics, or third‑party calls. Only you choose what gets
  scanned, and scans only start when you explicitly send a request or run a tool.

---

## License

MIT — see [LICENSE](LICENSE).

Maintained by **CQR Cybersecurity LLC** · `red@cqr.company` ·
[insom.ai](https://insom.ai)
