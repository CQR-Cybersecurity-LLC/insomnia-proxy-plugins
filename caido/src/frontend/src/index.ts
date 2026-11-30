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
import { formatToolOutput, sortFindings, severityCounts, type ParsedFinding } from "../../shared/output";
import {
  renderLiveScan, renderMetaStrip, renderSeverityBar, renderFindingCards,
  renderPortTable, renderRawDetails, type LiveScan,
} from "./viz";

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
  viz: HTMLElement;
  progress: HTMLElement;
  progressRow: HTMLElement;
  runBtn: HTMLButtonElement;
};

// The live-scan viz handle for the currently-running job (null when idle).
let liveScan: LiveScan | null = null;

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
  importRow.appendChild(el("span", { textContent: "Also add findings to Caido's native Findings view" }));
  const runBtn = el("button", { textContent: "Run tool", disabled: true }, btnStyle(true)) as HTMLButtonElement;
  right.appendChild(toolHeading);
  right.appendChild(toolDesc);
  right.appendChild(form);
  right.appendChild(loadedLabel);
  right.appendChild(importRow);
  right.appendChild(runBtn);
  body.appendChild(right);
  root.appendChild(body);

  // Results + progress. The progress strip is a real visual row: an animated
  // spinner + a text line + an indeterminate bar (shown only while a job runs),
  // so a long/backgrounded scan always visibly shows it is working.
  const progressRow = el("div", {}, "display:none;align-items:center;gap:8px;min-height:18px;");
  const spinner = el("span", {}, `display:inline-block;width:12px;height:12px;border:2px solid #e2e8f0;border-top-color:${ACCENT};border-radius:50%;animation:insomnia-spin 0.7s linear infinite;`);
  const progress = el("div", { textContent: " " }, "color:#475569;font-size:12px;flex:1;");
  const progressBar = el("div", { id: "insomnia-bar-track" } as Partial<HTMLDivElement>, "width:140px;height:6px;background:#f1f5f9;border-radius:3px;overflow:hidden;position:relative;");
  // Two children: an indeterminate slider (shown when percent unknown) and a
  // determinate fill (shown when the server reports a percentage).
  progressBar.innerHTML =
    `<div id="insomnia-bar-slide" style="position:absolute;left:-40%;width:40%;height:100%;background:${ACCENT};border-radius:3px;animation:insomnia-slide 1.1s ease-in-out infinite;"></div>` +
    `<div id="insomnia-bar-fill" style="display:none;position:absolute;left:0;width:0%;height:100%;background:${ACCENT};border-radius:3px;transition:width .3s ease;"></div>`;
  progressRow.appendChild(spinner);
  progressRow.appendChild(progress);
  progressRow.appendChild(progressBar);
  root.appendChild(progressRow);
  // Keyframes for the spinner + bar (injected once).
  if (!document.getElementById("insomnia-kf")) {
    const kf = el("style", { id: "insomnia-kf" } as Partial<HTMLStyleElement>);
    kf.textContent =
      "@keyframes insomnia-spin{to{transform:rotate(360deg)}}" +
      "@keyframes insomnia-slide{0%{left:-40%}50%{left:60%}100%{left:100%}}";
    document.head.appendChild(kf);
  }
  // The rich visualization surface. The live-scan panel and the structured
  // result view (meta strip + severity bar + finding cards + port table +
  // collapsible raw output) are rendered here — NOT a raw text dump.
  const viz = el("div", {}, "flex:1;min-height:120px;overflow:auto;");
  root.appendChild(viz);

  // The plain console log is kept as a secondary scrollback (toggle to show it).
  const logToggle = el("label", {}, "display:flex;align-items:center;gap:6px;font-size:11px;color:#64748b;margin-top:4px;cursor:pointer;");
  const logCheck = el("input", { type: "checkbox" }) as HTMLInputElement;
  logToggle.appendChild(logCheck);
  logToggle.appendChild(el("span", { textContent: "Show raw log" }));
  root.appendChild(logToggle);
  const results = el("pre", {}, "display:none;height:120px;overflow:auto;background:#f8f9fa;border:1px solid #e2e8f0;border-radius:6px;padding:8px;margin:4px 0 0;font-family:monospace;font-size:12px;white-space:pre-wrap;");
  logCheck.addEventListener("change", () => { results.style.display = logCheck.checked ? "block" : "none"; });
  root.appendChild(results);

  ui = {
    endpoint, apiKey, status, balance, search, toolList, toolHeading, toolDesc, form, loadedLabel,
    importCheck, results, viz, progress, progressRow, runBtn,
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
  setStatus(`Running ${friendlyShort(tool.name)} …`, "#64748b");
  // Mount the LIVE scan visualization immediately (phase, %, findings-so-far,
  // per-severity chips, error banner) so even a synchronous call visibly works.
  mountLiveScan(friendlyShort(tool.name));
  showProgress(true);
  setProgress(`${friendlyShort(tool.name)} running …`);

  const started = Date.now();
  const r = await sdk.backend.runTool(tool.name, args);
  if (!r.ok) {
    ui.runBtn.disabled = false;
    showProgress(false);
    clearLiveScan();
    append(`[error] ${r.error}\n`);
    setStatus(`${friendlyShort(tool.name)} failed: ${r.error}`, "#dc2626");
    toast(sdk, `${friendlyShort(tool.name)} failed: ${r.error}`, "error");
    return;
  }
  if (r.jobId) {
    append(`… started background job ${r.jobId} — polling for progress\n`);
    void pollToCompletion(sdk, tool.name, r.jobId);
    return;
  }
  ui.runBtn.disabled = false;
  showProgress(false);
  clearLiveScan();
  showResult(sdk, tool.name, r.result?.text ?? "", r.result?.isError ?? false, (Date.now() - started) / 1000);
}

