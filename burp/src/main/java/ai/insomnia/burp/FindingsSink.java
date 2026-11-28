package ai.insomnia.burp;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.scanner.audit.issues.AuditIssue;
import burp.api.montoya.scanner.audit.issues.AuditIssueConfidence;
import burp.api.montoya.scanner.audit.issues.AuditIssueSeverity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Turns the JSON findings an Insomnia MCP tool returns into native Burp
 * {@link AuditIssue}s and drops them into Burp's <b>site map / Issue activity
 * (Vulnerability) tab</b> via {@code api.siteMap().add(issue)}.
 *
 * <p>MCP tool text content is usually either a JSON object with a {@code
 * findings} array (the canonical scanner shape — see core/findings.py:
 * {@code type,url,severity,confidence,description,evidence,cve,payload,
 * remediation}) or a report object that nests a findings/vulnerabilities list
 * somewhere inside. This parser is deliberately tolerant: it walks the parsed
 * JSON, finds the first list of finding-like objects, and maps each one.</p>
 *
 * <p>All Burp-widget mutation happens on the caller's thread; callers invoke
 * {@link #ingest} from a SwingWorker's {@code done()} (EDT) — adding to the site
 * map is a model op and is safe there, and this class never touches a widget.</p>
 */
public final class FindingsSink {

    private final MontoyaApi api;

    public FindingsSink(MontoyaApi api) { this.api = api; }

    /** Result of an ingest: how many issues were added + a short human note. */
    public static final class Ingested {
        public final int count;
        public final String note;
        Ingested(int count, String note) { this.count = count; this.note = note; }
    }

    /**
     * Parse {@code resultText} (a tool's flattened text output) and add every
     * finding it can recognize to Burp's site map as an AuditIssue.
     *
     * @param resultText the tool's text result (expected to contain JSON)
     * @param fallbackReqResp the captured request/response this scan came from
     *                        (used as the issue's evidence + to resolve host);
     *                        may be null.
     * @param fallbackBaseUrl base URL to attach the issue to when a finding has
     *                        none of its own (e.g. the scanned target).
     */
    public Ingested ingest(String resultText, HttpRequestResponse fallbackReqResp, String fallbackBaseUrl) {
        List<Map<String, Object>> findings = extractFindings(resultText);
        if (findings.isEmpty()) {
            return new Ingested(0, "no structured findings to import");
        }
        int added = 0;
        for (Map<String, Object> f : findings) {
            try {
                AuditIssue issue = toIssue(f, fallbackReqResp, fallbackBaseUrl);
                if (issue != null) {
                    api.siteMap().add(issue);
                    added++;
                }
            } catch (Exception ex) {
                api.logging().logToError("[insomnia] could not import finding: " + ex.getMessage());
            }
        }
        return new Ingested(added,
                added == 0 ? "no importable findings"
                           : added + " finding(s) added to the Issues/Vulnerability tab");
    }

    // ------------------------------------------------------------- JSON walk

    /** Walk parsed JSON and return the first list of finding-like dicts. */
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> extractFindings(String text) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        Object root;
        try {
            // Tools sometimes prepend a line of prose before the JSON; find the
            // first '{' or '[' and parse from there.
            int s = firstJsonStart(text);
            root = (s >= 0) ? Json.parse(text.substring(s)) : Json.parse(text);
        } catch (Exception e) {
            return out; // not JSON -> nothing to import (the text still shows in the console)
        }
        List<?> list = findFindingList(root, 0);
        if (list != null) {
            for (Object o : list) {
                if (o instanceof Map) out.add((Map<String, Object>) o);
            }
        }
        return out;
    }

    private static int firstJsonStart(String t) {
        int a = t.indexOf('{');
        int b = t.indexOf('[');
        if (a < 0) return b;
        if (b < 0) return a;
        return Math.min(a, b);
    }

    /** Depth-limited search for a list whose elements look like findings. */
    private List<?> findFindingList(Object node, int depth) {
        if (depth > 6 || node == null) return null;
        if (node instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) node;
            // Prefer well-known keys in priority order.
            for (String key : new String[]{"findings", "vulnerabilities", "issues", "results", "items"}) {
                Object v = m.get(key);
                if (v instanceof List && looksLikeFindings((List<?>) v)) return (List<?>) v;
            }
            for (Object v : m.values()) {
                List<?> r = findFindingList(v, depth + 1);
                if (r != null) return r;
            }
        } else if (node instanceof List) {
            List<?> l = (List<?>) node;
            if (looksLikeFindings(l)) return l;
            for (Object v : l) {
                List<?> r = findFindingList(v, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** A list looks like findings if its first map element has a severity/title/type-ish key. */
    private static boolean looksLikeFindings(List<?> l) {
        if (l.isEmpty()) return false;
        Object first = l.get(0);
        if (!(first instanceof Map)) return false;
        Map<?, ?> m = (Map<?, ?>) first;
        return m.containsKey("severity") || m.containsKey("title") || m.containsKey("type")
                || m.containsKey("name") || m.containsKey("description") || m.containsKey("detail");
    }

    // ------------------------------------------------------------- mapping

    private AuditIssue toIssue(Map<String, Object> f, HttpRequestResponse rr, String fallbackBaseUrl) {
        String name = firstNonEmpty(str(f.get("title")), str(f.get("name")), str(f.get("type")), "Insomnia finding");
        String severity = str(f.get("severity"));
        String detailBody = str(firstNonNull(f.get("detail"), f.get("description")));
        String remediation = str(f.get("remediation"));
        String evidence = str(firstNonNull(f.get("evidence"), f.get("proof")));
        String payload = str(f.get("payload"));
        String cve = str(f.get("cve"));
        String module = str(f.get("module"));
        String url = firstNonEmpty(str(f.get("url")), str(f.get("endpoint")), str(f.get("target")), fallbackBaseUrl);

        String baseUrl = (url == null || url.isEmpty())
                ? (rr != null && rr.request() != null ? safeUrl(rr.request()) : fallbackBaseUrl)
                : url;
        if (baseUrl == null) baseUrl = "";

        // Build a rich HTML detail body (Burp renders HTML in the issue detail).
        StringBuilder detail = new StringBuilder();
        detail.append("<p><b>Reported by Insomnia MCP</b>");
        if (!module.isEmpty()) detail.append(" &middot; module <code>").append(esc(module)).append("</code>");
        detail.append("</p>");
        if (!detailBody.isEmpty()) detail.append("<p>").append(esc(detailBody)).append("</p>");
        if (!cve.isEmpty()) detail.append("<p><b>CVE:</b> ").append(esc(cve)).append("</p>");
        appendConfidence(detail, f.get("confidence"));
        if (!payload.isEmpty())
            detail.append("<p><b>Payload:</b></p><pre>").append(esc(payload)).append("</pre>");
        if (!evidence.isEmpty())
            detail.append("<p><b>Evidence:</b></p><pre>").append(esc(evidence)).append("</pre>");
        if (!url.isEmpty())
            detail.append("<p><b>Location:</b> <code>").append(esc(url)).append("</code></p>");

        String remediationHtml = remediation.isEmpty()
                ? "Review the finding reported by the Insomnia scanner and remediate per its guidance."
                : esc(remediation);

        AuditIssueSeverity sev = mapSeverity(severity);
        AuditIssueConfidence conf = mapConfidence(f.get("confidence"));

        // Attach the originating request/response as evidence when we have it.
        if (rr != null) {
            return AuditIssue.auditIssue(
                    "[Insomnia] " + name, detail.toString(), remediationHtml, baseUrl,
                    sev, conf,
                    /*issueBackground*/ "Imported from an Insomnia MCP scan.",
                    /*remediationBackground*/ "",
                    /*typicalSeverity*/ sev,
                    rr);
        }
        return AuditIssue.auditIssue(
                "[Insomnia] " + name, detail.toString(), remediationHtml, baseUrl,
                sev, conf,
                "Imported from an Insomnia MCP scan.", "", sev,
                new ArrayList<HttpRequestResponse>());
    }

    private static void appendConfidence(StringBuilder sb, Object c) {
        if (c == null) return;
        try {
            double d = Double.parseDouble(String.valueOf(c));
            sb.append("<p><b>Scanner confidence:</b> ")
              .append(Math.round(d * 100)).append("%</p>");
        } catch (NumberFormatException ignore) {
            sb.append("<p><b>Scanner confidence:</b> ").append(esc(String.valueOf(c))).append("</p>");
        }
    }

    /** Insomnia severity string -> Burp severity. Critical collapses to HIGH (Burp has no Critical). */
    static AuditIssueSeverity mapSeverity(String s) {
        String v = s == null ? "" : s.trim().toLowerCase();
        switch (v) {
            case "critical":
            case "high":        return AuditIssueSeverity.HIGH;
            case "medium":
            case "moderate":    return AuditIssueSeverity.MEDIUM;
            case "low":         return AuditIssueSeverity.LOW;
            case "info":
            case "informational":
            case "information": return AuditIssueSeverity.INFORMATION;
            default:            return AuditIssueSeverity.INFORMATION;
        }
    }

    /** Map a 0..1 confidence float (or a word) to Burp's 3 confidence levels. */
    static AuditIssueConfidence mapConfidence(Object c) {
        if (c == null) return AuditIssueConfidence.FIRM;
        String s = String.valueOf(c).trim().toLowerCase();
        switch (s) {
            case "certain": return AuditIssueConfidence.CERTAIN;
            case "firm":    return AuditIssueConfidence.FIRM;
            case "tentative": return AuditIssueConfidence.TENTATIVE;
            default: break;
        }
        try {
            double d = Double.parseDouble(s);
            if (d >= 0.85) return AuditIssueConfidence.CERTAIN;
            if (d >= 0.5)  return AuditIssueConfidence.FIRM;
            return AuditIssueConfidence.TENTATIVE;
        } catch (NumberFormatException e) {
            return AuditIssueConfidence.FIRM;
        }
    }

    // ------------------------------------------------------------- helpers

    private static String safeUrl(HttpRequest req) {
        try { return req.url(); } catch (Exception e) { return ""; }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static Object firstNonNull(Object... os) {
        for (Object o : os) if (o != null) return o;
        return null;
    }

    private static String firstNonEmpty(String... vs) {
        for (String v : vs) if (v != null && !v.isEmpty()) return v;
        return "";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
