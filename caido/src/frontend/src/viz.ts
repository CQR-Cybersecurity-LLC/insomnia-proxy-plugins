/**
 * Rich result visualizations for the Insomnia (MCP) Caido plugin.
 *
 * Pure DOM builders (no SDK dependency) that turn parsed MCP results into
 * readable visuals instead of a raw text dump:
 *   - renderSeverityBar   : a stacked severity bar + per-level count chips
 *   - renderLiveScan      : the live scan panel (phase, %, findings-so-far,
 *                           per-severity chips filling as the scan runs, error)
 *   - renderFindingCards  : one expandable card per finding (severity-coloured,
 *                           confidence meter, CVE/CWE/module, evidence, remediation)
 *   - renderPortTable     : an open-ports table from a port-scan result
 *   - renderMetaStrip     : a tool/target/duration metadata strip
 *
 * Everything is built from the real server schemas:
 *   finding  = {type/name, url, severity, confidence(0..1), description,
 *               evidence, cve, cwe, module}        (core/findings.py)
 *   progress = {phase, percent, findings_count, open_ports,
 *               severities{CRITICAL..INFO:count}, error_detected}  (_parse_job_progress)
 */
import {
  SEVERITY_COLOR,
  SEVERITY_ORDER,
  severityCounts,
  sortFindings,
  type ParsedFinding,
  type ParsedPort,
} from "../../shared/output";

const ACCENT = "#7c3aed";

export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  props: Partial<HTMLElementTagNameMap[K]> = {},
  style = "",
): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  Object.assign(e, props);
  if (style) e.setAttribute("style", style);
  return e;
}

function sevColor(sev: string): string {
  return SEVERITY_COLOR[sev.toLowerCase()] ?? "#64748b";
}

function truncate(s: string, n: number): string {
  return s.length <= n ? s : s.slice(0, n) + "…";
}

/** A severity pill: coloured background, white text, "HIGH 3". */
export function sevChip(sev: string, n: number): HTMLElement {
  const c = sevColor(sev);
  const chip = el("span", {}, `display:inline-flex;align-items:center;gap:5px;background:${c}1f;border:1px solid ${c}66;color:${c};border-radius:999px;padding:2px 9px;font-size:11px;font-weight:700;line-height:1.6;`);
  chip.appendChild(el("span", { textContent: sev.toUpperCase() }));
  chip.appendChild(el("span", { textContent: String(n) }, `background:${c};color:#fff;border-radius:999px;min-width:16px;height:16px;display:inline-flex;align-items:center;justify-content:center;padding:0 4px;font-size:10px;`));
  return chip;
}

/**
 * A stacked horizontal severity bar (critical→info, most-severe left) plus a row
 * of count chips. Data is an ordered [{sev,n}] (from severityCounts) OR a raw
 * {SEV:n} map (live progress.severities).
 */
export function renderSeverityBar(counts: Array<{ sev: string; n: number }>): HTMLElement {
  const wrap = el("div", {}, "display:flex;flex-direction:column;gap:8px;");
  const total = counts.reduce((s, c) => s + c.n, 0);
  if (total === 0) {
    wrap.appendChild(el("div", { textContent: "No findings." }, "color:#64748b;font-size:12px;"));
    return wrap;
  }
  // stacked bar
  const bar = el("div", {}, "display:flex;height:12px;border-radius:6px;overflow:hidden;background:#f1f5f9;border:1px solid #e2e8f0;");
  for (const { sev, n } of counts) {
    const seg = el("div", { title: `${sev}: ${n}` }, `width:${(n / total) * 100}%;background:${sevColor(sev)};`);
    bar.appendChild(seg);
  }
  wrap.appendChild(bar);
  // chips
  const chips = el("div", {}, "display:flex;flex-wrap:wrap;gap:6px;");
  for (const { sev, n } of counts) chips.appendChild(sevChip(sev, n));
  wrap.appendChild(chips);
  return wrap;
}

/** Severity chips from a live {SEV:count} map (progress.severities). */
export function renderLiveSeverities(sev: Record<string, number>): HTMLElement {
  const counts = SEVERITY_ORDER.map((s) => ({ sev: s, n: sev[s.toUpperCase()] ?? 0 })).filter((x) => x.n > 0);
  const row = el("div", {}, "display:flex;flex-wrap:wrap;gap:6px;");
  if (counts.length === 0) {
    row.appendChild(el("span", { textContent: "no findings yet" }, "color:#64748b;font-size:11px;"));
    return row;
  }
  for (const { sev, n } of counts) row.appendChild(sevChip(sev, n));
  return row;
}

