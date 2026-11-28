package ai.insomnia.burp;

import com.sun.net.httpserver.HttpServer;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Offline self-test: stands up a tiny mock MCP server (no auth, localhost) that
 * answers initialize / tools/list / tools/call — one of them framed as SSE, to
 * exercise McpClient's dual JSON/SSE handling and Bearer header plumbing WITHOUT
 * touching the real mcp.insom.ai server or spending any API key.
 *
 * Run (after compiling src + this file onto the classpath):
 *   java -cp build/classes:build/test ai.insomnia.burp.McpClientSelfTest
 */
public final class McpClientSelfTest {

    static volatile String lastAuthHeader = null;
    static volatile String lastBody = null;

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            byte[] in = exchange.getRequestBody().readAllBytes();
            String body = new String(in, StandardCharsets.UTF_8);
            lastBody = body;
            lastAuthHeader = exchange.getRequestHeaders().getFirst("Authorization");

            Object parsed = Json.parse(body);
            Map<?, ?> m = (Map<?, ?>) parsed;
            Object method = m.get("method");
            Object id = m.get("id");

            String respJson;
            boolean asSse = false;
            if ("initialize".equals(method)) {
                respJson = Json.write(Json.obj(
                        "jsonrpc", "2.0", "id", id,
                        "result", Json.obj(
                                "protocolVersion", "2025-06-18",
                                "capabilities", Json.obj("tools", Json.obj()),
                                "serverInfo", Json.obj("name", "mock-insomnia", "version", "0.0.1"))));
            } else if ("notifications/initialized".equals(method)) {
                exchange.getResponseHeaders().add("Mcp-Session-Id", "sess-mock-123");
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            } else if ("tools/list".equals(method)) {
                // Return as SSE to exercise the event-stream path.
                asSse = true;
                respJson = Json.write(Json.obj(
                        "jsonrpc", "2.0", "id", id,
                        "result", Json.obj("tools", List.of(
                                Json.obj("name", "insomnia_version",
                                        "description", "Show version.",
                                        "inputSchema", Json.obj("type", "object", "properties", Json.obj())),
                                Json.obj("name", "insomnia_request",
                                        "description", "HTTP request (alias).",
                                        "inputSchema", Json.obj(
                                                "type", "object",
                                                "required", List.of("url"),
                                                "properties", Json.obj(
                                                        "url", Json.obj("type", "string"),
                                                        "method", Json.obj("type", "string", "default", "GET"),
                                                        "headers", Json.obj("anyOf", List.of(
                                                                Json.obj("type", "string"), Json.obj("type", "null"))),
                                                        "body", Json.obj("type", "string"))))))));
            } else if ("tools/call".equals(method)) {
                Object params = m.get("params");
                String toolName = String.valueOf(((Map<?, ?>) params).get("name"));
                Object a = ((Map<?, ?>) params).get("arguments");
                respJson = Json.write(Json.obj(
                        "jsonrpc", "2.0", "id", id,
                        "result", Json.obj(
                                "content", List.of(Json.obj("type", "text",
                                        "text", "called " + toolName + " with " + Json.write(a))),
                                "isError", false)));
            } else {
                respJson = Json.write(Json.obj("jsonrpc", "2.0", "id", id,
                        "error", Json.obj("code", -32601, "message", "method not found")));
            }

