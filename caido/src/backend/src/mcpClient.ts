/**
 * Minimal MCP (Model Context Protocol) client for the Caido backend runtime.
 *
 * Speaks JSON-RPC 2.0 over the MCP Streamable-HTTP transport (POST /mcp) used by
 * the Insomnia MCP server (mcp.insom.ai). Uses the `caido:http` fetch (the Caido
 * backend's outbound HTTP) — NOT routed through the Caido proxy — so it reaches
 * the external MCP server directly with an `Authorization: Bearer insom_…` header.
 *
 * Handles:
 *   - initialize handshake + protocol-version negotiation
 *   - the "notifications/initialized" notification
 *   - Mcp-Session-Id capture + replay
 *   - responses framed as application/json OR text/event-stream (SSE)
 *
 * Mirrors integrations/burp/.../McpClient.java so both plugins behave identically.
 */
import { fetch, Blob } from "caido:http";

export const CLIENT_PROTOCOL_VERSION = "2025-06-18";
const CLIENT_NAME = "insomnia-caido";
const CLIENT_VERSION = "1.0.0";

export interface ToolParam {
  name: string;
  type: string; // string|integer|number|boolean|array|object
  required: boolean;
  description: string;
  default?: unknown;
}

export interface ToolDef {
  name: string;
  description: string;
  params: ToolParam[];
}

export interface ToolCallResult {
  text: string;
  isError: boolean;
  raw: unknown;
}

export interface JobSnapshot {
  state: string; // running|completed|failed|timed_out|cancelled|unknown
  /** Human progress line (derived from the structured progress object). */
  progress?: string;
  /** 0..100 when the server reports a percentage, else undefined (indeterminate). */
  percent?: number;
  /** Current phase label, e.g. "Validating targets...". */
  phase?: string;
  /** Findings discovered so far (live). */
  findingsCount?: number;
  /** Open ports found so far (portscan/network live). */
  openPorts?: number;
  /** Last live-output activity line. */
  lastActivity?: string;
  /** Live per-severity finding counts so far, e.g. {HIGH:3, MEDIUM:1}. */
  severities?: Record<string, number>;
  /** True when the server detected an error storm (traceback/import error). */
  errorDetected?: boolean;
  elapsedS?: number;
  result?: string;
  error?: string;
}

export class McpError extends Error {}

/** Accept bare host, host/mcp, or full URL; always end with an /mcp endpoint. */
export function normalizeEndpoint(raw: string | undefined): string {
  let s = (raw ?? "").trim();
  if (s === "") return "https://mcp.insom.ai/mcp";
  if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://" + s;
  while (s.endsWith("/")) s = s.slice(0, -1);
  if (!s.endsWith("/mcp")) s = s + "/mcp";
  return s;
}

export class McpClient {
  private endpoint: string;
  private apiKey: string;
  private sessionId: string | null = null;
  private negotiatedProtocol = CLIENT_PROTOCOL_VERSION;
  private initialized = false;
  private idSeq = 1;

  constructor(endpoint: string, apiKey: string) {
    this.endpoint = normalizeEndpoint(endpoint);
    this.apiKey = (apiKey ?? "").trim();
  }

  configure(endpoint: string, apiKey: string): void {
    const ne = normalizeEndpoint(endpoint);
    const nk = (apiKey ?? "").trim();
    if (ne !== this.endpoint || nk !== this.apiKey) {
      this.endpoint = ne;
      this.apiKey = nk;
      this.initialized = false;
      this.sessionId = null;
    }
  }

  getEndpoint(): string {
    return this.endpoint;
  }
  getProtocol(): string {
    return this.negotiatedProtocol;
  }

  // ---------------------------------------------------------------- handshake

