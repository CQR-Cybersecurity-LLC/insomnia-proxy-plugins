/**
 * Output formatting for Insomnia MCP tool results.
 *
 * Tool output is CLI-formatted console text (ASCII tables, banners) wrapped by a
 * server-added `$ <cmd>` / `[exit=N]` header and the occasional `__SCAN_ID__:…`
 * marker. This module cleans that transport noise while PRESERVING the readable
 * ASCII tables/banners the scanners emit, so each command gets a tidy "fancy"
 * output block. It also detects JSON findings so they can go to the findings
 * table instead of the raw console.
 *
 * Mirror of integrations/burp/.../OutputFormatter.java.
 */

export interface FormattedOutput {
  /** Cleaned, display-ready text (ASCII tables/banners kept). */
  text: string;
  /** Parsed findings if the output was findings-JSON, else []. */
  findings: ParsedFinding[];
  /** Parsed open ports when the output is a port-scan/network result, else []. */
  ports: ParsedPort[];
  /** A one-line summary for the status bar (best-effort). */
  summary: string;
}

/** Canonical severity → display colour (shared by every viz). */
export const SEVERITY_COLOR: Record<string, string> = {
  critical: "#dc2626", high: "#ea580c", medium: "#b45309",
  low: "#2563eb", info: "#64748b",
};

/** Severity order, most-severe first. */
export const SEVERITY_ORDER = ["critical", "high", "medium", "low", "info"] as const;

/** Count findings per canonical severity, most-severe first. */
export function severityCounts(findings: ParsedFinding[]): Array<{ sev: string; n: number }> {
  const c: Record<string, number> = {};
  for (const f of findings) {
    const s = f.severity.toLowerCase();
    const k = SEVERITY_ORDER.includes(s as typeof SEVERITY_ORDER[number]) ? s : "info";
    c[k] = (c[k] ?? 0) + 1;
  }
  return SEVERITY_ORDER.map((sev) => ({ sev, n: c[sev] ?? 0 })).filter((x) => x.n > 0);
}

export interface ParsedFinding {
  name: string;
  severity: string;
  url: string;
  cve: string;
  /** 0..1 scanner confidence when present. */
  confidence?: number;
  description?: string;
  evidence?: string;
  module?: string;
  cwe?: string;
}

/** One row of a parsed port-scan result. */
export interface ParsedPort {
  port: number;
  proto: string; // tcp|udp
  state: string; // open|filtered|closed
  service: string;
  version?: string;
}