/** A small stat tile: a big number over a label. */
export function statTile(value: string, label: string, color = "#1e293b"): HTMLElement {
  const t = el("div", {}, "display:flex;flex-direction:column;align-items:center;min-width:64px;padding:6px 10px;background:#f8fafc;border:1px solid #e2e8f0;border-radius:8px;");
  t.appendChild(el("div", { textContent: value }, `font-size:20px;font-weight:800;color:${color};line-height:1.1;`));
  t.appendChild(el("div", { textContent: label }, "font-size:10px;color:#64748b;text-transform:uppercase;letter-spacing:.4px;margin-top:2px;"));
  return t;
}

/**
 * The LIVE scan panel shown while a background job runs. Returns the container
 * plus an `update(snap)` fn the poll loop calls each tick with the job snapshot.
 */
export interface LiveScan {
  root: HTMLElement;
  update(snap: {
    state: string;
    phase?: string;
    percent?: number;
    findingsCount?: number;
    openPorts?: number;
    elapsedS?: number;
    severities?: Record<string, number>;
    errorDetected?: boolean;
    lastActivity?: string;
  }): void;
}

export function renderLiveScan(toolName: string): LiveScan {
  const root = el("div", {}, "border:1px solid #e2e8f0;border-radius:10px;padding:12px;margin-top:8px;background:#fcfcff;");
  const head = el("div", {}, "display:flex;align-items:center;gap:8px;margin-bottom:8px;");
  const spinner = el("span", {}, `display:inline-block;width:12px;height:12px;border:2px solid #e2e8f0;border-top-color:${ACCENT};border-radius:50%;animation:insomnia-spin .7s linear infinite;`);
  const title = el("span", { textContent: `${toolName} running` }, `font-weight:700;color:${ACCENT};font-size:13px;`);
  const elapsed = el("span", { textContent: "0s" }, "color:#64748b;font-size:12px;margin-left:auto;");
  head.appendChild(spinner); head.appendChild(title); head.appendChild(elapsed);
  root.appendChild(head);

  const phase = el("div", { textContent: "starting…" }, "font-size:12px;color:#475569;margin-bottom:6px;");
  root.appendChild(phase);

  // determinate/indeterminate bar
  const track = el("div", {}, "height:8px;background:#f1f5f9;border-radius:4px;overflow:hidden;position:relative;margin-bottom:10px;");
  const slide = el("div", {}, `position:absolute;left:-40%;width:40%;height:100%;background:${ACCENT};border-radius:4px;animation:insomnia-slide 1.1s ease-in-out infinite;`);
  const fill = el("div", {}, `display:none;position:absolute;left:0;width:0%;height:100%;background:${ACCENT};border-radius:4px;transition:width .3s ease;`);
  track.appendChild(slide); track.appendChild(fill);
  root.appendChild(track);

  const tiles = el("div", {}, "display:flex;gap:8px;flex-wrap:wrap;margin-bottom:8px;");
  const tFindings = statTile("0", "findings");
  const tPorts = statTile("0", "open ports");
  const tPct = statTile("—", "progress");
  tiles.appendChild(tFindings); tiles.appendChild(tPorts); tiles.appendChild(tPct);
  root.appendChild(tiles);

  const sevRow = el("div", {}, "margin-bottom:6px;");
  root.appendChild(sevRow);

  const errorBanner = el("div", {}, "display:none;background:#fef2f2;border:1px solid #fecaca;color:#dc2626;border-radius:8px;padding:6px 10px;font-size:12px;font-weight:600;margin-bottom:6px;");
  root.appendChild(errorBanner);

  const activity = el("div", {}, "font-family:monospace;font-size:11px;color:#64748b;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;");
  root.appendChild(activity);

  const setNum = (tile: HTMLElement, v: string) => {
    const n = tile.firstElementChild as HTMLElement | null;
    if (n) n.textContent = v;
  };

  return {
    root,
    update(snap) {
      if (snap.elapsedS != null) elapsed.textContent = `${Math.round(snap.elapsedS)}s`;
      phase.textContent = snap.phase || (snap.state === "running" ? "working…" : snap.state);
      if (snap.percent != null && !isNaN(snap.percent)) {
        slide.style.display = "none"; fill.style.display = "block";
        fill.style.width = `${Math.max(0, Math.min(100, Math.round(snap.percent)))}%`;
        setNum(tPct, `${Math.round(snap.percent)}%`);
      } else {
        slide.style.display = "block"; fill.style.display = "none";
        setNum(tPct, "—");
      }
      setNum(tFindings, String(snap.findingsCount ?? 0));
      setNum(tPorts, String(snap.openPorts ?? 0));
      // live severity chips
      sevRow.innerHTML = "";
      if (snap.severities && Object.keys(snap.severities).length) {
        sevRow.appendChild(renderLiveSeverities(snap.severities));
      }
      if (snap.errorDetected) {
        errorBanner.style.display = "block";
        errorBanner.textContent = "⚠ the scanner reported an error (traceback / import) — results may be incomplete";
      } else {
        errorBanner.style.display = "none";
      }
      if (snap.lastActivity) activity.textContent = snap.lastActivity;
    },
  };
}