/** Mount a fresh live-scan viz panel into the viz surface. */
function mountLiveScan(toolName: string): void {
  ui.viz.innerHTML = "";
  liveScan = renderLiveScan(toolName);
  ui.viz.appendChild(liveScan.root);
}
function clearLiveScan(): void {
  liveScan = null;
}

async function pollToCompletion(sdk: SDK, toolName: string, jobId: string): Promise<void> {
  showProgress(true);
  setProgress(`${friendlyShort(toolName)} starting …`);
  let polls = 0;
  const tick = async (): Promise<void> => {
    const r = await sdk.backend.pollJob(jobId);
    if (!r.ok || !r.snapshot) {
      ui.runBtn.disabled = false;
      showProgress(false);
      append(`[error polling job] ${r.error ?? "unknown"}\n`);
      setStatus(`${friendlyShort(toolName)} — lost the job (${r.error ?? "poll failed"})`, "#dc2626");
      return;
    }
    const s = r.snapshot;
    // Feed the LIVE scan visualization: phase, %, findings-so-far, open ports,
    // per-severity chips (s.severities) and the error banner (s.errorDetected).
    if (liveScan) {
      liveScan.update({
        state: s.state, phase: s.phase, percent: s.percent,
        findingsCount: s.findingsCount, openPorts: s.openPorts, elapsedS: s.elapsedS,
        severities: s.severities, errorDetected: s.errorDetected, lastActivity: s.lastActivity,
      });
    }
    // Keep the compact strip line + status in sync too.
    const parts = [friendlyShort(toolName), s.state];
    if (s.elapsedS != null) parts.push(`${Math.round(s.elapsedS)}s`);
    if (s.progress) parts.push(s.progress);
    else if (s.lastActivity) parts.push(s.lastActivity);
    setProgress(parts.join("  ·  "));
    setProgressPercent(s.percent ?? null);
    const terminal = ["completed", "failed", "timed_out", "cancelled"].includes(s.state);
    if (terminal) {
      ui.runBtn.disabled = false;
      showProgress(false);
      clearLiveScan();
      const out = s.result ?? (s.error ? `[job ${s.state}] ${s.error}` : `[job ${s.state}]`);
      showResult(sdk, toolName, out, s.state === "failed" || s.state === "timed_out",
        s.elapsedS, s.state);
      return;
    }
    polls++;
    const wait = Math.min(5000, 1500 + polls * 250);
    state.activePoll = setTimeout(() => void tick(), wait);
  };
  void tick();
}

/**
 * Render a tool result as a RICH visualization (meta strip + severity bar +
 * finding cards + port table + collapsible raw), push findings to Caido's native
 * Findings view (with dedup), and set a tidy status + toast. This is the single
 * place every result flows through — it never dumps raw transport noise.
 */
