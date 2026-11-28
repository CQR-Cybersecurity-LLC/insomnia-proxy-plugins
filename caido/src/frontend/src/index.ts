/**
 * Insomnia (MCP) — Caido frontend plugin.
 *
 * Adds:
 *   - an "Insomnia" sidebar page (moon icon) with settings (endpoint + API key),
 *     a searchable live tool list, a dynamic parameter form, a results console,
 *     and a live progress strip for backgrounded jobs;
 *   - categorized "Send to Insomnia" context-menu commands on a request pane and
 *     on request-table rows (Recon/Network send host·IP, Web send the full URL);
 *   - auto-poll of long/backgrounded tools (job_id) to completion.
 *
 * All MCP HTTP is done in the backend (sdk.backend.*); this file is pure UI.
 */
import type { Caido } from "@caido/sdk-frontend";
import type { API } from "../../backend/src";
import type { ToolDef } from "../../backend/src/mcpClient";
import { CATEGORIES, friendlyShort } from "../../shared/catalog";
import { extractFromRaw, buildArgs, type ExtractedRequest } from "../../shared/requestAdapter";
import { formatToolOutput } from "../../shared/output";

type SDK = Caido<API>;

const PAGE_PATH = "/insomnia-mcp";
const ACCENT = "#7c3aed";

let state: {
  tools: ToolDef[];
  current: ToolDef | null;
  loaded: ExtractedRequest | null;
  activePoll: ReturnType<typeof setTimeout> | null;
} = { tools: [], current: null, loaded: null, activePoll: null };

// UI element handles (populated in buildPage)
let ui: {
  endpoint: HTMLInputElement;
  apiKey: HTMLInputElement;
  status: HTMLElement;
  balance: HTMLElement;
  search: HTMLInputElement;
  toolList: HTMLElement;
  toolHeading: HTMLElement;
  toolDesc: HTMLElement;
  form: HTMLElement;
  loadedLabel: HTMLElement;
  importCheck: HTMLInputElement;
  results: HTMLElement;
  progress: HTMLElement;
  runBtn: HTMLButtonElement;
  findingsBox: HTMLElement;
  findingsBody: HTMLElement;
  findingsCount: HTMLElement;
};

export function init(sdk: SDK): void {
  buildPage(sdk);
  registerCommands(sdk);
  void refreshSettings(sdk);
}

// ------------------------------------------------------------------ page

function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Partial<HTMLElementTagNameMap[K]> = {},
  style = "",
): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  Object.assign(e, props);
  if (style) e.setAttribute("style", style);
  return e;
}