/** Strip transport noise but keep the human-readable scanner output. */
export function cleanOutput(raw: string): string {
  if (!raw) return "";
  let t = raw;
  // 0) Stray ANSI colour escapes (non-TTY capture can leak these).
  t = t.replace(/\x1b\[[0-9;]*[A-Za-z]/g, "");
  // 1) Leading `$ '…python…' '…insomnia.py' <subcmd> …` command echo line.
  t = t.replace(/^\$ .*?insomnia(?:\.py)?['"]?.*(?:\r?\n)/, "");
  // 2) `[exit=N]` status line the server prepends.
  t = t.replace(/^\[exit=-?\d+\]\s*(?:\r?\n)/m, "");
  // 3) Internal scan-id marker lines.
  t = t.replace(/^__SCAN_ID__:.*(?:\r?\n)?/gm, "");
  // 4) Harmless server startup noise that prepends to otherwise-clean output —
  //    NOT errors. The real server emits TWO such lines on some container builds:
  //      [WARNING] pycompat module not available: No module named 'libs'
  //      [!] Warning: i18n module not available, --language flag ignored
  //    Strip both (and any similar "<module> not available" / i18n language note).
  t = t.replace(/^\[WARNING\][^\r\n]*module not available[^\r\n]*(?:\r?\n)/gim, "");
  t = t.replace(/^\[!\] Warning:[^\r\n]*module not available[^\r\n]*(?:\r?\n)/gim, "");
  t = t.replace(/^\[!\] Warning:[^\r\n]*--language[^\r\n]*(?:\r?\n)/gim, "");
  // 5) The big ASCII-art banner the suite prints at the top of most tools: a block
  //    of solid-block (█) rows plus the "Cybersecurity Suite vX" box-drawing title
  //    card. It's ~15 lines of pure logo on EVERY result — strip it so output
  //    starts with the actual content, not a wall of logo. We only remove banner
  //    lines (█ runs, box-drawing title rows, the two suite tagline lines); real
  //    box-drawing section headers like "║ PASSIVE PORT SCANNER ║" are kept
  //    because they carry text other than the suite name/platform tagline.
  t = stripBanner(t);
  // 6) Collapse 3+ blank lines to a single blank line.
  t = t.replace(/(?:\r?\n){3,}/g, "\n\n");
  return t.trim();
}

/**
 * Remove the leading INSOMNIA ASCII-art banner / suite title card. Operates
 * line-wise and only drops recognisably-decorative lines so section banners that
 * carry real text (e.g. "PASSIVE PORT SCANNER") survive.
 */
function stripBanner(t: string): string {
  const lines = t.split(/\r?\n/);
  const out: string[] = [];
  for (const line of lines) {
    const s = line.trim();
    // Solid-block logo rows (the giant █ art and its full-width rules).
    if (/^█+$/.test(s)) continue;
    if (s.length > 0 && /^[█\s]+$/.test(s) && s.includes("█")) continue;
    // The suite title card + taglines.
    if (/Cybersecurity Suite v[\d.]+/i.test(s)) continue;
    if (/^INSOMNIA Cybersecurity Suite$/i.test(s)) continue;
    if (/^Platform:\s*\w+$/i.test(s)) continue;
    // Box-drawing rows that are ONLY the suite title card border (no inner text
    // beyond the suite name, already dropped above) — a pure corner/rule line.
    if (/^[╔╗╚╝═║╠╣╦╩╬]+$/.test(s)) continue;
    out.push(line);
  }
  return out.join("\n");
}

/** Full format: clean + detect findings + parse ports + build a summary line. */
export function formatToolOutput(raw: string): FormattedOutput {
  const text = cleanOutput(raw);
  const findings = parseFindings(raw);
  const ports = findings.length ? [] : parsePorts(raw);
  return { text, findings, ports, summary: summarize(text, findings, ports) };
}

/** Parse findings from a tool's JSON output (tolerant of nesting). */
export function parseFindings(raw: string): ParsedFinding[] {
  let list: unknown[] | null = null;
  try {
    // First JSON start — the EARLIEST of '{' or '['. (Using max() picked the
    // later bracket and sliced invalid JSON when the object came first, which is
    // the common `{"findings":[...]}` shape — so findings silently never parsed.)
    const a = raw.indexOf("{");
    const b = raw.indexOf("[");
    const s = a < 0 ? b : b < 0 ? a : Math.min(a, b);
    if (s < 0) return [];
    list = findList(JSON.parse(raw.slice(s)), 0);
  } catch {
    return [];
  }
  if (!Array.isArray(list)) return [];
  const out: ParsedFinding[] = [];
  for (const r of list) {
    if (!r || typeof r !== "object") continue;
    const f = r as Record<string, unknown>;
    // only treat as a finding if it has a severity/title-ish key
    if (!("severity" in f || "title" in f || "type" in f || "name" in f)) continue;
    const conf = f["confidence"];
    out.push({
      name: String(f["title"] ?? f["name"] ?? f["type"] ?? "finding"),
      severity: String(f["severity"] ?? "info"),
      url: String(f["url"] ?? f["endpoint"] ?? f["target"] ?? ""),
      cve: String(f["cve"] ?? ""),
      confidence: conf != null && !isNaN(Number(conf)) ? Number(conf) : undefined,
      description: f["description"] != null ? String(f["description"]) : f["detail"] != null ? String(f["detail"]) : undefined,
      evidence: f["evidence"] != null ? String(f["evidence"]) : f["proof"] != null ? String(f["proof"]) : undefined,
      module: f["module"] != null ? String(f["module"]) : undefined,
      cwe: f["cwe"] != null ? String(f["cwe"]) : undefined,
    });
  }
  return out;
}

/**
 * Parse a port-scan / network result (CLI text) into structured rows for a
 * table. Recognises the common "PORT STATE SERVICE [VERSION]" table and the
 * "<port>/<proto> open <service>" / "[+] 443/tcp open https" shapes the Insomnia
 * scanners emit. Best-effort: returns [] when nothing port-table-like is found.
 */
export function parsePorts(raw: string): ParsedPort[] {
  if (!raw) return [];
  const text = cleanOutput(raw);
  const rows: ParsedPort[] = [];
  const seen = new Set<string>();
  const push = (port: number, proto: string, state: string, service: string, version?: string) => {
    if (!port || port < 1 || port > 65535) return;
    const key = `${port}/${proto}`;
    if (seen.has(key)) return;
    seen.add(key);
    rows.push({ port, proto, state: state || "open", service: service || "", version: version || undefined });
  };
  for (const line of text.split("\n")) {
    const s = line.trim();
    if (!s) continue;
    // "80/tcp   open   http   Apache httpd 2.4.41"  (nmap-style)
    let m = s.match(/^\[?[-+*]?\]?\s*(\d{1,5})\/(tcp|udp)\s+(open|filtered|closed|open\|filtered)\s+(\S+)?\s*(.*)$/i);
    if (m) {
      push(parseInt(m[1], 10), m[2].toLowerCase(), m[3].toLowerCase().split("|")[0], m[4] ?? "", (m[5] ?? "").trim() || undefined);
      continue;
    }
    // "PORT   STATE  SERVICE" table rows: "443    open   https"
    m = s.match(/^(\d{1,5})\s+(open|filtered|closed)\s+([A-Za-z0-9._-]+)\s*(.*)$/i);
    if (m) {
      push(parseInt(m[1], 10), "tcp", m[2].toLowerCase(), m[3], (m[4] ?? "").trim() || undefined);
      continue;
    }
    // "[+] Open port: 8080 (http-proxy)"  /  "host:8080 open"
    m = s.match(/\bport[:\s]+(\d{1,5})\b.*?\bopen\b.*?\(([^)]+)\)/i);
    if (m) {
      push(parseInt(m[1], 10), "tcp", "open", m[2]);
      continue;
    }
  }
  return rows.sort((a, b) => a.port - b.port);
}

function findList(node: unknown, depth: number): unknown[] | null {
  if (depth > 6 || node == null) return null;
  if (Array.isArray(node)) {
    if (node.length && typeof node[0] === "object" && looksLikeFinding(node[0])) return node;
    for (const v of node) {
      const r = findList(v, depth + 1);
      if (r) return r;
    }
  } else if (typeof node === "object") {
    const m = node as Record<string, unknown>;
    for (const k of ["findings", "vulnerabilities", "issues", "results"]) {
      if (Array.isArray(m[k]) && (m[k] as unknown[]).length && looksLikeFinding((m[k] as unknown[])[0])) {
        return m[k] as unknown[];
      }
    }
    for (const v of Object.values(m)) {
      const r = findList(v, depth + 1);
      if (r) return r;
    }
  }
  return null;
}

function looksLikeFinding(o: unknown): boolean {
  if (!o || typeof o !== "object") return false;
  const m = o as Record<string, unknown>;
  return "severity" in m || "title" in m || "type" in m || "name" in m || "description" in m;
}

const SEV_RANK: Record<string, number> = {
  critical: 0, high: 1, medium: 2, moderate: 2, low: 3,
  info: 4, informational: 4, information: 4,
};

/** Severity-count summary, most-severe first: "2 critical, 3 high, 1 low". */
export function severitySummary(findings: ParsedFinding[]): string {
  const sev: Record<string, number> = {};
  for (const f of findings) {
    const k = f.severity.toLowerCase();
    sev[k] = (sev[k] ?? 0) + 1;
  }
  return Object.entries(sev)
    .sort((a, b) => (SEV_RANK[a[0]] ?? 9) - (SEV_RANK[b[0]] ?? 9))
    .map(([k, v]) => `${v} ${k}`)
    .join(", ");
}

/** Sort findings most-severe first so the table/issues list reads top-down. */
export function sortFindings(findings: ParsedFinding[]): ParsedFinding[] {
  return [...findings].sort(
    (a, b) => (SEV_RANK[a.severity.toLowerCase()] ?? 9) - (SEV_RANK[b.severity.toLowerCase()] ?? 9),
  );
}

function summarize(text: string, findings: ParsedFinding[], ports: ParsedPort[] = []): string {
  if (findings.length) {
    return `${findings.length} finding(s): ${severitySummary(findings)}`;
  }
  if (ports.length) {
    const open = ports.filter((p) => p.state === "open").length;
    return `${open} open port(s): ${ports.filter((p) => p.state === "open").slice(0, 8).map((p) => p.port).join(", ")}`;
  }
  // Prefer a human summary line the scanners print, in priority order:
  //   "Alive: 1/1 | Dead: 0 | Rate: 100%"   (bar-separated status)
  const bar = text.match(/^\s*([A-Z][A-Za-z]+:\s*[^\n|]+(?:\|[^\n]+)+)\s*$/m);
  if (bar) return bar[1].replace(/\s*\|\s*/g, "  |  ").trim();
  //   "[+] Total: 134 unique URLs"  /  "[+] Total: 0 ports found ..."
  const total = text.match(/^\s*\[\+\]\s*(Total:[^\n]+)/m);
  if (total) return total[1].trim();
  //   "SUBDOMAINS DISCOVERED: 3   OPEN PORTS: 5"  (UPPER label: N)
  const upper = text.match(/([A-Z][A-Z ]+:\s*\d+(?:\s{2,}[A-Z][A-Z -]+:\s*\d+)*)/);
  if (upper) return upper[1].replace(/\s{2,}/g, "  ");
  //   a "Section (6):" count line
  const section = text.match(/^\s*([A-Za-z][\w ]+\(\d+\)):/m);
  if (section) return section[1];
  const firstLine = text.split("\n").find((l) => l.trim().length > 0);
  return firstLine ? (firstLine.length > 80 ? firstLine.slice(0, 80) + "…" : firstLine) : "completed";
}
