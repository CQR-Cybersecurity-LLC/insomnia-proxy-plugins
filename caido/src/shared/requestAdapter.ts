/**
 * Turns a captured Caido request into a best-effort set of arguments for an
 * Insomnia MCP tool, target-shape aware (host/IP for network tools, full URL for
 * web tools, origin for scan). Mirror of integrations/burp/.../RequestAdapter.java.
 */
import { shapeFor, type TargetShape } from "./catalog";
import type { ToolDef } from "../backend/src/mcpClient";

export interface ExtractedRequest {
  url: string;
  host: string;
  port: number;
  isTls: boolean;
  method: string;
  path: string;
  query: string;
  headersBlock: string; // "K: V\nK2: V2"
  body: string;
  firstParam: string;
}

/** Build the URL from Caido request-meta fields (host/port/path/query/isTls). */
export function buildUrl(
  host: string,
  port: number,
  path: string,
  query: string,
  isTls: boolean,
): string {
  const scheme = isTls ? "https" : "http";
  const defaultPort = (isTls && port === 443) || (!isTls && port === 80) || !port;
  const auth = host + (defaultPort ? "" : ":" + port);
  const q = query ? (query.startsWith("?") ? query : "?" + query) : "";
  const p = path || "/";
  return `${scheme}://${auth}${p}${q}`;
}

/**
 * Parse a raw HTTP request string (Caido RequestFull/Draft.raw) into fields.
 * Falls back to the provided meta when raw is unavailable (RequestRow -> meta).
 */
export function extractFromRaw(
  raw: string | undefined,
  meta: { host: string; port: number; path: string; query: string; isTls: boolean },
): ExtractedRequest {
  const e: ExtractedRequest = {
    url: buildUrl(meta.host, meta.port, meta.path, meta.query, meta.isTls),
    host: meta.host,
    port: meta.port,
    isTls: meta.isTls,
    method: "GET",
    path: meta.path,
    query: meta.query,
    headersBlock: "",
    body: "",
    firstParam: "",
  };
  if (raw && raw.length > 0) {
    // Split head/body on the first blank line.
    const sep = raw.indexOf("\r\n\r\n") >= 0 ? "\r\n\r\n" : "\n\n";
    const idx = raw.indexOf(sep);
    const head = idx >= 0 ? raw.slice(0, idx) : raw;
    const body = idx >= 0 ? raw.slice(idx + sep.length) : "";
    const lines = head.split(/\r?\n/);
    if (lines.length > 0) {
      const parts = lines[0].split(" ");
      if (parts.length >= 1 && parts[0]) e.method = parts[0];
    }
    const hdr: string[] = [];
    for (let i = 1; i < lines.length; i++) {
      const line = lines[i];
      if (!line) continue;
      const c = line.indexOf(":");
      if (c > 0) hdr.push(line.slice(0, c).trim() + ": " + line.slice(c + 1).trim());
    }
    e.headersBlock = hdr.join("\n");
    e.body = body;
  }
  e.firstParam = firstParamName(e.url, e.body);
  return e;
}

function firstParamName(url: string, body: string): string {
  try {
    const q = url.indexOf("?");
    if (q >= 0 && q + 1 < url.length) {
      const first = url.slice(q + 1).split("&", 1)[0];
      const eq = first.indexOf("=");
      if (eq > 0) return first.slice(0, eq);
    }
  } catch {
    /* ignore */
  }
  try {
    if (body && body.includes("=") && !body.trim().startsWith("{")) {
      const first = body.split("&", 1)[0];
      const eq = first.indexOf("=");
      if (eq > 0) return first.slice(0, eq);
    }
  } catch {
    /* ignore */
  }
  return "";
}

function hostValue(e: ExtractedRequest): string {
  if (e.host) return e.host;
  const s = e.url.replace(/^[a-zA-Z]+:\/\//, "");
  const slash = s.indexOf("/");
  const h = slash >= 0 ? s.slice(0, slash) : s;
  const colon = h.indexOf(":");
  return colon >= 0 ? h.slice(0, colon) : h;
}

function originValue(e: ExtractedRequest): string {
  const host = hostValue(e);
  if (!host) return e.url;
  const scheme = e.isTls ? "https" : "http";
  const defaultPort = (e.isTls && e.port === 443) || (!e.isTls && e.port === 80) || !e.port;
  return scheme + "://" + host + (defaultPort ? "" : ":" + e.port);
}

function chooseTarget(shape: TargetShape, e: ExtractedRequest): string {
  switch (shape) {
    case "HOST":
      return hostValue(e);
    case "ORIGIN":
      return originValue(e);
    default:
      return e.url || hostValue(e);
  }
}

/** Build the arguments map for a tool from the extracted request (only declared params). */
export function buildArgs(tool: ToolDef, e: ExtractedRequest): Record<string, unknown> {
  const args: Record<string, unknown> = {};
  if (!tool) return args;
  const shape = shapeFor(tool.name);
  for (const p of tool.params) {
    const n = p.name.toLowerCase();
    switch (n) {
      case "target":
      case "url":
      case "t":
        args[p.name] = chooseTarget(shape, e);
        break;
      case "host":
      case "ip":
        args[p.name] = hostValue(e);
        break;
      case "port":
        if (e.port > 0) args[p.name] = e.port;
        break;
      case "ports":
        if (e.port > 0) args[p.name] = String(e.port);
        break;
      case "method":
        args[p.name] = e.method;
        break;
      case "headers":
        if (e.headersBlock) args[p.name] = e.headersBlock;
        break;
      case "body":
      case "data":
      case "d":
        if (e.body) args[p.name] = e.body;
        break;
      case "param":
        if (e.firstParam) args[p.name] = e.firstParam;
        break;
      default:
        break;
    }
  }
  return args;
}
