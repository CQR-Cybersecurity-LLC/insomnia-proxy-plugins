package ai.insomnia.zap;

import org.parosproxy.paros.network.HttpMessage;
import org.parosproxy.paros.network.HttpRequestHeader;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns a ZAP {@link HttpMessage} into a best-effort set of arguments for an
 * Insomnia MCP tool, target-shape aware (bare host/IP for network tools, full
 * URL for web tools, origin for scan). Mirror of the Burp/Caido RequestAdapter,
 * but sourcing fields from ZAP's HttpMessage instead of Montoya/Caido types.
 */
public final class RequestAdapter {

    private RequestAdapter() {}

    /** Everything we scraped from the captured HTTP message. */
    public static final class Extracted {
        public String url = "";
        public String host = "";
        public String method = "GET";
        public String headersBlock = "";   // "K: V\nK2: V2"
        public String body = "";
        public String firstParam = "";
        public boolean https = true;
        public int port = 443;
    }

    public static Extracted extract(HttpMessage msg) {
        Extracted e = new Extracted();
        if (msg == null || msg.getRequestHeader() == null) return e;
        HttpRequestHeader h = msg.getRequestHeader();
        try {
            e.url = h.getURI() == null ? "" : h.getURI().toString();
        } catch (Exception ex) {
            e.url = "";
        }
        try { e.method = orDefault(h.getMethod(), "GET"); } catch (Exception ignore) {}
        try {
            if (h.getURI() != null) {
                e.host = orDefault(h.getURI().getHost(), "");
                e.https = h.isSecure();
                int p = h.getURI().getPort();
                e.port = p > 0 ? p : (e.https ? 443 : 80);
            }
        } catch (Exception ignore) {}

        // Request headers as "K: V\n..." (getHeadersAsString excludes the request line).
        try {
            String hs = h.getHeadersAsString();
            e.headersBlock = hs == null ? "" : hs.trim();
        } catch (Exception ignore) {}

        try { e.body = msg.getRequestBody() == null ? "" : msg.getRequestBody().toString(); }
        catch (Exception ignore) {}

        e.firstParam = firstParamName(e.url, e.body);
        return e;
    }

    /** Build the args map for a tool from the extracted request (only declared params). */
    public static Map<String, Object> buildArgs(ToolDef tool, Extracted e) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (tool == null) return args;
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
                case "ip":
                    args.put(p.name, hostValue(e));
                    break;
                case "port":
                    if (e.port > 0) args.put(p.name, e.port);
                    break;
                case "ports":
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
                    break;
            }
        }
        return args;
    }

    private static String chooseTarget(ToolCatalog.TargetShape shape, Extracted e) {
        switch (shape) {
            case HOST:   return hostValue(e);
            case ORIGIN: return originValue(e);
            case URL:
            default:     return (e.url != null && !e.url.isEmpty()) ? e.url : hostValue(e);
        }
    }

    private static String hostValue(Extracted e) {
        if (e.host != null && !e.host.isEmpty()) return e.host;
        String u = e.url == null ? "" : e.url;
        String s = u.replaceFirst("^[a-zA-Z]+://", "");
        int slash = s.indexOf('/');
        if (slash >= 0) s = s.substring(0, slash);
        int colon = s.indexOf(':');
        if (colon >= 0) s = s.substring(0, colon);
        return s;
    }

    private static String originValue(Extracted e) {
        String host = hostValue(e);
        if (host.isEmpty()) return e.url == null ? "" : e.url;
        String scheme = e.https ? "https" : "http";
        boolean defaultPort = (e.https && e.port == 443) || (!e.https && e.port == 80) || e.port <= 0;
        return scheme + "://" + host + (defaultPort ? "" : ":" + e.port);
    }

    private static String firstParamName(String url, String body) {
        try {
            int q = url.indexOf('?');
            if (q >= 0 && q + 1 < url.length()) {
                String first = url.substring(q + 1).split("&", 2)[0];
                int eq = first.indexOf('=');
                if (eq > 0) return first.substring(0, eq);
            }
        } catch (Exception ignore) {}
        try {
            if (body != null && body.contains("=") && !body.trim().startsWith("{")) {
                String first = body.split("&", 2)[0];
                int eq = first.indexOf('=');
                if (eq > 0) return first.substring(0, eq);
            }
        } catch (Exception ignore) {}
        return "";
    }

    private static String orDefault(String s, String d) { return (s == null || s.isEmpty()) ? d : s; }
}
