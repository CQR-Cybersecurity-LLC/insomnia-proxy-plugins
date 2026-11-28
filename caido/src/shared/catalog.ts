/**
 * Shared, UI-agnostic catalog grouping the Insomnia MCP tools into categories
 * for the "Send to Insomnia" menu, and recording the target shape each category
 * wants when a captured request is mapped onto a tool's `target` parameter.
 *
 * Mirror of integrations/burp/.../ToolCatalog.java so both plugins categorize
 * tools and pick targets identically.
 *
 *   HOST   - bare host/IP (no scheme/path): network/recon tools
 *   ORIGIN - scheme+host(+port), no path: scan/cve style tools
 *   URL    - full URL: web attack + replay tools
 */
export type TargetShape = "HOST" | "ORIGIN" | "URL";

export interface CatalogEntry {
  tool: string;
  shape: TargetShape;
}

export interface Category {
  label: string;
  entries: CatalogEntry[];
}

const h = (tool: string): CatalogEntry => ({ tool, shape: "HOST" });
const o = (tool: string): CatalogEntry => ({ tool, shape: "ORIGIN" });
const u = (tool: string): CatalogEntry => ({ tool, shape: "URL" });

export const CATEGORIES: Category[] = [
  {
    label: "Recon / Network  (host · IP · domain)",
    entries: [
      h("insomnia_alive"),
      h("insomnia_portscan"),
      h("insomnia_network"),
      h("insomnia_subdomain"),
      h("insomnia_dns"),
      h("insomnia_enum"),
      h("insomnia_surface"),
      h("insomnia_osint"),
      h("insomnia_hosting"),
    ],
  },
  {
    label: "Scan  (quick · full · 1day)",
    entries: [o("insomnia_scan"), o("insomnia_oneday"), o("insomnia_cve"), u("insomnia_passive")],
  },
  {
    label: "Web attacks  (URL)",
    entries: [
      u("insomnia_sqli"),
      u("insomnia_nosqli"),
      u("insomnia_webexploit"),
      u("insomnia_graphql"),
      u("insomnia_api"),
      u("insomnia_csrf"),
      u("insomnia_jwt"),
      u("insomnia_apikey"),
      u("insomnia_cms"),
    ],
  },
  {
    label: "Replay / Request",
    entries: [u("insomnia_request"), u("insomnia_http")],
  },
];

/** Flat list of every curated tool name. */
export function allCuratedTools(): string[] {
  return CATEGORIES.flatMap((c) => c.entries.map((e) => e.tool));
}

/** Default target shape for a tool (URL if not curated). */
export function shapeFor(tool: string): TargetShape {
  for (const c of CATEGORIES) {
    for (const e of c.entries) if (e.tool === tool) return e.shape;
  }
  return "URL";
}

/** "insomnia_portscan" -> "portscan". */
export function friendlyShort(tool: string): string {
  return tool.startsWith("insomnia_") ? tool.slice("insomnia_".length) : tool;
}

/** "insomnia_portscan" -> "portscan  (insomnia_portscan)". */
export function friendlyLabel(tool: string): string {
  return friendlyShort(tool).replace(/_/g, " ") + "  (" + tool + ")";
}