  async ensureInitialized(): Promise<void> {
    if (this.initialized) return;
    const params = {
      protocolVersion: CLIENT_PROTOCOL_VERSION,
      capabilities: { roots: { listChanged: false } },
      clientInfo: { name: CLIENT_NAME, version: CLIENT_VERSION },
    };
    const init = await this.rpc("initialize", params);
    if (init && typeof init === "object") {
      const pv = (init as Record<string, unknown>)["protocolVersion"];
      if (pv != null) this.negotiatedProtocol = String(pv);
    }
    // Required "initialized" notification (no response expected).
    try {
      await this.notify("notifications/initialized", {});
    } catch {
      /* best-effort */
    }
    this.initialized = true;
  }

  // ---------------------------------------------------------------- tool APIs

  async listTools(): Promise<ToolDef[]> {
    await this.ensureInitialized();
    const out: ToolDef[] = [];
    let cursor: string | null = null;
    let guard = 0;
    do {
      const params = cursor == null ? {} : { cursor };
      const res = (await this.rpc("tools/list", params)) as Record<string, unknown>;
      cursor = null;
      if (res && typeof res === "object") {
        const tools = res["tools"];
        if (Array.isArray(tools)) {
          for (const t of tools) out.push(toToolDef(t as Record<string, unknown>));
        }
        const nc = res["nextCursor"];
        if (nc != null && String(nc) !== "") cursor = String(nc);
      }
    } while (cursor != null && ++guard < 50);
    out.sort((a, b) => a.name.localeCompare(b.name));
    return out;
  }

  async callTool(name: string, args: Record<string, unknown>): Promise<ToolCallResult> {
    await this.ensureInitialized();
    const result = await this.rpc("tools/call", { name, arguments: args ?? {} });
    return flattenToolResult(result);
  }

  // ---------------------------------------------------------------- jobs

  /** Detect a job_... id in a tool's text output (backgrounded tools return one). */
  static detectJobId(text: string | undefined): string | null {
    if (!text) return null;
    const m = /job_[0-9a-fA-F]{6,}/.exec(text);
    return m ? m[0] : null;
  }

  /** One poll: insomnia_job_result(job_id) -> parsed snapshot. */
  async pollJob(jobId: string): Promise<JobSnapshot> {
    const r = await this.callTool("insomnia_job_result", { job_id: jobId });
    let parsed: unknown;
    try {
      const s = r.text.indexOf("{");
      parsed = JSON.parse(r.text.slice(s >= 0 ? s : 0));
    } catch {
      return { state: "completed", result: r.text };
    }
    if (!parsed || typeof parsed !== "object") {
      return { state: "completed", result: r.text };
    }
    const m = parsed as Record<string, unknown>;
    const num = (v: unknown): number | undefined =>
      v != null && !isNaN(Number(v)) ? Number(v) : undefined;

    const snap: JobSnapshot = {
      state: m["state"] == null ? "unknown" : String(m["state"]),
      elapsedS: num(m["elapsed_s"]),
      result: m["result"] == null ? undefined : String(m["result"]),
      error: m["error"] == null ? undefined : String(m["error"]),
    };

    // `progress` is a STRUCTURED OBJECT on the live server:
    //   { phase, last_activity, findings_count, open_ports, percent, severities }
    // (older/local builds may send a plain string). Handle both; never
    // String()-ify the object (that renders "[object Object]").
    const prog = m["progress"];
    if (prog && typeof prog === "object") {
      const p = prog as Record<string, unknown>;
      snap.phase = p["phase"] == null ? undefined : String(p["phase"]);
      snap.percent = num(p["percent"]);
      snap.findingsCount = num(p["findings_count"]);
      snap.openPorts = num(p["open_ports"]);
      snap.lastActivity = p["last_activity"] == null ? undefined : String(p["last_activity"]);
      snap.errorDetected = p["error_detected"] === true;
      // Live per-severity counts (CRITICAL/HIGH/MEDIUM/LOW/INFO -> count).
      const sev = p["severities"];
      if (sev && typeof sev === "object") {
        const out: Record<string, number> = {};
        for (const [k, v] of Object.entries(sev as Record<string, unknown>)) {
          const n = num(v);
          if (n != null && n > 0) out[k.toUpperCase()] = n;
        }
        if (Object.keys(out).length) snap.severities = out;
      }
      snap.progress = buildProgressLine(snap);
    } else if (typeof prog === "string" && prog.length > 0) {
      snap.progress = prog;
    }

    // `tail` is the live output array; its last non-empty line is a good
    // fallback activity indicator when there's no structured phase.
    if (!snap.lastActivity && Array.isArray(m["tail"])) {
      for (let i = (m["tail"] as unknown[]).length - 1; i >= 0; i--) {
        const l = String((m["tail"] as unknown[])[i] ?? "").trim();
        if (l && !/^[█\s]+$/.test(l) && !/^[╔╗╚╝═║]+$/.test(l)) {
          snap.lastActivity = l;
          if (!snap.progress) snap.progress = l;
          break;
        }
      }
    }
    return snap;
  }

