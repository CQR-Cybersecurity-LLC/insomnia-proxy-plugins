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
                String text;
                if ("insomnia_job_result".equals(toolName)) {
                    // Structured job snapshot — `progress` is an OBJECT (live shape).
                    text = "{\"job_id\":\"job_15ec8c26d3\",\"state\":\"running\",\"elapsed_s\":3.2,"
                            + "\"progress\":{\"phase\":\"Validating targets...\","
                            + "\"last_activity\":\"[*] Validating targets...\",\"findings_count\":2,"
                            + "\"open_ports\":5,\"percent\":45,\"severities\":{}},"
                            + "\"tail\":[\"[*] Validating targets...\"]}";
                } else {
                    text = "called " + toolName + " with " + Json.write(a);
                }
                respJson = Json.write(Json.obj(
                        "jsonrpc", "2.0", "id", id,
                        "result", Json.obj(
                                "content", List.of(Json.obj("type", "text", "text", text)),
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

            // 10. Boot-noise: BOTH the pycompat AND the i18n warning lines are
            //     stripped (the real server emits two), and the big ASCII banner.
            String twoWarn = "$ /usr/local/bin/python /app/insomnia.py alive -t h\n"
                    + "[exit=0]\n"
                    + "[WARNING] pycompat module not available: No module named 'libs'\n"
                    + "[!] Warning: i18n module not available, --language flag ignored\n\n"
                    + "████████\n"
                    + "          INSOMNIA Cybersecurity Suite\n"
                    + "                Platform: Linux\n"
                    + "╔═══╗\n"
                    + "  Cybersecurity Suite v3.7.0  \n"
                    + "╚═══╝\n\n"
                    + "  Alive: 1/1  |  Dead: 0  |  Rate: 100%\n";
            String cl2 = OutputFormatter.clean(twoWarn);
            check("clean: drops i18n warning (2nd boot line)", !cl2.contains("i18n module not available"));
            check("clean: drops pycompat (1st boot line)", !cl2.contains("pycompat"));
            check("clean: drops the solid-block banner row", !cl2.contains("███"));
            check("clean: drops 'Cybersecurity Suite vX' card", !cl2.contains("Cybersecurity Suite v3.7.0"));
            check("clean: drops 'Platform: Linux' tagline", !cl2.contains("Platform: Linux"));
            check("clean: KEEPS the alive status line", cl2.contains("Alive: 1/1"));
            check("summary: bar-status line surfaced",
                    OutputFormatter.summarize(cl2, 0).startsWith("Alive: 1/1"));

            // 11. Summary variants: "[+] Total:" and "Section (N):".
            check("summary: [+] Total line",
                    OutputFormatter.summarize("noise\n[+] Total: 134 unique URLs\nmore", 0)
                            .equals("Total: 134 unique URLs"));
            check("summary: Section (N) count",
                    OutputFormatter.summarize("blah\nSubdomains (6):\n  a\n  b", 0).equals("Subdomains (6)"));

            // 12. Structured job progress: progress is an OBJECT, not a string.
            //     pollJob must parse phase/percent/findings_count (NOT "[object...]").
            // A representative job_result envelope (live server shape): the key
            // point is `progress` is an OBJECT, which must be parsed field-wise.
            String jobEnvelope = "{\"job_id\":\"job_15ec8c26d3\",\"state\":\"running\","
                    + "\"elapsed_s\":3.2,\"progress\":{\"phase\":\"Validating targets...\","
                    + "\"last_activity\":\"[*] Validating targets...\",\"findings_count\":2,"
                    + "\"open_ports\":5,\"percent\":45,\"severities\":{}},"
                    + "\"tail\":[\"███\",\"[*] Validating targets...\"]}";
            // Parse via the same path pollJob uses (parse object, read fields).
            Object je = Json.parse(jobEnvelope);
            @SuppressWarnings("unchecked")
            Map<String,Object> jm = (Map<String,Object>) je;
            Object progO = jm.get("progress");
            check("job: progress is a JSON object (not string)", progO instanceof Map);
            @SuppressWarnings("unchecked")
            Map<String,Object> pj = (Map<String,Object>) progO;
            check("job: phase parsed", "Validating targets...".equals(String.valueOf(pj.get("phase"))));
            check("job: percent parsed", ((Number) pj.get("percent")).intValue() == 45);
            check("job: findings_count parsed", ((Number) pj.get("findings_count")).intValue() == 2);
            check("job: open_ports parsed", ((Number) pj.get("open_ports")).intValue() == 5);

            // 12b. End-to-end: pollJob() through the real client+mock must produce a
            //      structured snapshot with a composed progress line (never "{phase=…}").
            McpClient.JobSnapshot snap = client.pollJob("job_15ec8c26d3");
            check("pollJob: state=running", "running".equals(snap.state));
            check("pollJob: phase parsed", "Validating targets...".equals(snap.phase));
            check("pollJob: percent=45", snap.percent != null && Math.round(snap.percent) == 45);
            check("pollJob: findingsCount=2", snap.findingsCount != null && snap.findingsCount == 2);
            check("pollJob: openPorts=5", snap.openPorts != null && snap.openPorts == 5);
            check("pollJob: progress line composed (no object garbage)",
                    snap.progress != null && snap.progress.contains("Validating targets")
                            && snap.progress.contains("45%") && !snap.progress.contains("{phase"));

            // 13. Port parsing (for the port-table visualization).
            String portText = "$ /usr/local/bin/python /app/insomnia.py portscan -t h\n[exit=0]\n"
                    + "22/tcp   open   ssh      OpenSSH 8.2\n"
                    + "80/tcp   open   http     nginx 1.18\n"
                    + "443/tcp  open   https\n"
                    + "3306/tcp filtered mysql\n";
            java.util.List<OutputFormatter.Port> parsedPorts = OutputFormatter.parsePorts(portText);
            check("ports: parsed 4", parsedPorts.size() == 4);
            check("ports: 22 ssh open w/ version", parsedPorts.get(0).port == 22
                    && parsedPorts.get(0).state.equals("open")
                    && parsedPorts.get(0).service.equals("ssh")
                    && parsedPorts.get(0).version.equals("OpenSSH 8.2"));
            check("ports: sorted ascending", parsedPorts.get(0).port < parsedPorts.get(3).port);
            check("ports: simple table row",
                    OutputFormatter.parsePorts("PORT STATE SERVICE\n8080 open http-proxy\n").size() == 1);

            // 14. ResultVizPanel severity counts (drives the severity bar).
            java.util.List<java.util.Map<String,Object>> vf = new java.util.ArrayList<>();
            vf.add(java.util.Map.of("severity", "critical", "title", "a"));
            vf.add(java.util.Map.of("severity", "critical", "title", "b"));
            vf.add(java.util.Map.of("severity", "low", "title", "c"));
            java.util.Map<String,Integer> vc = ResultVizPanel.severityCounts(vf);
            check("viz: severityCounts critical=2", vc.get("critical") == 2);
            check("viz: severityCounts low=1", vc.get("low") == 1);
            check("viz: severityCounts drops empty (no high)", !vc.containsKey("high"));

            // 15. Structured progress now carries severities + error_detected.
            String jobSev = "{\"state\":\"running\",\"elapsed_s\":5,\"progress\":{"
                    + "\"phase\":\"Scanning\",\"findings_count\":3,\"open_ports\":0,\"percent\":null,"
                    + "\"severities\":{\"HIGH\":2,\"LOW\":1},\"error_detected\":true}}";
            Object jp = Json.parse(jobSev);
            @SuppressWarnings("unchecked")
            java.util.Map<String,Object> jpm = (java.util.Map<String,Object>) jp;
            @SuppressWarnings("unchecked")
            java.util.Map<String,Object> jpp = (java.util.Map<String,Object>) jpm.get("progress");
            check("job: severities HIGH=2", ((Number)((java.util.Map<?,?>)jpp.get("severities")).get("HIGH")).intValue() == 2);
            check("job: error_detected true", Boolean.TRUE.equals(jpp.get("error_detected")));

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
