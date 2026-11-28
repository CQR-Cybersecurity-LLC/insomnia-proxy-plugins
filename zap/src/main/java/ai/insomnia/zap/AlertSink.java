package ai.insomnia.zap;

import org.parosproxy.paros.control.Control;
import org.parosproxy.paros.core.scanner.Alert;
import org.parosproxy.paros.network.HttpMessage;
import org.zaproxy.zap.extension.alert.ExtensionAlert;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Turns the JSON findings an Insomnia MCP tool returns into native ZAP
 * {@link Alert}s and records them in ZAP's <b>Alerts</b> tab via
 * {@code ExtensionAlert.alertFound(alert, historyRef)}.
 *
 * <p>Mirror of the Burp {@code FindingsSink} (same tolerant JSON walk + severity
 * mapping), but mapping onto ZAP's Alert model:
 * <ul>
 *   <li>severity → RISK_HIGH/MEDIUM/LOW/INFO (critical collapses to HIGH)</li>
 *   <li>confidence (0..1 or word) → CONFIDENCE_HIGH/MEDIUM/LOW</li>
 * </ul>
 * Deduplicates on name+url+evidence so re-running a scan doesn't stack dupes.
 */
public final class AlertSink {

    private final int pluginId;              // our synthetic plugin id for these alerts
    private final Consumer<String> log;
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    public AlertSink(int pluginId, Consumer<String> log) {
        this.pluginId = pluginId;
        this.log = log == null ? m -> {} : log;
    }

    public static final class Ingested {
        public final int count;
        public final String note;
        Ingested(int count, String note) { this.count = count; this.note = note; }
    }

    /**
     * Parse {@code resultText} and raise an Alert for each recognized finding,
     * attaching the originating {@link HttpMessage} as evidence.
     */
    public Ingested ingest(String resultText, HttpMessage source, String fallbackBaseUrl) {
        List<Map<String, Object>> findings = extractFindings(resultText);
        if (findings.isEmpty()) return new Ingested(0, "no structured findings to import");

        ExtensionAlert extAlert = Control.getSingleton().getExtensionLoader()
                .getExtension(ExtensionAlert.class);
        if (extAlert == null) {
            return new Ingested(0, "ZAP Alerts extension not available");
        }

        int added = 0, skipped = 0;
        for (Map<String, Object> f : findings) {
            try {
                String key = dedupKey(f, fallbackBaseUrl);
                if (!seen.add(key)) { skipped++; continue; }
                Alert alert = toAlert(f, source, fallbackBaseUrl);
                if (alert != null) {
                    // historyRef may be null if the message isn't persisted; the
                    // alert still carries the HttpMessage via setMessage().
                    extAlert.alertFound(alert, source != null ? source.getHistoryRef() : null);
                    added++;
                }
            } catch (Exception ex) {
                log.accept("[insomnia] could not import finding: " + ex.getMessage());
            }
        }
        String note = added == 0
                ? (skipped > 0 ? skipped + " finding(s) already imported (deduped)" : "no importable findings")
                : added + " finding(s) added to ZAP Alerts"
                        + (skipped > 0 ? " (" + skipped + " dup skipped)" : "");
        return new Ingested(added, note);
    }

    // ------------------------------------------------------------- mapping

    private Alert toAlert(Map<String, Object> f, HttpMessage source, String fallbackBaseUrl) {
        String name = firstNonEmpty(str(f.get("title")), str(f.get("name")), str(f.get("type")), "Insomnia finding");
        String desc = str(firstNonNull(f.get("detail"), f.get("description")));
        String solution = str(f.get("remediation"));
        String evidence = str(firstNonNull(f.get("evidence"), f.get("proof"), f.get("payload")));
        String cve = str(f.get("cve"));
        String url = firstNonEmpty(str(f.get("url")), str(f.get("endpoint")), str(f.get("target")), fallbackBaseUrl);

        StringBuilder fullDesc = new StringBuilder();
        fullDesc.append("Reported by the Insomnia MCP scanner.");
        if (!desc.isEmpty()) fullDesc.append("\n\n").append(desc);
        if (!cve.isEmpty()) fullDesc.append("\n\nCVE: ").append(cve);

        int risk = mapRisk(str(f.get("severity")));
        int conf = mapConfidence(f.get("confidence"));

        Alert.Builder b = Alert.builder()
                .setPluginId(pluginId)
                .setName("[Insomnia] " + name)
                .setRisk(risk)
                .setConfidence(conf)
                .setDescription(fullDesc.toString())
                .setUri(url);
        if (!solution.isEmpty()) b.setSolution(solution);
        if (!evidence.isEmpty()) b.setEvidence(evidence);
        int cwe = mapCwe(str(f.get("cwe")));
        if (cwe > 0) b.setCweId(cwe);
        if (source != null) b.setMessage(source);
        if (!cve.isEmpty()) b.setReference(cve);
        return b.build();
    }