  // ---------------------------------------------------------------- transport

  private async rpc(method: string, params: unknown): Promise<unknown> {
    const id = this.idSeq++;
    const body = JSON.stringify({ jsonrpc: "2.0", id, method, params });
    const resp = await this.post(body);
    this.captureSession(resp);

    const sc = resp.status;
    const raw = await resp.text();
    if (sc === 401 || sc === 403) {
      throw new McpError(`Auth failed (HTTP ${sc}). Check the API key / Bearer token.`);
    }
    if (sc >= 400) {
      throw new McpError(`HTTP ${sc} from ${this.endpoint}: ${firstLine(raw)}`);
    }
    const parsed = extractJsonRpc(resp.headers.get("content-type") ?? "", raw);
    if (!parsed || typeof parsed !== "object") {
      throw new McpError(`Malformed response (no JSON-RPC object): ${firstLine(raw)}`);
    }
    const m = parsed as Record<string, unknown>;
    const err = m["error"];
    if (err && typeof err === "object") {
      const e = err as Record<string, unknown>;
      throw new McpError(`MCP error ${e["code"]}: ${e["message"]}`);
    }
    return m["result"];
  }

  private async notify(method: string, params: unknown): Promise<void> {
    const body = JSON.stringify({ jsonrpc: "2.0", method, params });
    const resp = await this.post(body);
    this.captureSession(resp);
  }

  private async post(body: string) {
    const headers: Record<string, string> = {
      "Content-Type": "application/json",
      // Streamable HTTP requires the client to accept BOTH framings:
      Accept: "application/json, text/event-stream",
      "MCP-Protocol-Version": this.negotiatedProtocol,
      "User-Agent": `${CLIENT_NAME}/${CLIENT_VERSION}`,
    };
    if (this.apiKey) headers["Authorization"] = "Bearer " + this.apiKey;
    if (this.sessionId) headers["Mcp-Session-Id"] = this.sessionId;
    // caido:http `body` must be a Blob (not a raw string).
    return fetch(this.endpoint, {
      method: "POST",
      headers,
      body: new Blob([body], { type: "application/json" }),
    });
  }

  private captureSession(resp: { headers: { get(n: string): string | null } }): void {
    const sid = resp.headers.get("Mcp-Session-Id");
    if (sid) this.sessionId = sid;
  }
}

// -------------------------------------------------------------- JSON helpers

function extractJsonRpc(contentType: string, raw: string): unknown {
  const ct = contentType.toLowerCase();
  if (ct.includes("text/event-stream") || (raw.includes("event:") && raw.includes("data:"))) {
    let last: unknown = null;
    for (const line of raw.split("\n")) {
      const t = line.trim();
      if (t.startsWith("data:")) {
        const d = t.slice(5).trim();
        if (d === "" || d === "[DONE]") continue;
        try {
          const o = JSON.parse(d);
          if (o && typeof o === "object" && ("result" in o || "error" in o)) last = o;
          else if (last == null) last = o;
        } catch {
          /* skip non-JSON data lines */
        }
      }
    }
    if (last == null) throw new McpError("Empty SSE stream from server.");
    return last;
  }
  if (raw.trim() === "") throw new McpError("Empty response body from server.");
  return JSON.parse(raw);
}