function showResult(sdk: SDK, toolName: string, raw: string, isError: boolean,
                    durationS?: number, state?: string): void {
  const fmt = formatToolOutput(raw);
  append(`\n── ${toolName} ──\n${fmt.text}\n`);
  ui.viz.innerHTML = "";

  // Metadata strip (tool / target / duration / counts / state).
  ui.viz.appendChild(renderMetaStrip({
    tool: friendlyShort(toolName),
    target: state_target(),
    durationS,
    findings: fmt.findings.length || undefined,
    ports: fmt.ports.filter((p) => p.state === "open").length || undefined,
    state: state ?? (isError ? "failed" : "completed"),
  }));

  if (isError) {
    const err = el("div", { textContent: fmt.text || "The tool returned an error result." },
      "background:#fef2f2;border:1px solid #fecaca;color:#dc2626;border-radius:8px;padding:10px;font-size:12px;white-space:pre-wrap;");
    ui.viz.appendChild(err);
    setStatus(`${toolName} returned an error result.`, "#b45309");
    toast(sdk, `${friendlyShort(toolName)} returned an error`, "error");
    return;
  }

  // Findings → severity bar + expandable cards (richest view).
  if (fmt.findings.length > 0) {
    const sorted = sortFindings(fmt.findings);
    const sevSec = section("Severity breakdown");
    sevSec.appendChild(renderSeverityBar(severityCounts(sorted)));
    ui.viz.appendChild(sevSec);
    const fSec = section(`Findings (${sorted.length})`);
    fSec.appendChild(renderFindingCards(sorted));
    ui.viz.appendChild(fSec);
    if (ui.importCheck.checked) void pushNativeFindings(sdk, toolName, sorted);
    setStatus(`${toolName} — ${fmt.summary}`, "#16a34a");
    toast(sdk, `${friendlyShort(toolName)}: ${fmt.summary}`, "success");
  } else if (fmt.ports.length > 0) {
    // Port-scan / network → open-ports table.
    const pSec = section(`Open ports (${fmt.ports.filter((p) => p.state === "open").length})`);
    pSec.appendChild(renderPortTable(fmt.ports));
    ui.viz.appendChild(pSec);
    setStatus(`${toolName} — ${fmt.summary}`, "#16a34a");
    toast(sdk, `${friendlyShort(toolName)}: ${fmt.summary}`, "success");
  } else {
    // No structured data → show the cleaned text prominently (not collapsed).
    const t = el("pre", { textContent: fmt.text }, "margin:0;background:#f8fafc;border:1px solid #e2e8f0;border-radius:8px;padding:10px;font-family:monospace;font-size:11.5px;white-space:pre-wrap;max-height:360px;overflow:auto;color:#334155;");
    ui.viz.appendChild(t);
    setStatus(`${toolName} completed — ${fmt.summary}`, "#16a34a");
    toast(sdk, `${friendlyShort(toolName)} completed — ${fmt.summary}`, "success");
  }

  // Always offer the raw output as a collapsible, plus a "Load full report"
  // affordance for scan tools (which emit ASCII; the full findings JSON is
  // retrievable via insomnia_report format=json).
  if (fmt.findings.length > 0 || fmt.ports.length > 0) {
    ui.viz.appendChild(renderRawDetails(fmt.text));
  }
  if (isScanLikeTool(toolName)) {
    ui.viz.appendChild(reportButton(sdk, toolName));
  }
}

function section(title: string): HTMLElement {
  const s = el("div", {}, "margin-top:10px;");
  s.appendChild(el("div", { textContent: title }, "font-size:11px;font-weight:700;color:#64748b;text-transform:uppercase;letter-spacing:.5px;margin-bottom:6px;"));
  return s;
}

function state_target(): string | undefined {
  return state.loaded ? state.loaded.url : undefined;
}

const SCAN_LIKE = new Set([
  "insomnia_scan", "insomnia_oneday", "insomnia_cve", "insomnia_sqli", "insomnia_nosqli",
  "insomnia_webexploit", "insomnia_api", "insomnia_graphql", "insomnia_cms",
]);
function isScanLikeTool(tool: string): boolean {
  return SCAN_LIKE.has(tool);
}

/**
 * "Load full report (JSON)" button — for scan tools that print ASCII, pull the
 * structured report back via insomnia_report(format=json) and render real
 * finding cards from authoritative JSON instead of best-effort text parsing.
 */
