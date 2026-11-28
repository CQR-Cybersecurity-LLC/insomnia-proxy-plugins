package ai.insomnia.burp;

import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a Burp {@link HttpRequestResponse} into a best-effort set of arguments
 * for an arbitrary Insomnia MCP tool, by matching the tool's declared parameter
 * names against what we can extract from the captured request:
 *   target/url/t  -> full URL
 *   method        -> HTTP verb
 *   headers       -> "K: V\n..." string (tools accept that form)
 *   body/data     -> raw request body
 *   param         -> a single injectable parameter name (first query/body param)
 *
 * Anything the tool declares that we can't fill is left to the user to edit in
 * the parameter form before sending.
 */
public final class RequestAdapter {

    private RequestAdapter() {}

    /** Convenience bundle of everything we scraped from the request. */
    public static final class Extracted {
        public String url = "";
        public String host = "";
        public String method = "GET";
        public String headersBlock = "";     // "K: V\nK2: V2"
        public String body = "";
        public String firstParam = "";        // first query or body param name
        public boolean https = true;
        public int port = 443;
        /** The original Burp request/response, kept so findings can cite it. */
        public HttpRequestResponse source;
    }

    public static Extracted extract(HttpRequestResponse rr) {
        Extracted e = new Extracted();
        e.source = rr;
        if (rr == null || rr.request() == null) return e;
        HttpRequest req = rr.request();
        try {
            e.url = safe(req.url());
        } catch (Exception ex) {
            e.url = "";
        }
        try { e.method = orDefault(req.method(), "GET"); } catch (Exception ignore) {}
        try {
            var svc = req.httpService();
            if (svc != null) {
                e.host = svc.host();
                e.port = svc.port();
                e.https = svc.secure();
                if (e.url == null || e.url.isEmpty()) {
                    e.url = (e.https ? "https://" : "http://") + e.host
                            + ((e.https && e.port == 443) || (!e.https && e.port == 80) ? "" : ":" + e.port)
                            + safePath(req);
                }
            }
        } catch (Exception ignore) {}

        // Headers (skip the request line; Montoya headers() excludes it anyway).
        try {
            StringBuilder hb = new StringBuilder();
            req.headers().forEach(h -> {
                if (hb.length() > 0) hb.append('\n');
                hb.append(h.name()).append(": ").append(h.value());
            });
            e.headersBlock = hb.toString();
        } catch (Exception ignore) {}

        try { e.body = orDefault(req.bodyToString(), ""); } catch (Exception ignore) {}

        e.firstParam = firstParamName(req, e.url, e.body);
        return e;
    }

    /**
     * Build the arguments map for a specific tool from the extracted request.
     * Only fills parameters the tool actually declares.
     */
    public static Map<String, Object> buildArgs(ToolDef tool, Extracted e) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (tool == null) return args;
        // The curated catalog decides what the primary target should look like for
        // THIS tool: a bare host/IP for network tools, a full URL for web tools,
        // or a scheme+host origin for scan/cve. Network tools must NOT receive a
        // full URL in `target`.
        ToolCatalog.TargetShape shape = ToolCatalog.shapeFor(tool.name);
        for (ToolDef.Param p : tool.params) {
            String n = p.name.toLowerCase();
            switch (n) {
                case "target":
                case "url":
                case "t":
                    args.put(p.name, chooseTarget(shape, e));
                    break;
                case "host":
                    // `host` always means the bare host/IP regardless of category.
                    args.put(p.name, hostValue(e));
                    break;
                case "ip":
                    args.put(p.name, hostValue(e));
                    break;
                case "port":
                    if (e.port > 0) args.put(p.name, e.port);
                    break;
                case "ports":
                    // Pre-fill the single captured port for a port scan; the user
                    // can widen it in the form (e.g. "1-1000,top").
                    if (e.port > 0) args.put(p.name, String.valueOf(e.port));
                    break;
                case "method":
                    args.put(p.name, e.method);
                    break;
                case "headers":
                    if (!e.headersBlock.isEmpty()) args.put(p.name, e.headersBlock);
                    break;
                case "body":
                case "data":
                case "d":
                    if (!e.body.isEmpty()) args.put(p.name, e.body);
                    break;
                case "param":
                    if (!e.firstParam.isEmpty()) args.put(p.name, e.firstParam);
                    break;
                default:
                    // leave unset; user can fill in the form
                    break;
            }
        }
        return args;
    }

    /** The primary target value for a given shape. */
    private static String chooseTarget(ToolCatalog.TargetShape shape, Extracted e) {
        switch (shape) {
            case HOST:
                return hostValue(e);
            case ORIGIN:
                return originValue(e);
            case URL:
            default:
                return e.url != null && !e.url.isEmpty() ? e.url
                        : (e.host != null ? e.host : "");
        }
    }

    /** Bare host or IP, no scheme/port/path. */
    private static String hostValue(Extracted e) {
        if (e.host != null && !e.host.isEmpty()) return e.host;
        // derive from URL if host wasn't populated
        String u = e.url == null ? "" : e.url;
        String s = u.replaceFirst("^[a-zA-Z]+://", "");
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(0, colon);
        return s;
    }

    /** scheme + host (+ non-default port), no path/query — a site origin. */
    private static String originValue(Extracted e) {
        String host = hostValue(e);
        if (host.isEmpty()) return e.url == null ? "" : e.url;
        boolean https = e.https;
        int port = e.port;
        String scheme = https ? "https" : "http";
        boolean defaultPort = (https && port == 443) || (!https && port == 80) || port <= 0;
        return scheme + "://" + host + (defaultPort ? "" : ":" + port);
    }

    private static String firstParamName(HttpRequest req, String url, String body) {
        // query params
        try {
            int q = url.indexOf('?');
            if (q >= 0 && q + 1 < url.length()) {
                String qs = url.substring(q + 1);
                String first = qs.split("&", 2)[0];
                int eq = first.indexOf('=');
                if (eq > 0) return first.substring(0, eq);
            }
        } catch (Exception ignore) {}
        // url-encoded body params
        try {
            if (body != null && body.contains("=") && !body.trim().startsWith("{")) {
                String first = body.split("&", 2)[0];
                int eq = first.indexOf('=');
                if (eq > 0) return first.substring(0, eq);
            }
        } catch (Exception ignore) {}
        return "";
    }

    /** List of tool names that make sense as right-click send-to targets for a request. */
    public static List<String> contextTargetFilter() {
        // Shown in a friendly curated order; everything else goes under "More…".
        return new ArrayList<>(List.of(
                "insomnia_scan", "insomnia_request", "insomnia_http",
                "insomnia_sqli", "insomnia_nosqli", "insomnia_webexploit",
                "insomnia_graphql", "insomnia_api", "insomnia_oneday",
                "insomnia_jwt", "insomnia_csrf", "insomnia_apikey",
                "insomnia_audit", "insomnia_cve", "insomnia_passive"));
    }

    private static String safe(Object o) { return o == null ? "" : String.valueOf(o); }
    private static String orDefault(String s, String d) { return (s == null || s.isEmpty()) ? d : s; }

    private static String safePath(HttpRequest req) {
        try {
            String p = req.path();
            return (p == null || p.isEmpty()) ? "/" : p;
        } catch (Exception e) {
            return "/";
        }
    }
}