function buildPage(sdk: SDK): void {
  const root = el("div", {}, "display:flex;flex-direction:column;height:100%;gap:8px;padding:10px;box-sizing:border-box;");

  // Header
  const header = el("div", {}, "display:flex;align-items:center;gap:8px;");
  header.appendChild(moonIcon(22));
  header.appendChild(el("span", { textContent: "Insomnia (MCP)" }, `font-size:15px;font-weight:700;color:${ACCENT};`));
  header.appendChild(el("span", { textContent: "— send captured requests to the Insomnia offensive toolkit" }, "color:#64748b;"));
  root.appendChild(header);

  // Connection / settings bar
  const bar = el("div", {}, "display:flex;flex-wrap:wrap;align-items:center;gap:8px;");
  bar.appendChild(el("label", { textContent: "MCP endpoint:" }));
  const endpoint = el("input", { type: "text", value: "https://mcp.insom.ai/mcp" }, "min-width:260px;padding:4px 6px;");
  bar.appendChild(endpoint);
  bar.appendChild(el("label", { textContent: "API key (Bearer):" }));
  const apiKey = el("input", { type: "password", placeholder: "insom_…" }, "min-width:200px;padding:4px 6px;");
  bar.appendChild(apiKey);
  const saveBtn = el("button", { textContent: "Save settings" }, btnStyle(false));
  const connectBtn = el("button", { textContent: "Connect / Refresh tools" }, btnStyle(true));
  bar.appendChild(saveBtn);
  bar.appendChild(connectBtn);
  root.appendChild(bar);

  const hint = el("div", {
    textContent:
      "Cloud: https://mcp.insom.ai/mcp + your insom_ key   ·   Local Insomnia: http://127.0.0.1:8765/mcp (key optional)",
  }, "color:#94a3b8;font-size:11px;");
  root.appendChild(hint);

  const statusRow = el("div", {}, "display:flex;align-items:center;gap:12px;");
  const status = el("div", { textContent: "Not connected" }, "color:#64748b;");
  const balance = el("div", { textContent: "" }, "font-size:12px;");
  statusRow.appendChild(status);
  statusRow.appendChild(balance);
  root.appendChild(statusRow);

  // Body: left tool list | right form
  const body = el("div", {}, "display:flex;gap:10px;flex:1;min-height:0;");
  const left = el("div", {}, "display:flex;flex-direction:column;width:320px;min-height:0;");
  const search = el("input", { type: "text", placeholder: "Filter tools…" }, "padding:4px 6px;margin-bottom:4px;");
  left.appendChild(search);
  const toolList = el("div", {}, "flex:1;overflow:auto;border:1px solid #e2e8f0;border-radius:6px;");
  left.appendChild(toolList);
  body.appendChild(left);

  const right = el("div", {}, "display:flex;flex-direction:column;flex:1;min-height:0;gap:6px;");
  const toolHeading = el("div", { textContent: "Select a tool" }, "font-weight:700;font-size:14px;");
  const toolDesc = el("div", {}, "color:#475569;font-size:12px;white-space:pre-wrap;");
  const form = el("div", {}, "flex:1;overflow:auto;border:1px solid #e2e8f0;border-radius:6px;padding:8px;");
  const loadedLabel = el("div", { textContent: "No request loaded" }, "color:#2563eb;font-size:12px;");
  const importRow = el("label", {}, "display:flex;align-items:center;gap:6px;font-size:12px;");
  const importCheck = el("input", { type: "checkbox", checked: true }) as HTMLInputElement;
  importRow.appendChild(importCheck);
  importRow.appendChild(el("span", { textContent: "Show findings summary after a scan" }));
  const runBtn = el("button", { textContent: "Run tool", disabled: true }, btnStyle(true)) as HTMLButtonElement;
  right.appendChild(toolHeading);
  right.appendChild(toolDesc);
  right.appendChild(form);
  right.appendChild(loadedLabel);
  right.appendChild(importRow);
  right.appendChild(runBtn);
  body.appendChild(right);
  root.appendChild(body);

  // Results + progress
  const progress = el("div", { textContent: " " }, "color:#64748b;font-size:12px;min-height:16px;");
  root.appendChild(progress);
  const results = el("pre", {}, "height:150px;overflow:auto;background:#f8f9fa;border:1px solid #e2e8f0;border-radius:6px;padding:8px;margin:0;font-family:monospace;font-size:12px;white-space:pre-wrap;");
  root.appendChild(results);

  // Findings panel (Caido has no native vuln store; parsed scan findings land here).
  const findingsBox = el("div", {}, "display:none;flex-direction:column;border:1px solid #e2e8f0;border-radius:6px;margin-top:6px;max-height:220px;");
  const fHead = el("div", {}, "display:flex;align-items:center;gap:8px;padding:6px 8px;border-bottom:1px solid #e2e8f0;background:#faf5ff;");
  fHead.appendChild(moonIcon(16));
  fHead.appendChild(el("span", { textContent: "Findings" }, `font-weight:700;color:${ACCENT};`));
  const findingsCount = el("span", { textContent: "0" }, "color:#64748b;");
  fHead.appendChild(findingsCount);
  const clearF = el("button", { textContent: "Clear" }, btnStyle(false) + "margin-left:auto;");
  clearF.addEventListener("click", () => clearFindings());
  fHead.appendChild(clearF);
  findingsBox.appendChild(fHead);
  const findingsScroll = el("div", {}, "overflow:auto;");
  const findingsTable = el("table", {}, "width:100%;border-collapse:collapse;font-size:12px;");
  findingsTable.innerHTML =
    "<thead><tr>" +
    ["Severity", "Finding", "Location", "CVE"]
      .map((h) => `<th style="text-align:left;padding:4px 8px;border-bottom:1px solid #e2e8f0;color:#64748b;">${h}</th>`)
      .join("") +
    "</tr></thead>";
  const findingsBody = el("tbody", {});
  findingsTable.appendChild(findingsBody);
  findingsScroll.appendChild(findingsTable);
  findingsBox.appendChild(findingsScroll);
  root.appendChild(findingsBox);

  ui = {
    endpoint, apiKey, status, balance, search, toolList, toolHeading, toolDesc, form, loadedLabel,
    importCheck, results, progress, runBtn, findingsBox, findingsBody, findingsCount,
  };

  saveBtn.addEventListener("click", () => void onSave(sdk));
  connectBtn.addEventListener("click", () => void onConnect(sdk));
  search.addEventListener("input", () => renderToolList());
  runBtn.addEventListener("click", () => void onRun(sdk));

  sdk.navigation.addPage(PAGE_PATH, { body: root });
  sdk.sidebar.registerItem("Insomnia", PAGE_PATH, { icon: "fas fa-moon" });
}