/** A tool/target/duration/outcome metadata strip shown above a result. */
export function renderMetaStrip(opts: {
  tool: string;
  target?: string;
  durationS?: number;
  findings?: number;
  ports?: number;
  state?: string;
}): HTMLElement {
  const strip = el("div", {}, "display:flex;flex-wrap:wrap;align-items:center;gap:8px;padding:8px 10px;background:#faf5ff;border:1px solid #e9d5ff;border-radius:8px;margin-bottom:8px;font-size:12px;");
  const pill = (label: string, val: string, c = "#475569") => {
    const p = el("span", {}, "display:inline-flex;gap:5px;align-items:center;");
    p.appendChild(el("span", { textContent: label }, "color:#94a3b8;"));
    p.appendChild(el("span", { textContent: val }, `color:${c};font-weight:600;`));
    return p;
  };
  strip.appendChild(el("span", { textContent: opts.tool }, `font-weight:800;color:${ACCENT};`));
  if (opts.target) strip.appendChild(pill("target", truncate(opts.target, 48)));
  if (opts.durationS != null) strip.appendChild(pill("took", `${opts.durationS.toFixed(1)}s`));
  if (opts.findings != null) strip.appendChild(pill("findings", String(opts.findings), opts.findings ? "#dc2626" : "#16a34a"));
  if (opts.ports != null) strip.appendChild(pill("open ports", String(opts.ports)));
  if (opts.state) strip.appendChild(pill("state", opts.state, opts.state === "completed" ? "#16a34a" : "#b45309"));
  return strip;
}

/**
 * Findings as expandable cards (severity-coloured left rail, confidence meter,
 * CVE/CWE/module tags, evidence + remediation revealed on click). Most-severe
 * first. Returns a scrollable container.
 */
export function renderFindingCards(findings: ParsedFinding[]): HTMLElement {
  const wrap = el("div", {}, "display:flex;flex-direction:column;gap:8px;");
  for (const f of sortFindings(findings)) {
    const c = sevColor(f.severity);
    const card = el("div", {}, `border:1px solid #e2e8f0;border-left:4px solid ${c};border-radius:8px;background:#fff;overflow:hidden;`);
    const head = el("div", {}, "display:flex;align-items:center;gap:8px;padding:8px 10px;cursor:pointer;");
    head.appendChild(el("span", { textContent: f.severity.toUpperCase() }, `background:${c};color:#fff;border-radius:4px;padding:1px 7px;font-size:10px;font-weight:800;`));
    head.appendChild(el("span", { textContent: f.name }, "font-weight:700;color:#1e293b;font-size:13px;flex:1;"));
    if (f.confidence != null) {
      head.appendChild(confidenceMeter(f.confidence));
    }
    const caret = el("span", { textContent: "▸" }, "color:#94a3b8;font-size:11px;");
    head.appendChild(caret);
    card.appendChild(head);

    const body = el("div", {}, "display:none;padding:0 10px 10px;font-size:12px;color:#475569;");
    if (f.url) {
      const u = el("div", {}, "margin:4px 0;");
      u.appendChild(el("span", { textContent: "Location " }, "color:#94a3b8;"));
      u.appendChild(el("span", { textContent: f.url }, "font-family:monospace;color:#1e293b;word-break:break-all;"));
      body.appendChild(u);
    }
    const tags = el("div", {}, "display:flex;flex-wrap:wrap;gap:6px;margin:6px 0;");
    if (f.cve) tags.appendChild(tag(f.cve, "#7c3aed"));
    if (f.cwe) tags.appendChild(tag(`CWE-${String(f.cwe).replace(/^cwe-?/i, "")}`, "#2563eb"));
    if (f.module) tags.appendChild(tag(f.module, "#64748b"));
    if (tags.children.length) body.appendChild(tags);
    if (f.description) body.appendChild(block("Description", f.description));
    if (f.evidence) body.appendChild(blockMono("Evidence", f.evidence));
    const rem = (f as unknown as { remediation?: string }).remediation;
    if (rem) body.appendChild(block("Remediation", rem));
    card.appendChild(body);

    head.addEventListener("click", () => {
      const open = body.style.display === "block";
      body.style.display = open ? "none" : "block";
      caret.textContent = open ? "▸" : "▾";
    });
    wrap.appendChild(card);
  }
  return wrap;
}