function reportButton(sdk: SDK, toolName: string): HTMLElement {
  const wrap = el("div", {}, "margin-top:8px;");
  const btn = el("button", { textContent: "Load full report (JSON) →" }, btnStyle(false) + "font-size:12px;");
  btn.addEventListener("click", () => {
    btn.disabled = true;
    btn.textContent = "Loading report…";
    void (async () => {
      try {
        const r = await sdk.backend.runTool("insomnia_report", { format: "json" });
        const text = r.ok ? (r.result?.text ?? "") : "";
        const fmt = formatToolOutput(text);
        if (fmt.findings.length > 0) {
          const sorted = sortFindings(fmt.findings);
          const holder = el("div", {}, "margin-top:8px;");
          const sevSec = section("Report severity breakdown");
          sevSec.appendChild(renderSeverityBar(severityCounts(sorted)));
          holder.appendChild(sevSec);
          const fSec = section(`Report findings (${sorted.length})`);
          fSec.appendChild(renderFindingCards(sorted));
          holder.appendChild(fSec);
          wrap.appendChild(holder);
          if (ui.importCheck.checked) void pushNativeFindings(sdk, toolName, sorted);
          toast(sdk, `Report: ${fmt.summary}`, "success");
        } else {
          wrap.appendChild(renderRawDetails(fmt.text || "No JSON report found. Re-run the scan with a report enabled."));
          toast(sdk, "No structured findings in the latest report", "info");
        }
        btn.style.display = "none";
      } catch (e) {
        btn.disabled = false;
        btn.textContent = "Load full report (JSON) →";
        toast(sdk, `Could not load report: ${e instanceof Error ? e.message : String(e)}`, "error");
      }
    })();
  });
  wrap.appendChild(btn);
  return wrap;
}

/**
 * Create a native Caido Finding per parsed finding so they land in Caido's own
 * Findings view (not only our in-page table). `dedupeKey` means re-running the
 * same scan won't stack duplicates. Attaches to the originating request when we
 * captured its ID. Best-effort: silently no-ops if the SDK lacks the API.
 */
async function pushNativeFindings(sdk: SDK, toolName: string, findings: ParsedFinding[]): Promise<void> {
  const reqId = state.loaded?.requestId;
  if (!reqId) return; // native findings must attach to a request id
  const f = (sdk as unknown as { findings?: { createFinding?: (id: string, o: unknown) => Promise<unknown> } }).findings;
  if (!f || typeof f.createFinding !== "function") return;
  for (const fn of findings) {
    try {
      const title = `[Insomnia] ${fn.name}` + (fn.severity ? ` (${fn.severity})` : "");
      const descParts = [
        `Severity: ${fn.severity || "info"}`,
        fn.cve ? `CVE: ${fn.cve}` : "",
        fn.url ? `Location: ${fn.url}` : "",
        `Reported by Insomnia MCP tool ${toolName}.`,
      ].filter(Boolean);
      await f.createFinding(reqId, {
        title,
        reporter: "Insomnia (MCP)",
        description: descParts.join("\n"),
        dedupeKey: `insomnia:${fn.name}:${fn.url}:${fn.cve}`,
      });
    } catch {
      /* native findings are best-effort; the table + console still have them */
    }
  }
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

  // "Send to Replay" — the Caido-native analogue of Burp's Send to Repeater.
  // Opens the captured request in a new Caido Replay tab so the user can edit +
  // resend it by hand (distinct from sending it to the Insomnia scanner).
  const replayCmd = "insomnia.send-to-replay";
  sdk.commands.register(replayCmd, {
    name: "Send to Replay (Caido)",
    group: "Insomnia (MCP)",
    run: (ctx) => void sendToReplay(sdk, ctx),
  });
  sdk.menu.registerItem({ type: "Request", commandId: replayCmd, leadingIcon: "fas fa-paper-plane" });
  sdk.menu.registerItem({ type: "RequestRow", commandId: replayCmd, leadingIcon: "fas fa-paper-plane" });
}

/**
 * Open the captured request in a new Caido Replay session/tab. Prefers the
 * request's own ID (exact replay of the stored request); falls back to a raw
 * session reconstructed from the extracted fields when no ID is present.
 */
async function sendToReplay(sdk: SDK, ctx: unknown): Promise<void> {
  const ext = extractFromContext(ctx);
  if (!ext) {
    toast(sdk, "No request in context to send to Replay.", "warning");
    return;
  }
  try {
    const replay = (sdk as unknown as { replay?: Record<string, (...a: unknown[]) => unknown> }).replay;
    if (!replay || typeof replay["createSession"] !== "function") {
      toast(sdk, "This Caido version has no Replay SDK.", "warning");
      return;
    }
    let session: unknown;
    if (ext.requestId) {
      session = await replay["createSession"]({ type: "ID", id: ext.requestId });
    } else {
      const raw = reconstructRaw(ext);
      session = await replay["createSession"]({
        type: "Raw",
        raw,
        connectionInfo: { host: ext.host, port: ext.port || (ext.isTls ? 443 : 80), isTLS: ext.isTls },
      });
    }
    const sid = (session as Record<string, unknown>)?.["id"];
    if (sid != null && typeof replay["openTab"] === "function") {
      replay["openTab"](String(sid), { select: true });
    }
    toast(sdk, `Sent ${ext.method} ${truncate(ext.url, 40)} to Replay`, "success");
  } catch (e) {
    toast(sdk, `Send to Replay failed: ${e instanceof Error ? e.message : String(e)}`, "error");
  }
}

