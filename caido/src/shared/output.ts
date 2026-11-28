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
  /** A one-line summary for the status bar (best-effort). */
  summary: string;
}

export interface ParsedFinding {
  name: string;
  severity: string;
  url: string;
  cve: string;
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
  // 4) Harmless server startup noise (e.g. a compat-shim import warning on some
  //    container builds) that prepends to otherwise-clean output — not an error.
  t = t.replace(/^\[WARNING\][^\r\n]*module not available[^\r\n]*(?:\r?\n)/gm, "");
  // 5) Collapse 3+ blank lines to a single blank line.
  t = t.replace(/(?:\r?\n){3,}/g, "\n\n");
  return t.trim();
}

/** Full format: clean + detect findings + build a summary line. */
export function formatToolOutput(raw: string): FormattedOutput {
  const text = cleanOutput(raw);
  const findings = parseFindings(raw);
  return { text, findings, summary: summarize(text, findings) };
}

/** Parse findings from a tool's JSON output (tolerant of nesting). */
export function parseFindings(raw: string): ParsedFinding[] {
  let list: unknown[] | null = null;
  try {
    const s = Math.max(raw.indexOf("{"), raw.indexOf("["));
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
    out.push({
      name: String(f["title"] ?? f["name"] ?? f["type"] ?? "finding"),
      severity: String(f["severity"] ?? "info"),
      url: String(f["url"] ?? f["endpoint"] ?? f["target"] ?? ""),
      cve: String(f["cve"] ?? ""),
    });
  }
  return out;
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

function summarize(text: string, findings: ParsedFinding[]): string {
  if (findings.length) {
    const sev: Record<string, number> = {};
    for (const f of findings) sev[f.severity.toLowerCase()] = (sev[f.severity.toLowerCase()] ?? 0) + 1;
    const parts = Object.entries(sev).map(([k, v]) => `${v} ${k}`);
    return `${findings.length} finding(s): ${parts.join(", ")}`;
  }
  // Try to surface a scanner summary line (e.g. "SUBDOMAINS DISCOVERED: 3").
  const m = text.match(/([A-Z][A-Z ]+:\s*\d+(?:\s{2,}[A-Z][A-Z -]+:\s*\d+)*)/);
  if (m) return m[1].replace(/\s{2,}/g, "  ");
  const firstLine = text.split("\n").find((l) => l.trim().length > 0);
  return firstLine ? (firstLine.length > 80 ? firstLine.slice(0, 80) + "…" : firstLine) : "completed";
}