            byte[] out;
            if (asSse) {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                String sse = "event: message\ndata: " + respJson + "\n\n";
                out = sse.getBytes(StandardCharsets.UTF_8);
            } else {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                out = respJson.getBytes(StandardCharsets.UTF_8);
            }
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(out); }
        });
        server.start();
        int port = server.getAddress().getPort();
        String endpoint = "http://127.0.0.1:" + port + "/mcp";

        int failures = 0;
        try {
            McpClient client = new McpClient(endpoint, "insom_FAKE_TESTKEY", s -> System.out.println("[log] " + s));

            // 1. endpoint normalization
            check("normalize bare host", McpClient.normalizeEndpoint("mcp.insom.ai")
                    .equals("https://mcp.insom.ai/mcp"));
            check("normalize full+slash", McpClient.normalizeEndpoint("https://h/mcp/")
                    .equals("https://h/mcp"));

            // 2. initialize + tools/list over SSE
            List<ToolDef> tools = client.listTools();
            check("tools listed", tools.size() == 2);
            check("session captured", "sess-mock-123".equals(client.sessionId()));
            check("protocol negotiated", "2025-06-18".equals(client.negotiatedProtocol()));
            check("bearer header sent", "Bearer insom_FAKE_TESTKEY".equals(lastAuthHeader));

            ToolDef reqTool = tools.stream().filter(t -> t.name.equals("insomnia_request")).findFirst().orElse(null);
            check("request tool found", reqTool != null);
            check("url param required", reqTool != null && reqTool.param("url") != null && reqTool.param("url").required);
            check("method default parsed", reqTool != null && "GET".equals(String.valueOf(reqTool.param("method").defaultValue)));
            check("headers Optional unwrapped to string", reqTool != null && "string".equals(reqTool.param("headers").type));

            // 3. tools/call over plain JSON
            ToolCallResult r = client.callTool("insomnia_request",
                    Json.obj("url", "https://example.com", "method", "GET"));
            check("call not error", !r.isError);
            check("call text flattened", r.text.contains("called insomnia_request")
                    && r.text.contains("example.com"));

            // 4. ToolCatalog target shapes (network=HOST, web=URL, scan=ORIGIN)
            check("portscan shape=HOST", ToolCatalog.shapeFor("insomnia_portscan") == ToolCatalog.TargetShape.HOST);
            check("alive shape=HOST", ToolCatalog.shapeFor("insomnia_alive") == ToolCatalog.TargetShape.HOST);
            check("sqli shape=URL", ToolCatalog.shapeFor("insomnia_sqli") == ToolCatalog.TargetShape.URL);
            check("scan shape=ORIGIN", ToolCatalog.shapeFor("insomnia_scan") == ToolCatalog.TargetShape.ORIGIN);
            check("catalog has categories", !ToolCatalog.categories().isEmpty());

            // 5. Target-aware RequestAdapter: a network tool must get a bare host,
            //    a web tool the full URL, from the SAME captured request.
            RequestAdapter.Extracted ex = new RequestAdapter.Extracted();
            ex.url = "https://shop.test:8443/item?id=5"; ex.host = "shop.test";
            ex.https = true; ex.port = 8443; ex.method = "GET";
            ToolDef portscan = ToolDef.from(Json.obj("name", "insomnia_portscan",
                    "inputSchema", Json.obj("type", "object", "required", List.of("target"),
                            "properties", Json.obj("target", Json.obj("type", "string"),
                                    "ports", Json.obj("type", "string")))));
            java.util.Map<String, Object> pa = RequestAdapter.buildArgs(portscan, ex);
            check("portscan target = bare host (not URL)", "shop.test".equals(pa.get("target")));
            check("portscan ports prefilled from captured port", "8443".equals(pa.get("ports")));
            ToolDef sqli = ToolDef.from(Json.obj("name", "insomnia_sqli",
                    "inputSchema", Json.obj("type", "object", "required", List.of("target"),
                            "properties", Json.obj("target", Json.obj("type", "string")))));
            java.util.Map<String, Object> sa = RequestAdapter.buildArgs(sqli, ex);
            check("sqli target = full URL", "https://shop.test:8443/item?id=5".equals(sa.get("target")));
            ToolDef scan = ToolDef.from(Json.obj("name", "insomnia_scan",
                    "inputSchema", Json.obj("type", "object", "required", List.of("target"),
                            "properties", Json.obj("target", Json.obj("type", "string")))));
            java.util.Map<String, Object> sca = RequestAdapter.buildArgs(scan, ex);
            check("scan target = origin (scheme+host+port, no path)",
                    "https://shop.test:8443".equals(sca.get("target")));

            // 6. FindingsSink: parse a findings JSON and map severity/confidence.
            FindingsSink sink = new FindingsSink(null); // extractFindings needs no api
            String findingsJson = "{\"target\":\"https://shop.test\",\"findings\":["
                    + "{\"type\":\"SQL Injection\",\"url\":\"https://shop.test/item?id=5\","
                    + "\"severity\":\"critical\",\"confidence\":0.95,"
                    + "\"description\":\"error-based SQLi\",\"evidence\":\"SQL syntax; MySQL\","
                    + "\"remediation\":\"parameterize\"},"
                    + "{\"type\":\"Info\",\"severity\":\"info\",\"confidence\":0.4}]}";
            java.util.List<java.util.Map<String,Object>> fs = sink.extractFindings(findingsJson);
            check("findings extracted (2)", fs.size() == 2);
            check("critical -> HIGH", FindingsSink.mapSeverity("critical")
                    == burp.api.montoya.scanner.audit.issues.AuditIssueSeverity.HIGH);
            check("conf 0.95 -> CERTAIN", FindingsSink.mapConfidence(0.95)
                    == burp.api.montoya.scanner.audit.issues.AuditIssueConfidence.CERTAIN);
            check("conf 0.4 -> TENTATIVE", FindingsSink.mapConfidence(0.4)
                    == burp.api.montoya.scanner.audit.issues.AuditIssueConfidence.TENTATIVE);

            // 7. Job id detection + job_result parsing (progress path).
            check("detect job id", "job_ab12cd34ef".equals(
                    McpClient.detectJobId("Started. job_ab12cd34ef poll with insomnia_job_result")));
            check("no job id in direct result", McpClient.detectJobId("{\"findings\":[]}") == null);

            // 8. OutputFormatter: strip transport/boot noise, keep real content.
            String noisy = "$ /usr/local/bin/python /app/insomnia.py portscan -t shop.test\n"
                    + "[exit=0]\n"
                    + "[WARNING] pycompat module not available: No module named 'libs'\n\n"
                    + "PORT   STATE  SERVICE\n443    open   https\n"
                    + "__SCAN_ID__:abc123\n";
            String cleaned = OutputFormatter.clean(noisy);
            check("clean: drops the $ cmd echo", !cleaned.contains("insomnia.py portscan"));
            check("clean: drops [exit=] line", !cleaned.contains("[exit="));
            check("clean: drops pycompat boot warning", !cleaned.contains("pycompat module not available"));
            check("clean: drops __SCAN_ID__ marker", !cleaned.contains("__SCAN_ID__"));
            check("clean: KEEPS real scanner output", cleaned.contains("443")
                    && cleaned.contains("https"));
            check("headline: not the warning line",
                    !OutputFormatter.headline(noisy, 0).contains("pycompat"));

            // 9. Enum param parsing: a schema enum becomes Param.enumValues (drives
            //    the dropdown in the panel instead of a free-text field).
            ToolDef enumTool = ToolDef.from(Json.obj("name", "insomnia_enum",
                    "description", "service enum",
                    "inputSchema", Json.obj("type", "object",
                            "required", List.of("target"),
                            "properties", Json.obj(
                                    "target", Json.obj("type", "string"),
                                    "mode", Json.obj("type", "string",
                                            "enum", List.of("smb", "ldap", "dns", "smtp"))))));
            ToolDef.Param modeP = enumTool.param("mode");
            check("enum: mode has enum values", modeP != null && modeP.hasEnum());
            check("enum: enum values parsed", modeP != null
                    && modeP.enumValues.contains("ldap") && modeP.enumValues.size() == 4);
            check("enum: optional-with-anyOf enum unwrapped", ToolDef.from(Json.obj(
                    "name", "t", "description", "", "inputSchema", Json.obj("type", "object",
                        "properties", Json.obj("preset", Json.obj("anyOf", List.of(
                            Json.obj("type", "string", "enum", List.of("quick", "full")),
                            Json.obj("type", "null")))))))
                    .param("preset").enumValues.contains("full"));

            System.out.println("\nlast request body: " + lastBody);
        } catch (Throwable t) {
            failures++;
            System.out.println("[FAIL] exception: " + t);
            t.printStackTrace();
        } finally {
            server.stop(0);
        }

        System.out.println("\n==== self-test " + (FAILS == 0 ? "PASSED" : (FAILS + " CHECK(S) FAILED")) + " ====");
        System.exit((FAILS == 0 && failures == 0) ? 0 : 1);
    }

    static int FAILS = 0;
    static void check(String name, boolean cond) {
        System.out.println((cond ? "[ok]   " : "[FAIL] ") + name);
        if (!cond) FAILS++;
    }
}