/** Reconstruct a raw HTTP request from extracted fields (Replay raw fallback). */
function reconstructRaw(e: ExtractedRequest): string {
  const target = (e.path || "/") + (e.query ? (e.query.startsWith("?") ? e.query : "?" + e.query) : "");
  const lines = [`${e.method} ${target} HTTP/1.1`];
  const hasHost = /^host:/im.test(e.headersBlock);
  if (!hasHost) lines.push(`Host: ${e.host}`);
  if (e.headersBlock) lines.push(...e.headersBlock.split("\n"));
  return lines.join("\r\n") + "\r\n\r\n" + (e.body ?? "");
}

/** Best-effort toast; falls back to the status line if the SDK lacks toasts. */
function toast(sdk: SDK, message: string, variant: "success" | "error" | "warning" | "info"): void {
  try {
    const w = (sdk as unknown as { window?: { showToast?: (m: string, o?: unknown) => void } }).window;
    if (w && typeof w.showToast === "function") {
      w.showToast(message, { variant, duration: variant === "error" ? 6000 : 3500 });
      return;
    }
  } catch {
    /* fall through to status */
  }
  const color = variant === "error" ? "#dc2626" : variant === "warning" ? "#b45309" : variant === "success" ? "#16a34a" : "#2563eb";
  setStatus(message, color);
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
  setStatus(
    `Loaded ${ext.method} ${truncate(ext.url, 48)} → ${friendlyShort(tool)}${run ? " (running…)" : " — review & Run"}`,
    "#2563eb",
  );
  // Select the tool and prefill (connect first if needed), then optionally run.
  const found = state.tools.find((t) => t.name === tool);
  if (found) {
    selectTool(found);
    if (run) void onRun(sdk);
  } else {
    setStatus(`Connecting to the Insomnia server to load ${friendlyShort(tool)} …`, "#64748b");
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
    const ext = extractFromRaw(r["raw"] as string | undefined, {
      host: String(r["host"] ?? ""),
      port: Number(r["port"] ?? 0),
      path: String(r["path"] ?? "/"),
      query: String(r["query"] ?? ""),
      isTls: Boolean(r["isTls"]),
    });
    if (r["id"] != null) ext.requestId = String(r["id"]);
    return ext;
  }
  if (c["type"] === "RequestRowContext" && Array.isArray(c["requests"]) && c["requests"].length) {
    const r = c["requests"][0] as Record<string, unknown>;
    // RequestMeta has no raw; reconstruct from meta.
    const ext = extractFromRaw(undefined, {
      host: String(r["host"] ?? ""),
      port: Number(r["port"] ?? 0),
      path: String(r["path"] ?? "/"),
      query: String(r["query"] ?? ""),
      isTls: Boolean(r["isTls"]),
    });
    if (r["id"] != null) ext.requestId = String(r["id"]);
    return ext;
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
/** Show or hide the animated progress strip (spinner + bar). */
function showProgress(on: boolean): void {
  ui.progressRow.style.display = on ? "flex" : "none";
  if (!on) {
    ui.progress.textContent = " ";
    setProgressPercent(null); // reset to indeterminate for next run
  }
}
/**
 * Switch the progress bar between determinate (a filled width for `pct` 0–100)
 * and indeterminate (the sliding block) when `pct` is null.
 */
function setProgressPercent(pct: number | null): void {
  const slide = document.getElementById("insomnia-bar-slide");
  const fill = document.getElementById("insomnia-bar-fill");
  if (!slide || !fill) return;
  if (pct == null || isNaN(pct)) {
    slide.style.display = "block";
    fill.style.display = "none";
  } else {
    slide.style.display = "none";
    fill.style.display = "block";
    fill.style.width = `${Math.max(0, Math.min(100, Math.round(pct)))}%`;
  }
}
function append(text: string): void {
  ui.results.textContent += text;
  ui.results.scrollTop = ui.results.scrollHeight;
}
function truncate(s: string, n: number): string {
  return s.length <= n ? s : s.slice(0, n) + "…";
}
