/**
 * Insomnia (MCP) — Caido backend plugin.
 *
 * Exposes MCP operations to the frontend via `sdk.backend.*`:
 *   - getSettings / saveSettings   (persisted in the KV store)
 *   - connect                      (handshake + tools/list)
 *   - runTool                      (tools/call)
 *   - pollJob                      (insomnia_job_result for long/backgrounded tools)
 *
 * All outbound HTTP to the Insomnia MCP server happens here (the backend runtime),
 * via `caido:http` fetch — the frontend never calls the MCP directly.
 */
import type { SDK, DefineAPI } from "caido:plugin";
import { McpClient, normalizeEndpoint, type ToolDef, type ToolCallResult, type JobSnapshot } from "./mcpClient";

const KV_ENDPOINT = "insomnia.endpoint";
const KV_APIKEY = "insomnia.apikey";
const DEFAULT_ENDPOINT = "https://mcp.insom.ai/mcp";

// One client per backend instance; reconfigured when settings change.
let client: McpClient | null = null;

async function loadSettings(sdk: SDK): Promise<{ endpoint: string; apiKey: string }> {
  const endpoint = (await sdk.kv.get(KV_ENDPOINT)) as string | undefined;
  const apiKey = (await sdk.kv.get(KV_APIKEY)) as string | undefined;
  return {
    endpoint: endpoint && endpoint.length > 0 ? endpoint : DEFAULT_ENDPOINT,
    apiKey: apiKey ?? "",
  };
}

async function getClient(sdk: SDK): Promise<McpClient> {
  const s = await loadSettings(sdk);
  if (client == null) {
    client = new McpClient(s.endpoint, s.apiKey);
  } else {
    client.configure(s.endpoint, s.apiKey);
  }
  return client;
}

// -------------------------------------------------------------- API functions

async function getSettings(sdk: SDK): Promise<{ endpoint: string; apiKey: string }> {
  return loadSettings(sdk);
}

async function saveSettings(
  sdk: SDK,
  endpoint: string,
  apiKey: string,
): Promise<{ ok: true; endpoint: string }> {
  const ep = normalizeEndpoint(endpoint);
  await sdk.kv.set(KV_ENDPOINT, ep);
  await sdk.kv.set(KV_APIKEY, (apiKey ?? "").trim());
  if (client == null) client = new McpClient(ep, apiKey);
  else client.configure(ep, apiKey);
  return { ok: true, endpoint: ep };
}

async function connect(
  sdk: SDK,
): Promise<{ ok: boolean; tools?: ToolDef[]; protocol?: string; error?: string }> {
  try {
    const c = await getClient(sdk);
    await c.ensureInitialized();
    const tools = await c.listTools();
    return { ok: true, tools, protocol: c.getProtocol() };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? e.message : String(e) };
  }
}

async function runTool(
  sdk: SDK,
  name: string,
  args: Record<string, unknown>,
): Promise<{ ok: boolean; result?: ToolCallResult; jobId?: string | null; error?: string }> {
  try {
    const c = await getClient(sdk);
    const result = await c.callTool(name, args);
    const jobId = McpClient.detectJobId(result.text);
    return { ok: true, result, jobId };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? e.message : String(e) };
  }
}

async function pollJob(
  sdk: SDK,
  jobId: string,
): Promise<{ ok: boolean; snapshot?: JobSnapshot; error?: string }> {
  try {
    const c = await getClient(sdk);
    const snapshot = await c.pollJob(jobId);
    return { ok: true, snapshot };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? e.message : String(e) };
  }
}

/** Fetch the account's MCP credit balance / tier via insomnia_billing. */
async function getBalance(sdk: SDK): Promise<{
  ok: boolean;
  tier?: string;
  creditsRemaining?: number;
  creditsUsed?: number;
  callsToday?: number;
  billingEnabled?: boolean;
  error?: string;
}> {
  try {
    const c = await getClient(sdk);
    const r = await c.callTool("insomnia_billing", { action: "status" });
    let data: Record<string, unknown> = {};
    try {
      const s = r.text.indexOf("{");
      data = JSON.parse(r.text.slice(s >= 0 ? s : 0)) as Record<string, unknown>;
    } catch {
      return { ok: false, error: "could not parse billing response" };
    }
    const acct = (data["account"] as Record<string, unknown>) ?? {};
    return {
      ok: true,
      tier: acct["tier"] != null ? String(acct["tier"]) : undefined,
      creditsRemaining: acct["credits_remaining"] != null ? Number(acct["credits_remaining"]) : undefined,
      creditsUsed: acct["credits_used"] != null ? Number(acct["credits_used"]) : undefined,
      callsToday: acct["calls_today"] != null ? Number(acct["calls_today"]) : undefined,
      billingEnabled: Boolean(data["billing_enabled"]),
    };
  } catch (e) {
    return { ok: false, error: e instanceof Error ? e.message : String(e) };
  }
}

export type API = DefineAPI<{
  getSettings: typeof getSettings;
  saveSettings: typeof saveSettings;
  connect: typeof connect;
  runTool: typeof runTool;
  pollJob: typeof pollJob;
  getBalance: typeof getBalance;
}>;

export function init(sdk: SDK<API>): void {
  sdk.api.register("getSettings", getSettings);
  sdk.api.register("saveSettings", saveSettings);
  sdk.api.register("connect", connect);
  sdk.api.register("runTool", runTool);
  sdk.api.register("pollJob", pollJob);
  sdk.api.register("getBalance", getBalance);
  sdk.console.log("[insomnia] MCP backend plugin initialized.");
}
