package ai.insomnia.burp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal, dependency-free MCP (Model Context Protocol) client speaking
 * JSON-RPC 2.0 over the Streamable-HTTP transport (POST /mcp) used by the
 * Insomnia MCP server (mcp.insom.ai).
 *
 * Handles:
 *   - initialize handshake + protocol-version negotiation
 *   - the "notifications/initialized" notification
 *   - Mcp-Session-Id capture + replay
 *   - Authorization: Bearer &lt;apiKey&gt;
 *   - responses framed either as application/json OR text/event-stream (SSE)
 *
 * Uses only the JDK (java.net.http + the hand-rolled {@link Json} parser) so the
 * compiled extension is a single self-contained jar with no runtime deps beyond
 * the Montoya API that Burp already provides.
 */
public final class McpClient {

    /** Protocol version we advertise; the server echoes back what it supports. */
    public static final String CLIENT_PROTOCOL_VERSION = "2025-06-18";

    private final HttpClient http;
    private final AtomicInteger idSeq = new AtomicInteger(1);

    private volatile String endpoint;      // full URL incl. /mcp
    private volatile String apiKey;        // insom_... bearer token (may be empty)
    private volatile String sessionId;     // Mcp-Session-Id, set after initialize
    private volatile String negotiatedProtocol = CLIENT_PROTOCOL_VERSION;
    private volatile boolean initialized = false;
    private volatile Duration timeout = Duration.ofSeconds(600);

    public interface Logger { void log(String msg); }
    private final Logger logger;

    public McpClient(String endpoint, String apiKey, Logger logger) {
        this.endpoint = normalizeEndpoint(endpoint);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.logger = logger == null ? (m -> {}) : logger;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .version(HttpClient.Version.HTTP_1_1) // avoid h2 keep-alive stalls behind CF
                .build();
    }