function toToolDef(m: Record<string, unknown>): ToolDef {
  const name = String(m["name"] ?? "");
  const description = String(m["description"] ?? "");
  const schema = (m["inputSchema"] as Record<string, unknown>) ?? {};
  const required: string[] = Array.isArray(schema["required"])
    ? (schema["required"] as unknown[]).map(String)
    : [];
  const props = (schema["properties"] as Record<string, unknown>) ?? {};
  const params: ToolParam[] = [];
  for (const [pName, pSchemaRaw] of Object.entries(props)) {
    const pSchema = (pSchemaRaw as Record<string, unknown>) ?? {};
    params.push({
      name: pName,
      type: resolveType(pSchema),
      required: required.includes(pName),
      description: String(pSchema["description"] ?? ""),
      default: pSchema["default"],
    });
  }
  params.sort((a, b) => (a.required !== b.required ? (a.required ? -1 : 1) : a.name.localeCompare(b.name)));
  return { name, description, params };
}

/** Resolve a JSON-schema fragment to a simple type, unwrapping anyOf/null. */
function resolveType(schema: Record<string, unknown>): string {
  const t = schema["type"];
  if (typeof t === "string") return t;
  const anyOf = (schema["anyOf"] ?? schema["oneOf"]) as unknown;
  if (Array.isArray(anyOf)) {
    for (const o of anyOf) {
      if (o && typeof o === "object") {
        const ot = (o as Record<string, unknown>)["type"];
        if (typeof ot === "string" && ot !== "null") return ot;
      }
    }
  }
  return "string";
}

function flattenToolResult(result: unknown): ToolCallResult {
  if (result == null) return { text: "(no result)", isError: false, raw: null };
  if (typeof result !== "object") return { text: String(result), isError: false, raw: result };
  const m = result as Record<string, unknown>;
  const isError = m["isError"] === true;
  let text = "";
  const content = m["content"];
  if (Array.isArray(content)) {
    for (const c of content) {
      if (!c || typeof c !== "object") {
        text += String(c);
        continue;
      }
      const cm = c as Record<string, unknown>;
      const type = cm["type"];
      if (type === "text") text += String(cm["text"] ?? "");
      else if (type === "resource") {
        const res = cm["resource"] as Record<string, unknown> | undefined;
        if (res) text += res["text"] != null ? String(res["text"]) : `[resource: ${String(res["uri"])}]`;
      } else if (type != null) text += `[${String(type)} content]`;
      text += "\n";
    }
  }
  if (text === "") {
    const structured = m["structuredContent"];
    if (structured != null) text = JSON.stringify(structured);
  }
  if (text === "") text = JSON.stringify(m);
  return { text: text.trim(), isError, raw: result };
}

/** Compose a readable one-line progress string from a structured snapshot. */
function buildProgressLine(s: JobSnapshot): string {
  const parts: string[] = [];
  if (s.errorDetected) parts.push("⚠ error detected");
  if (s.phase) parts.push(s.phase);
  if (s.percent != null) parts.push(`${Math.round(s.percent)}%`);
  if (s.findingsCount != null && s.findingsCount > 0) parts.push(`${s.findingsCount} findings`);
  if (s.openPorts != null && s.openPorts > 0) parts.push(`${s.openPorts} open ports`);
  return parts.join("  ·  ");
}

function firstLine(s: string): string {
  const t = (s ?? "").trim();
  const nl = t.indexOf("\n");
  const line = nl >= 0 ? t.slice(0, nl) : t;
  return line.length > 300 ? line.slice(0, 300) + "…" : line;
}