    /** Insomnia severity -> ZAP risk. Critical collapses to HIGH (ZAP's max). */
    static int mapRisk(String s) {
        String v = s == null ? "" : s.trim().toLowerCase();
        switch (v) {
            case "critical":
            case "high":        return Alert.RISK_HIGH;
            case "medium":
            case "moderate":    return Alert.RISK_MEDIUM;
            case "low":         return Alert.RISK_LOW;
            case "info":
            case "informational":
            case "information": return Alert.RISK_INFO;
            default:            return Alert.RISK_INFO;
        }
    }

    /** 0..1 float or a word -> ZAP confidence. */
    static int mapConfidence(Object c) {
        if (c == null) return Alert.CONFIDENCE_MEDIUM;
        String s = String.valueOf(c).trim().toLowerCase();
        switch (s) {
            case "certain":
            case "high":      return Alert.CONFIDENCE_HIGH;
            case "firm":
            case "medium":    return Alert.CONFIDENCE_MEDIUM;
            case "tentative":
            case "low":       return Alert.CONFIDENCE_LOW;
            default: break;
        }
        try {
            double d = Double.parseDouble(s);
            if (d >= 0.85) return Alert.CONFIDENCE_HIGH;
            if (d >= 0.5)  return Alert.CONFIDENCE_MEDIUM;
            return Alert.CONFIDENCE_LOW;
        } catch (NumberFormatException e) {
            return Alert.CONFIDENCE_MEDIUM;
        }
    }

    private static int mapCwe(String s) {
        if (s == null || s.isEmpty()) return 0;
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private static String dedupKey(Map<String, Object> f, String fallbackBaseUrl) {
        String name = firstNonEmpty(str(f.get("title")), str(f.get("name")), str(f.get("type")), "finding");
        String url = firstNonEmpty(str(f.get("url")), str(f.get("endpoint")), str(f.get("target")), fallbackBaseUrl);
        String ev = str(firstNonNull(f.get("evidence"), f.get("proof"), f.get("payload"), f.get("cve")));
        return (name + "|" + url + "|" + ev).toLowerCase();
    }

    // ------------------------------------------------------------- JSON walk
    // (identical tolerant walk to the Burp FindingsSink)

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> extractFindings(String text) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        Object root;
        try {
            int s = firstJsonStart(text);
            root = (s >= 0) ? Json.parse(text.substring(s)) : Json.parse(text);
        } catch (Exception e) {
            return out;
        }
        List<?> list = findFindingList(root, 0);
        if (list != null) {
            for (Object o : list) if (o instanceof Map) out.add((Map<String, Object>) o);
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

    private List<?> findFindingList(Object node, int depth) {
        if (depth > 6 || node == null) return null;
        if (node instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) node;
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

    private static boolean looksLikeFindings(List<?> l) {
        if (l.isEmpty()) return false;
        Object first = l.get(0);
        if (!(first instanceof Map)) return false;
        Map<?, ?> m = (Map<?, ?>) first;
        return m.containsKey("severity") || m.containsKey("title") || m.containsKey("type")
                || m.containsKey("name") || m.containsKey("description") || m.containsKey("detail");
    }

    // ------------------------------------------------------------- helpers

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static Object firstNonNull(Object... os) {
        for (Object o : os) if (o != null) return o;
        return null;
    }

    private static String firstNonEmpty(String... vs) {
        for (String v : vs) if (v != null && !v.isEmpty()) return v;
        return "";
    }
}