function btnStyle(primary: boolean): string {
  return primary
    ? `background:${ACCENT};color:#fff;border:none;border-radius:4px;padding:5px 10px;cursor:pointer;`
    : "background:#f1f5f9;color:#1e293b;border:1px solid #e2e8f0;border-radius:4px;padding:5px 10px;cursor:pointer;";
}

/** Inline SVG Insomnia moon mark (no asset file needed). */
function moonIcon(size: number): HTMLElement {
  const wrap = el("span", {}, `display:inline-flex;width:${size}px;height:${size}px;`);
  wrap.innerHTML =
    `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">` +
    `<path d="M20 14.5A8 8 0 1 1 9.5 4a6.5 6.5 0 0 0 10.5 10.5z" fill="${ACCENT}"/>` +
    `<circle cx="15.5" cy="6" r="1" fill="#a855f7"/><circle cx="18" cy="9.5" r="0.7" fill="#a855f7"/></svg>`;
  return wrap;
}

// ------------------------------------------------------------------ settings

async function refreshSettings(sdk: SDK): Promise<void> {
  try {
    const s = await sdk.backend.getSettings();
    if (s.endpoint) ui.endpoint.value = s.endpoint;
    if (s.apiKey) ui.apiKey.value = s.apiKey;
  } catch {
    /* backend may not be ready yet */
  }
}

async function onSave(sdk: SDK): Promise<void> {
  const r = await sdk.backend.saveSettings(ui.endpoint.value.trim(), ui.apiKey.value.trim());
  if (r.ok) {
    ui.endpoint.value = r.endpoint;
    setStatus(`Settings saved — endpoint ${r.endpoint}` + (ui.apiKey.value ? " (key set)" : " (local/no-auth mode)"), "#2563eb");
  }
}

// ------------------------------------------------------------------ connect

async function onConnect(sdk: SDK): Promise<void> {
  setStatus("Connecting …", "#64748b");
  await sdk.backend.saveSettings(ui.endpoint.value.trim(), ui.apiKey.value.trim());
  const r = await sdk.backend.connect();
  if (r.ok && r.tools) {
    state.tools = r.tools;
    renderToolList();
    setStatus(`Connected — ${r.tools.length} tools (protocol ${r.protocol ?? "?"})`, "#16a34a");
    void refreshBalance(sdk);
  } else {
    setStatus(`Connection failed: ${r.error ?? "unknown error"}`, "#dc2626");
  }
}

/** Fetch + render the MCP credit balance / tier in the settings bar. */
async function refreshBalance(sdk: SDK): Promise<void> {
  try {
    const b = await sdk.backend.getBalance();
    if (!b.ok) {
      ui.balance.textContent = "";
      return;
    }
    if (b.billingEnabled === false) {
      ui.balance.innerHTML = `<span style="color:#16a34a;font-weight:600;">${esc(b.tier ?? "")}</span> · unmetered (local)`;
      return;
    }
    const credits = b.creditsRemaining != null ? b.creditsRemaining.toLocaleString() : "?";
    const low = b.creditsRemaining != null && b.creditsRemaining < 100;
    ui.balance.innerHTML =
      `<span style="color:${ACCENT};font-weight:700;">${esc(b.tier ?? "")}</span> · ` +
      `<span style="color:${low ? "#dc2626" : "#16a34a"};font-weight:700;">${credits} credits</span>` +
      (b.callsToday != null ? ` · ${b.callsToday} calls today` : "");
  } catch {
    ui.balance.textContent = "";
  }
}