function confidenceMeter(conf: number): HTMLElement {
  const pct = Math.round(Math.max(0, Math.min(1, conf)) * 100);
  const c = pct >= 85 ? "#16a34a" : pct >= 50 ? "#b45309" : "#94a3b8";
  const m = el("span", { title: `confidence ${pct}%` }, "display:inline-flex;align-items:center;gap:4px;");
  const track = el("span", {}, "width:40px;height:6px;background:#f1f5f9;border-radius:3px;overflow:hidden;display:inline-block;");
  track.appendChild(el("span", {}, `display:block;width:${pct}%;height:100%;background:${c};`));
  m.appendChild(track);
  m.appendChild(el("span", { textContent: `${pct}%` }, `font-size:10px;color:${c};font-weight:700;`));
  return m;
}

function tag(text: string, c: string): HTMLElement {
  return el("span", { textContent: text }, `background:${c}1a;color:${c};border:1px solid ${c}44;border-radius:5px;padding:1px 6px;font-size:11px;font-weight:600;`);
}

function block(label: string, text: string): HTMLElement {
  const b = el("div", {}, "margin:6px 0;");
  b.appendChild(el("div", { textContent: label }, "color:#94a3b8;font-size:10px;text-transform:uppercase;letter-spacing:.4px;margin-bottom:2px;"));
  b.appendChild(el("div", { textContent: text }, "color:#334155;line-height:1.5;"));
  return b;
}

function blockMono(label: string, text: string): HTMLElement {
  const b = el("div", {}, "margin:6px 0;");
  b.appendChild(el("div", { textContent: label }, "color:#94a3b8;font-size:10px;text-transform:uppercase;letter-spacing:.4px;margin-bottom:2px;"));
  const pre = el("pre", { textContent: text }, "margin:0;background:#f8fafc;border:1px solid #e2e8f0;border-radius:6px;padding:6px 8px;font-size:11px;color:#334155;white-space:pre-wrap;max-height:160px;overflow:auto;");
  b.appendChild(pre);
  return b;
}

/** An open-ports table from a parsed port-scan result. */
export function renderPortTable(ports: ParsedPort[]): HTMLElement {
  const wrap = el("div", {}, "border:1px solid #e2e8f0;border-radius:8px;overflow:hidden;");
  const table = el("table", {}, "width:100%;border-collapse:collapse;font-size:12px;");
  table.innerHTML =
    "<thead><tr>" +
    ["Port", "Proto", "State", "Service", "Version"]
      .map((h) => `<th style="text-align:left;padding:5px 8px;border-bottom:1px solid #e2e8f0;color:#64748b;background:#f8fafc;">${h}</th>`)
      .join("") +
    "</tr></thead>";
  const tb = el("tbody", {});
  for (const p of ports) {
    const open = p.state === "open";
    const tr = el("tr", {}, "border-bottom:1px solid #f1f5f9;");
    tr.appendChild(el("td", { textContent: String(p.port) }, "padding:4px 8px;font-weight:700;font-family:monospace;color:#1e293b;"));
    tr.appendChild(el("td", { textContent: p.proto }, "padding:4px 8px;color:#64748b;"));
    const st = el("td", {}, "padding:4px 8px;");
    st.appendChild(el("span", { textContent: p.state }, `color:${open ? "#16a34a" : "#b45309"};font-weight:700;`));
    tr.appendChild(st);
    tr.appendChild(el("td", { textContent: p.service || "—" }, "padding:4px 8px;color:#334155;"));
    tr.appendChild(el("td", { textContent: p.version || "" }, "padding:4px 8px;color:#64748b;font-size:11px;"));
    tb.appendChild(tr);
  }
  table.appendChild(tb);
  wrap.appendChild(table);
  return wrap;
}

/** Collapsible "raw output" details so the console text is available but not dominant. */
export function renderRawDetails(text: string): HTMLElement {
  const d = el("details", {}, "margin-top:8px;");
  const s = el("summary", { textContent: "Raw output" }, "cursor:pointer;color:#64748b;font-size:12px;user-select:none;");
  d.appendChild(s);
  d.appendChild(el("pre", { textContent: text }, "margin:6px 0 0;background:#f8fafc;border:1px solid #e2e8f0;border-radius:8px;padding:8px;font-family:monospace;font-size:11.5px;white-space:pre-wrap;max-height:300px;overflow:auto;color:#334155;"));
  return d;
}

export { severityCounts };