    /** Accept bare host, host/mcp, or full URL; always end up with an /mcp endpoint. */
    public static String normalizeEndpoint(String raw) {
        String s = (raw == null ? "" : raw.trim());
        if (s.isEmpty()) return "https://mcp.insom.ai/mcp";
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "https://" + s;
        }
        // strip trailing slash
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.endsWith("/mcp")) {
            s = s + "/mcp";
        }
        return s;
    }

    public synchronized void configure(String endpoint, String apiKey) {
        String ne = normalizeEndpoint(endpoint);
        String nk = apiKey == null ? "" : apiKey.trim();
        if (!ne.equals(this.endpoint) || !nk.equals(this.apiKey)) {
            this.endpoint = ne;
            this.apiKey = nk;
            // credentials/endpoint changed -> force a fresh handshake
            this.initialized = false;
            this.sessionId = null;
        }
    }

    public String endpoint() { return endpoint; }
    public boolean isInitialized() { return initialized; }
    public String sessionId() { return sessionId; }
    public String negotiatedProtocol() { return negotiatedProtocol; }
    public void setTimeout(Duration t) { if (t != null) this.timeout = t; }

    // ---------------------------------------------------------------- handshake

    /** Perform (or re-perform) the MCP initialize handshake. Idempotent-ish. */
    public synchronized void ensureInitialized() throws McpException {
        if (initialized) return;
        Map<String, Object> clientInfo = Json.obj(
                "name", "insomnia-burp",
                "version", InsomniaBurpExtension.VERSION);
        Map<String, Object> params = Json.obj(
                "protocolVersion", CLIENT_PROTOCOL_VERSION,
                "capabilities", Json.obj("roots", Json.obj("listChanged", false)),
                "clientInfo", clientInfo);

        JsonRpcResult init = rpc("initialize", params, /*expectResult=*/true);
        Object result = init.result;
        if (result instanceof Map) {
            Object pv = ((Map<?, ?>) result).get("protocolVersion");
            if (pv != null) negotiatedProtocol = String.valueOf(pv);
        }
        // Fire the required "initialized" notification (no response expected).
        try {
            sendNotification("notifications/initialized", Json.obj());
        } catch (Exception e) {
            logger.log("[insomnia] initialized-notification warning: " + e.getMessage());
        }
        initialized = true;
        logger.log("[insomnia] MCP session ready (protocol " + negotiatedProtocol
                + (sessionId != null ? ", session " + shorten(sessionId) : "") + ")");
    }

    // ---------------------------------------------------------------- tool APIs

    /** tools/list -> list of ToolDef. */
    public List<ToolDef> listTools() throws McpException {
        ensureInitialized();
        List<ToolDef> out = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            Map<String, Object> params = cursor == null ? Json.obj() : Json.obj("cursor", cursor);
            JsonRpcResult r = rpc("tools/list", params, true);
            Object res = r.result;
            cursor = null;
            if (res instanceof Map) {
                Object tools = ((Map<?, ?>) res).get("tools");
                if (tools instanceof List) {
                    for (Object t : (List<?>) tools) {
                        if (t instanceof Map) out.add(ToolDef.from((Map<?, ?>) t));
                    }
                }
                Object nc = ((Map<?, ?>) res).get("nextCursor");
                if (nc != null && !String.valueOf(nc).isEmpty()) cursor = String.valueOf(nc);
            }
        } while (cursor != null && ++guard < 50);
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /** tools/call -> flattened text of the content blocks (+isError flag). */
    public ToolCallResult callTool(String name, Map<String, Object> arguments) throws McpException {
        ensureInitialized();
        Map<String, Object> params = Json.obj(
                "name", name,
                "arguments", arguments == null ? Json.obj() : arguments);
        JsonRpcResult r = rpc("tools/call", params, true);
        return ToolCallResult.from(r.result);
    }

    // ---------------------------------------------------------------- jobs

    /** A single poll of insomnia_job_result, parsed into state/progress/result. */
    public static final class JobSnapshot {
        public final String state;        // running|completed|failed|timed_out|cancelled|unknown
        public final String progress;     // composed one-line progress text, may be null/empty
        public final Double elapsedS;     // seconds running, may be null
        public final String result;       // full tool output once terminal, else null
        public final String error;        // error text if failed
        // Structured progress fields (live server returns progress as an object):
        public final String phase;        // e.g. "Validating targets..."
        public final Double percent;      // 0..100 when known, else null (indeterminate)
        public final Integer findingsCount;
        public final Integer openPorts;
        public final String lastActivity; // last live-output line
        public final java.util.Map<String, Integer> severities; // {CRITICAL:..} live counts
        public final Boolean errorDetected; // scanner error storm (traceback/import)
        public JobSnapshot(String state, String progress, Double elapsedS, String result, String error) {
            this(state, progress, elapsedS, result, error, null, null, null, null, null, null, null);
        }
        public JobSnapshot(String state, String progress, Double elapsedS, String result, String error,
                           String phase, Double percent, Integer findingsCount, Integer openPorts,
                           String lastActivity) {
            this(state, progress, elapsedS, result, error, phase, percent, findingsCount, openPorts,
                    lastActivity, null, null);
        }
        public JobSnapshot(String state, String progress, Double elapsedS, String result, String error,
                           String phase, Double percent, Integer findingsCount, Integer openPorts,
                           String lastActivity, java.util.Map<String, Integer> severities,
                           Boolean errorDetected) {
            this.state = state; this.progress = progress; this.elapsedS = elapsedS;
            this.result = result; this.error = error;
            this.phase = phase; this.percent = percent; this.findingsCount = findingsCount;
            this.openPorts = openPorts; this.lastActivity = lastActivity;
            this.severities = severities; this.errorDetected = errorDetected;
        }
        public boolean isTerminal() {
            return state != null && (state.equals("completed") || state.equals("failed")
                    || state.equals("timed_out") || state.equals("cancelled"));
        }
        public boolean isRunning() { return "running".equals(state); }
    }

    /**
     * Detect a {@code job_...} id in a tool's text output (backgrounded tools
     * return one immediately). Returns null if the output is a direct result.
     */
    public static String detectJobId(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("job_[0-9a-fA-F]{6,}").matcher(text);
        return m.find() ? m.group() : null;
    }

    /** One poll: call insomnia_job_result(job_id) and parse the snapshot. */
    public JobSnapshot pollJob(String jobId) throws McpException {
        ToolCallResult r = callTool("insomnia_job_result", Json.obj("job_id", jobId));
        Object parsed;
        try {
            int s = r.text == null ? -1 : Math.max(r.text.indexOf('{'), 0);
            parsed = Json.parse(r.text.substring(Math.max(0, s)));
        } catch (Exception e) {
            // Couldn't parse -> treat the raw text as a completed result.
            return new JobSnapshot("completed", null, null, r.text, null);
        }
        if (!(parsed instanceof Map)) {
            return new JobSnapshot("completed", null, null, r.text, null);
        }
        Map<?, ?> m = (Map<?, ?>) parsed;
        String state = m.get("state") == null ? "unknown" : String.valueOf(m.get("state"));
        Double elapsed = toDouble(m.get("elapsed_s"));
        String result = m.get("result") == null ? null : String.valueOf(m.get("result"));
        String error = m.get("error") == null ? null : String.valueOf(m.get("error"));

        // `progress` is a STRUCTURED OBJECT on the live server:
        //   { phase, last_activity, findings_count, open_ports, percent, severities }
        // (older/local builds may send a plain string). Never String.valueOf() the
        // Map — that renders "{phase=…}" garbage in the live line.
        String phase = null, lastActivity = null, progress = null;
        Double percent = null; Integer findings = null, openPorts = null;
        java.util.Map<String, Integer> severities = null;
        Boolean errorDetected = null;
        Object progObj = m.get("progress");
        if (progObj instanceof Map) {
            Map<?, ?> p = (Map<?, ?>) progObj;
            phase = p.get("phase") == null ? null : String.valueOf(p.get("phase"));
            percent = toDouble(p.get("percent"));
            findings = toInt(p.get("findings_count"));
            openPorts = toInt(p.get("open_ports"));
            lastActivity = p.get("last_activity") == null ? null : String.valueOf(p.get("last_activity"));
            errorDetected = Boolean.TRUE.equals(p.get("error_detected"));
            Object sevObj = p.get("severities");
            if (sevObj instanceof Map) {
                java.util.Map<String, Integer> sv = new java.util.LinkedHashMap<>();
                for (Map.Entry<?, ?> e : ((Map<?, ?>) sevObj).entrySet()) {
                    Integer n = toInt(e.getValue());
                    if (n != null && n > 0) sv.put(String.valueOf(e.getKey()).toUpperCase(), n);
                }
                if (!sv.isEmpty()) severities = sv;
            }
            progress = buildProgressLine(phase, percent, findings, openPorts);
        } else if (progObj != null && !String.valueOf(progObj).isEmpty()) {
            progress = String.valueOf(progObj);
        }

        // `tail` is the live output; its last useful line is a good activity hint.
        if (lastActivity == null) {
            Object tail = m.get("tail");
            if (tail instanceof List) {
                List<?> tl = (List<?>) tail;
                for (int i = tl.size() - 1; i >= 0; i--) {
                    String l = tl.get(i) == null ? "" : String.valueOf(tl.get(i)).strip();
                    if (!l.isEmpty() && !l.matches("^[\\u2588\\s]+$")
                            && !l.matches("^[\\u2554\\u2557\\u255a\\u255d\\u2550\\u2551]+$")) {
                        lastActivity = l;
                        if (progress == null) progress = l;
                        break;
                    }
                }
            }
        }
        return new JobSnapshot(state, progress, elapsed, result, error,
                phase, percent, findings, openPorts, lastActivity, severities, errorDetected);
    }

    private static Double toDouble(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        if (o != null) { try { return Double.parseDouble(String.valueOf(o)); } catch (Exception ignore) {} }
        return null;
    }

    private static Integer toInt(Object o) {
        if (o instanceof Number) return ((Number) o).intValue();
        if (o != null) { try { return (int) Double.parseDouble(String.valueOf(o)); } catch (Exception ignore) {} }
        return null;
    }

    /** Compose a readable one-line progress string from structured fields. */
    private static String buildProgressLine(String phase, Double percent, Integer findings, Integer openPorts) {
        StringBuilder sb = new StringBuilder();
        if (phase != null && !phase.isEmpty()) sb.append(phase);
        if (percent != null) { if (sb.length() > 0) sb.append("  ·  "); sb.append(Math.round(percent)).append('%'); }
        if (findings != null && findings > 0) { if (sb.length() > 0) sb.append("  ·  "); sb.append(findings).append(" findings"); }
        if (openPorts != null && openPorts > 0) { if (sb.length() > 0) sb.append("  ·  "); sb.append(openPorts).append(" open ports"); }
        return sb.length() == 0 ? null : sb.toString();
    }

    // ---------------------------------------------------------------- transport

    private JsonRpcResult rpc(String method, Object params, boolean expectResult) throws McpException {
        int id = idSeq.getAndIncrement();
        Map<String, Object> payload = Json.obj(
                "jsonrpc", "2.0",
                "id", id,
                "method", method,
                "params", params);
        String body = Json.write(payload);

        HttpResponse<String> resp = post(body);
        captureSession(resp);

        int sc = resp.statusCode();
        if (sc == 401 || sc == 403) {
            throw new McpException("Auth failed (HTTP " + sc + "). Check the API key / Bearer token.");
        }
        if (sc >= 400) {
            throw new McpException("HTTP " + sc + " from " + endpoint + ": " + firstLine(resp.body()));
        }

        Object parsed = extractJsonRpc(resp);
        if (!(parsed instanceof Map)) {
            throw new McpException("Malformed response (no JSON-RPC object): " + firstLine(resp.body()));
        }
        Map<?, ?> m = (Map<?, ?>) parsed;
        Object err = m.get("error");
        if (err instanceof Map) {
            Object msg = ((Map<?, ?>) err).get("message");
            Object code = ((Map<?, ?>) err).get("code");
            throw new McpException("MCP error " + code + ": " + msg);
        }
        return new JsonRpcResult(m.get("result"));
    }

    private void sendNotification(String method, Object params) throws McpException {
        Map<String, Object> payload = Json.obj(
                "jsonrpc", "2.0",
                "method", method,
                "params", params);
        HttpResponse<String> resp = post(Json.write(payload));
        captureSession(resp);
        // 202/200/204 all acceptable for a notification; nothing to parse.
    }

    private HttpResponse<String> post(String body) throws McpException {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    // Streamable HTTP requires the client to accept BOTH framings:
                    .header("Accept", "application/json, text/event-stream")
                    .header("MCP-Protocol-Version", negotiatedProtocol)
                    .header("User-Agent", "insomnia-burp/" + InsomniaBurpExtension.VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            if (apiKey != null && !apiKey.isEmpty()) {
                b.header("Authorization", "Bearer " + apiKey);
            }
            if (sessionId != null && !sessionId.isEmpty()) {
                b.header("Mcp-Session-Id", sessionId);
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new McpException("Network error reaching " + endpoint + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new McpException("Request interrupted", e);
        }
    }

    private void captureSession(HttpResponse<String> resp) {
        resp.headers().firstValue("Mcp-Session-Id").ifPresent(v -> {
            if (v != null && !v.isEmpty()) this.sessionId = v;
        });
    }

    /**
     * Streamable HTTP may return the JSON-RPC object as a plain JSON body or
     * inside an SSE stream (text/event-stream). Handle both.
     */
    private Object extractJsonRpc(HttpResponse<String> resp) throws McpException {
        String ct = resp.headers().firstValue("Content-Type").orElse("").toLowerCase();
        String raw = resp.body() == null ? "" : resp.body();
        if (ct.contains("text/event-stream") || (raw.contains("event:") && raw.contains("data:"))) {
            Object last = null;
            for (String line : raw.split("\n")) {
                String t = line.trim();
                if (t.startsWith("data:")) {
                    String d = t.substring(5).trim();
                    if (d.isEmpty() || "[DONE]".equals(d)) continue;
                    try {
                        Object o = Json.parse(d);
                        // Prefer a frame that carries result/error (the response),
                        // over ping/other events.
                        if (o instanceof Map && (((Map<?, ?>) o).containsKey("result")
                                || ((Map<?, ?>) o).containsKey("error"))) {
                            last = o;
                        } else if (last == null) {
                            last = o;
                        }
                    } catch (Exception ignore) { /* skip non-JSON data lines */ }
                }
            }
            if (last == null) throw new McpException("Empty SSE stream from server.");
            return last;
        }
        if (raw.isBlank()) throw new McpException("Empty response body from server.");
        try {
            return Json.parse(raw);
        } catch (Exception e) {
            throw new McpException("Could not parse JSON response: " + firstLine(raw));
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String firstLine(String s) {
        if (s == null) return "";
        String t = s.strip();
        int nl = t.indexOf('\n');
        String line = nl >= 0 ? t.substring(0, nl) : t;
        return line.length() > 300 ? line.substring(0, 300) + "…" : line;
    }

    private static String shorten(String s) {
        if (s == null) return "";
        return s.length() <= 12 ? s : s.substring(0, 8) + "…";
    }

    private static final class JsonRpcResult {
        final Object result;
        JsonRpcResult(Object result) { this.result = result; }
    }

    public static final class McpException extends Exception {
        public McpException(String m) { super(m); }
        public McpException(String m, Throwable c) { super(m, c); }
    }
}
