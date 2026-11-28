# Insomnia MCP — Caido Plugin

A [Caido](https://caido.io) plugin (frontend + backend TypeScript) that bridges
Caido to the **Insomnia / Dominator MCP server** (`mcp.insom.ai`). Any request you
capture in Caido can be sent straight to the Insomnia offensive toolkit — port
scan, alive check, service enumeration, quick/full scan, 1‑day/N‑day sweep, SQLi,
`webexploit` (XSS/RCE/SSRF/LFI/SSTI/XXE), GraphQL/API audit, JWT, CSRF, request
replay, and every other **live** MCP tool — and each tool is also runnable ad‑hoc
from a dedicated **Insomnia** page.

It is the Caido sibling of the Burp extension in `../burp/` and speaks the same
standard **MCP Streamable‑HTTP** transport (JSON‑RPC 2.0 over `POST /mcp`), so it
works against the hosted `mcp.insom.ai` **or** a self‑hosted / local Insomnia MCP
server.

> The number of tools depends on your server/tier — the hosted cloud exposes a
> curated subset, a local server exposes the full set. The live `tools/list` is
> always the source of truth; this plugin lists exactly what your account exposes.

---

## What you can do

**From the context menu** (right‑click a request in the request pane or a row in
the HTTP history table) → **Insomnia ▸ `<category>` ▸ `<tool>`**. The menu is
categorized and **target‑aware**:

| Category | Tools | Target sent |
|---|---|---|
| Recon / Network | alive, portscan, network, enum, surface, osint, hosting | bare **host / IP** |
| Scan | scan (quick·full), oneday (1day), cve, passive | site **origin** |
| Web attacks | sqli, nosqli, webexploit, graphql, api, csrf, jwt, apikey, cms | full **URL** |
| Replay / Request | request, http | full **URL** |

Network tools correctly receive the **host/IP** (not a full URL), and `portscan`
pre‑fills the captured port. The request loads into the Insomnia page with the
tool selected and parameters pre‑filled, so you can review/edit before running.

**From the Insomnia page (sidebar → the moon icon):**

- Configure the **MCP endpoint** (default `https://mcp.insom.ai/mcp`) and your
  **API key** (Bearer `insom_…`). **Save settings** persists them (KV store).
- **Connect / Refresh tools** handshakes and lists every live tool.
- Searchable tool list + a **dynamic parameter form** built from each tool's input
  schema (required flagged, booleans as checkboxes, headers/body as text areas,
  defaults and the captured request pre‑filled).
- **Run tool** and read the result; long/backgrounded tools (full scan, 1‑day,
  SAST) return a `job_id` and are **auto‑polled to completion with live progress**.

### Local vs cloud

- **Cloud:** `https://mcp.insom.ai/mcp` + your `insom_…` key.
- **Local Insomnia:** point the endpoint at e.g. `http://127.0.0.1:8765/mcp`; the
  API key is optional for a self‑hosted server started without auth.

---

## Build

Requires **Node 18+** and **pnpm** (or npm).

```bash
cd integrations/caido
pnpm install          # or: npm install
pnpm build            # or: npm run build
# -> dist/plugin_package.zip
```

Install in Caido: **Plugins → Install Package → select `dist/plugin_package.zip`**.
A new **Insomnia** item appears in the sidebar.

Dev loop: install the **Devtools** plugin in Caido, run `pnpm watch`, and point
Devtools at the dev server URL.

---

## Architecture

```
integrations/caido/
├── caido.config.ts          # build config (declares the frontend + backend plugins)
├── package.json
├── tsconfig.json
├── src/
│   ├── backend/src/
│   │   ├── index.ts         # registers sdk.backend.* API (connect/runTool/pollJob/settings)
│   │   └── mcpClient.ts     # MCP Streamable-HTTP JSON-RPC client (uses caido:http)
│   ├── frontend/src/
│   │   └── index.ts         # the Insomnia page, categorized commands + context menu
│   └── shared/
│       ├── catalog.ts       # tool categories + target shapes (mirror of Burp ToolCatalog)
│       └── requestAdapter.ts# captured request -> target-aware tool args
```

- **All MCP HTTP happens in the backend** (`caido:http` fetch, not routed through
  the Caido proxy), with the `Authorization: Bearer insom_…` header. The frontend
  calls the backend via `sdk.backend.*` and never talks to the MCP directly.
- The MCP client handles responses framed as **either** `application/json` **or**
  `text/event-stream` (SSE), negotiates the protocol version, and replays the
  `Mcp-Session-Id` — identical behaviour to the Burp extension's `McpClient`.

### Findings

Caido has no native "issues/vulnerability" store an extension can write to (unlike
Burp's site‑map `AuditIssue`), so after a scan the plugin parses the findings out
of the tool's JSON output and shows them in a dedicated **Findings panel** on the
Insomnia page — a colour‑coded severity table (severity · finding · location ·
CVE) that fills in as scans complete. (The Burp sibling additionally drops each
finding into Burp's native **Vulnerability** tab.)