function esc(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

// ------------------------------------------------------------------ tool list

function renderToolList(): void {
  const q = ui.search.value.trim().toLowerCase();
  ui.toolList.innerHTML = "";
  for (const t of state.tools) {
    if (q && !t.name.toLowerCase().includes(q) && !t.description.toLowerCase().includes(q)) continue;
    const row = el("div", {}, "padding:6px 8px;border-bottom:1px solid #f1f5f9;cursor:pointer;");
    row.appendChild(el("div", { textContent: t.name }, "font-weight:600;"));
    const d = t.description.split("\n")[0];
    row.appendChild(el("div", { textContent: d.length > 90 ? d.slice(0, 90) + "…" : d }, "color:#64748b;font-size:11px;"));
    row.addEventListener("click", () => selectTool(t));
    ui.toolList.appendChild(row);
  }
}

function selectTool(tool: ToolDef): void {
  state.current = tool;
  ui.toolHeading.textContent = tool.name;
  ui.toolDesc.textContent = (tool.description ?? "").trim();
  buildForm(tool);
  ui.runBtn.disabled = false;
}

function buildForm(tool: ToolDef): void {
  ui.form.innerHTML = "";
  const prefill = state.loaded ? buildArgs(tool, state.loaded) : {};
  if (tool.params.length === 0) {
    ui.form.appendChild(el("div", { textContent: "This tool takes no parameters. Click Run." }));
    return;
  }
  for (const p of tool.params) {
    const rowDiv = el("div", {}, "margin-bottom:6px;display:flex;flex-direction:column;gap:2px;");
    const label = el("label", { textContent: p.name + (p.required ? " *" : "") }, p.required ? "color:#b45309;font-weight:600;" : "");
    if (p.description) label.title = p.description;
    rowDiv.appendChild(label);
    const pre = prefill[p.name];
    const initial = pre != null ? String(pre) : p.default != null ? String(p.default) : "";
    const n = p.name.toLowerCase();
    if (p.type === "boolean") {
      const cb = el("input", { type: "checkbox" }) as HTMLInputElement;
      cb.checked = initial === "true";
      cb.dataset.param = p.name;
      cb.dataset.kind = "bool";
      rowDiv.appendChild(cb);
    } else if (n === "headers" || n === "body" || n === "data") {
      const ta = el("textarea", { value: initial } as Partial<HTMLTextAreaElement>, "width:100%;min-height:48px;") as HTMLTextAreaElement;
      ta.dataset.param = p.name;
      ta.dataset.kind = p.type;
      rowDiv.appendChild(ta);
    } else {
      const inp = el("input", { type: "text", value: initial }, "width:100%;padding:4px 6px;") as HTMLInputElement;
      inp.dataset.param = p.name;
      inp.dataset.kind = p.type;
      rowDiv.appendChild(inp);
    }
    ui.form.appendChild(rowDiv);
  }
}

function collectArgs(): Record<string, unknown> {
  const args: Record<string, unknown> = {};
  const inputs = ui.form.querySelectorAll<HTMLElement>("[data-param]");
  inputs.forEach((node) => {
    const name = node.dataset.param!;
    const kind = node.dataset.kind ?? "string";
    if (kind === "bool") {
      args[name] = (node as HTMLInputElement).checked;
      return;
    }
    const v = (node as HTMLInputElement | HTMLTextAreaElement).value;
    if (v === "" || v == null) return;
    if (kind === "integer") {
      const n = parseInt(v, 10);
      args[name] = isNaN(n) ? v : n;
    } else if (kind === "number") {
      const n = parseFloat(v);
      args[name] = isNaN(n) ? v : n;
    } else {
      args[name] = v;
    }
  });
  return args;
}

// ------------------------------------------------------------------ run + poll

async function onRun(sdk: SDK): Promise<void> {
  if (!state.current) return;
  const tool = state.current;
  const args = collectArgs();
  const missing = tool.params.filter((p) => p.required && (args[p.name] == null || args[p.name] === "")).map((p) => p.name);
  if (missing.length) {
    append(`[!] Fill required parameter(s): ${missing.join(", ")}\n`);
    return;
  }
  append(`\n▶ ${tool.name}  ${JSON.stringify(args)}\n`);
  ui.runBtn.disabled = true;
  setStatus(`Running ${tool.name} …`, "#64748b");

  const r = await sdk.backend.runTool(tool.name, args);
  if (!r.ok) {
    ui.runBtn.disabled = false;
    append(`[error] ${r.error}\n`);
    setStatus(`${tool.name} failed: ${r.error}`, "#dc2626");
    return;
  }
  if (r.jobId) {
    append(`… started background job ${r.jobId} — polling for progress\n`);
    void pollToCompletion(sdk, tool.name, r.jobId);
    return;
  }
  ui.runBtn.disabled = false;
  showResult(tool.name, r.result?.text ?? "", r.result?.isError ?? false);
}

async function pollToCompletion(sdk: SDK, toolName: string, jobId: string): Promise<void> {
  setProgress(`${toolName} running …`);
  let polls = 0;
  const tick = async (): Promise<void> => {
    const r = await sdk.backend.pollJob(jobId);
    if (!r.ok || !r.snapshot) {
      ui.runBtn.disabled = false;
      setProgress(" ");
      append(`[error polling job] ${r.error ?? "unknown"}\n`);
      return;
    }
    const s = r.snapshot;
    let line = `${toolName} — ${s.state}`;
    if (s.elapsedS != null) line += `  (${Math.round(s.elapsedS)}s)`;
    if (s.progress) line += `  ${s.progress}`;
    setProgress(line);
    const terminal = ["completed", "failed", "timed_out", "cancelled"].includes(s.state);
    if (terminal) {
      ui.runBtn.disabled = false;
      setProgress(" ");
      const out = s.result ?? (s.error ? `[job ${s.state}] ${s.error}` : `[job ${s.state}]`);
      showResult(toolName, out, s.state === "failed" || s.state === "timed_out");
      return;
    }
    polls++;
    const wait = Math.min(5000, 1500 + polls * 250);
    state.activePoll = setTimeout(() => void tick(), wait);
  };
  void tick();
}

/**
 * Clean + format a tool result, append it to the console, push findings to the
 * findings table, and set a tidy status summary. This is the single "fancy
 * output place" every command's result flows through.
 */
function showResult(toolName: string, raw: string, isError: boolean): void {
  const fmt = formatToolOutput(raw);
  append(`\n── ${toolName} ──\n${fmt.text}\n`);
  if (isError) {
    setStatus(`${toolName} returned an error result.`, "#b45309");
    return;
  }
  if (ui.importCheck.checked && fmt.findings.length > 0) {
    renderFindings(fmt.findings);
    setStatus(`${toolName} — ${fmt.summary}`, "#16a34a");
    return;
  }
  setStatus(`${toolName} completed — ${fmt.summary}`, "#16a34a");
}

type Finding = { name: string; severity: string; url: string; cve: string };

const SEV_COLOR: Record<string, string> = {
  critical: "#dc2626",
  high: "#dc2626",
  medium: "#b45309",
  moderate: "#b45309",
  low: "#2563eb",
  info: "#64748b",
  informational: "#64748b",
  information: "#64748b",
};

function renderFindings(findings: Finding[]): void {
  for (const f of findings) {
    const tr = el("tr", {}, "border-bottom:1px solid #f1f5f9;");
    const sevColor = SEV_COLOR[f.severity.toLowerCase()] ?? "#64748b";
    const sevCell = el("td", {}, "padding:4px 8px;");
    sevCell.appendChild(
      el("span", { textContent: f.severity.toUpperCase() },
        `color:#fff;background:${sevColor};border-radius:4px;padding:1px 6px;font-size:11px;font-weight:700;`),
    );
    tr.appendChild(sevCell);
    tr.appendChild(el("td", { textContent: f.name }, "padding:4px 8px;"));
    tr.appendChild(el("td", { textContent: truncate(f.url, 48), title: f.url }, "padding:4px 8px;color:#475569;font-family:monospace;"));
    tr.appendChild(el("td", { textContent: f.cve }, "padding:4px 8px;color:#475569;"));
    ui.findingsBody.appendChild(tr);
  }
  const total = ui.findingsBody.querySelectorAll("tr").length;
  ui.findingsCount.textContent = String(total);
  ui.findingsBox.style.display = "flex";
}

function clearFindings(): void {
  ui.findingsBody.innerHTML = "";
  ui.findingsCount.textContent = "0";
  ui.findingsBox.style.display = "none";
}

// ------------------------------------------------------------------ commands

function registerCommands(sdk: SDK): void {
  // One command per curated tool, in two menu contexts: request pane + table row.
  for (const cat of CATEGORIES) {
    for (const entry of cat.entries) {
      const cmdId = `insomnia.send.${entry.tool}`;
      sdk.commands.register(cmdId, {
        name: `Insomnia ▸ ${cat.label} ▸ ${friendlyShort(entry.tool)}`,
        group: "Insomnia (MCP)",
        run: (ctx) => handleSendCommand(sdk, entry.tool, ctx),
      });
      sdk.menu.registerItem({ type: "Request", commandId: cmdId, leadingIcon: "fas fa-moon" });
      sdk.menu.registerItem({ type: "RequestRow", commandId: cmdId, leadingIcon: "fas fa-moon" });
    }
  }

  // Prominent active-scan shortcut: offer to run the Insomnia vulnerability scan
  // on a request. Confirms first (an active scan is noisy/outbound).
  const scanCmd = "insomnia.active-scan";
  sdk.commands.register(scanCmd, {
    name: "⚡ Active scan with Insomnia (insomnia_scan)",
    group: "Insomnia (MCP)",
    run: (ctx) => {
      const ext = extractFromContext(ctx);
      if (!ext) {
        setStatus("No request in context to scan.", "#b45309");
        return;
      }
      const go = confirm(
        `Run an Insomnia active vulnerability scan on:\n  ${ext.url}\n\n` +
          `Findings will appear in the Insomnia Findings panel.`,
      );
      if (go) handleSendCommand(sdk, "insomnia_scan", ctx, true);
    },
  });
  sdk.menu.registerItem({ type: "Request", commandId: scanCmd, leadingIcon: "fas fa-bolt" });
  sdk.menu.registerItem({ type: "RequestRow", commandId: scanCmd, leadingIcon: "fas fa-bolt" });
}

function handleSendCommand(sdk: SDK, tool: string, ctx: unknown, run = false): void {
  const ext = extractFromContext(ctx);
  if (!ext) {
    setStatus("No request in context to send.", "#b45309");
    return;
  }
  state.loaded = ext;
  ui.loadedLabel.textContent = `Loaded: ${ext.method} ${truncate(ext.url, 70)}`;
  sdk.navigation.goTo(PAGE_PATH);
  // Select the tool and prefill (connect first if needed), then optionally run.
  const found = state.tools.find((t) => t.name === tool);
  if (found) {
    selectTool(found);
    if (run) void onRun(sdk);
  } else {
    void onConnect(sdk).then(() => {
      const t = state.tools.find((x) => x.name === tool);
      if (t) {
        selectTool(t);
        if (run) void onRun(sdk);
      } else {
        // The connected server doesn't expose this tool (e.g. the cloud build
        // gates some tools the local build has). Say so clearly instead of
        // failing with a cryptic "Tool not found on server", and leave the
        // request loaded so the user can pick another tool from the list.
        const label = friendlyShort(tool);
        setStatus(
          `"${label}" isn't available on this server (${state.tools.length} tools loaded). ` +
            `It may be a local-only tool. Pick another tool from the list — the request is loaded.`,
          "#b45309",
        );
      }
    });
  }
}

/** Pull request fields from a Caido CommandContext (Request pane or RequestRow). */
function extractFromContext(ctx: unknown): ExtractedRequest | null {
  if (!ctx || typeof ctx !== "object") return null;
  const c = ctx as Record<string, unknown>;
  if (c["type"] === "RequestContext" && c["request"]) {
    const r = c["request"] as Record<string, unknown>;
    return extractFromRaw(r["raw"] as string | undefined, {
      host: String(r["host"] ?? ""),
      port: Number(r["port"] ?? 0),
      path: String(r["path"] ?? "/"),
      query: String(r["query"] ?? ""),
      isTls: Boolean(r["isTls"]),
    });
  }
  if (c["type"] === "RequestRowContext" && Array.isArray(c["requests"]) && c["requests"].length) {
    const r = c["requests"][0] as Record<string, unknown>;
    // RequestMeta has no raw; reconstruct from meta.
    return extractFromRaw(undefined, {
      host: String(r["host"] ?? ""),
      port: Number(r["port"] ?? 0),
      path: String(r["path"] ?? "/"),
      query: String(r["query"] ?? ""),
      isTls: Boolean(r["isTls"]),
    });
  }
  return null;
}

// ------------------------------------------------------------------ helpers

function setStatus(msg: string, color: string): void {
  ui.status.textContent = msg;
  ui.status.style.color = color;
}
function setProgress(msg: string): void {
  ui.progress.textContent = msg;
}
function append(text: string): void {
  ui.results.textContent += text;
  ui.results.scrollTop = ui.results.scrollHeight;
}
function truncate(s: string, n: number): string {
  return s.length <= n ? s : s.slice(0, n) + "…";
}
