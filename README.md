# Insomnia MCP — Proxy Plugins (Burp Suite + Caido)

Bridge your intercepting proxy to the **Insomnia / Dominator MCP** offensive
toolkit. Right‑click any captured request and send it straight to the Insomnia
scanner — port scan, alive check, subdomain & DNS enumeration, service
enumeration, quick/full scan, 1‑day/N‑day sweep, SQLi, `webexploit`
(XSS/RCE/SSRF/LFI/SSTI/XXE), GraphQL/API audit, JWT, CSRF, request replay — and
run any live MCP tool from a dedicated panel.

This repo ships **two sibling plugins** that speak the same standard
[MCP](https://modelcontextprotocol.io) Streamable‑HTTP transport (JSON‑RPC 2.0
over `POST /mcp`):

| Plugin | Stack | Package | Folder |
|---|---|---|---|
| **Burp Suite** extension | Java / PortSwigger **Montoya** API | `burp/dist/insomnia-burp.jar` | [`burp/`](burp/) |
| **Caido** plugin | TypeScript (frontend + backend) | `caido/dist/plugin_package.zip` | [`caido/`](caido/) |

They work against the hosted **`https://mcp.insom.ai/mcp`** (with an `insom_…`
API key) **or** a self‑hosted / local Insomnia MCP server (key optional).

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
