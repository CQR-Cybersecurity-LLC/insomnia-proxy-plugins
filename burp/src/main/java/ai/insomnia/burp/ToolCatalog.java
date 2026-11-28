package ai.insomnia.burp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared, UI-agnostic catalog that groups the Insomnia MCP tools into
 * human-friendly categories for the right-click "Send to Insomnia" menu, and
 * records what <em>shape of target</em> each category wants when a Burp request
 * is mapped onto a tool's {@code target} parameter:
 *
 * <ul>
 *   <li>{@link TargetShape#HOST} — bare host or IP (no scheme, no path). Used by
 *       network/recon tools: port scan, alive, enum, osint, …  Sending a full
 *       URL to {@code insomnia_portscan} is wrong; it wants {@code host:port} /
 *       an IP.</li>
 *   <li>{@link TargetShape#URL}  — the full captured URL (scheme + host + path +
 *       query). Used by web tools: sqli, webexploit, graphql, …</li>
 *   <li>{@link TargetShape#ORIGIN} — scheme + host (+ non-default port), no path.
 *       Used by scan/cve style tools that operate on a site root.</li>
 * </ul>
 *
 * This is the single source of truth both {@link RequestAdapter} (argument
 * mapping) and the context-menu builder consult, so categorization and target
 * selection never drift apart.
 */
public final class ToolCatalog {

    private ToolCatalog() {}

    public enum TargetShape { HOST, URL, ORIGIN }

    /** One curated send-to entry: the tool name + what target shape it wants. */
    public static final class Entry {
        public final String tool;
        public final TargetShape shape;
        Entry(String tool, TargetShape shape) { this.tool = tool; this.shape = shape; }
    }

    /** A named group of send-to entries (becomes a submenu). */
    public static final class Category {
        public final String label;
        public final List<Entry> entries;
        Category(String label, List<Entry> entries) { this.label = label; this.entries = entries; }
    }

    private static Entry host(String t)   { return new Entry(t, TargetShape.HOST); }
    private static Entry url(String t)    { return new Entry(t, TargetShape.URL); }
    private static Entry origin(String t) { return new Entry(t, TargetShape.ORIGIN); }

    /**
     * The curated, categorized send-to menu. Order here is the menu order.
     * Every tool listed here is also runnable from the tab's full tool list; this
     * is just the fast path for a captured request.
     */
    public static List<Category> categories() {
        List<Category> cats = new ArrayList<>();

        cats.add(new Category("Recon / Network  (host · IP · domain)", List.of(
                host("insomnia_alive"),      // host up?
                host("insomnia_portscan"),   // port scan (host/IP + ports)
                host("insomnia_network"),    // network sweep
                host("insomnia_subdomain"),  // subdomain enumeration (domain)
                host("insomnia_dns"),        // DNS record enumeration (domain)
                host("insomnia_enum"),       // service enumeration
                host("insomnia_surface"),    // attack surface
                host("insomnia_osint"),      // OSINT on host/domain
                host("insomnia_hosting")     // hosting / ASN
        )));

        cats.add(new Category("Scan  (quick · full)", List.of(
                origin("insomnia_scan"),     // main scan queue (preset=quick/full)
                origin("insomnia_cve"),      // CVE / n-day match
                url("insomnia_passive")      // passive analysis of this request
        )));

        cats.add(new Category("Web attacks  (URL)", List.of(
                url("insomnia_sqli"),
                url("insomnia_nosqli"),
                url("insomnia_webexploit"),  // XSS/RCE/SSRF/LFI/SSTI/XXE
                url("insomnia_graphql"),
                url("insomnia_api"),
                url("insomnia_csrf"),
                url("insomnia_jwt"),
                url("insomnia_apikey"),
                url("insomnia_cms")
        )));

        cats.add(new Category("Replay / Request", List.of(
                url("insomnia_request"),     // exact replay
                url("insomnia_http")         // raw HTTP
        )));

        return cats;
    }

    /** Flat list of every curated tool name (for quick membership checks). */
    public static List<String> allCuratedTools() {
        List<String> out = new ArrayList<>();
        for (Category c : categories()) for (Entry e : c.entries) out.add(e.tool);
        return out;
    }

    /** The default target shape for a tool, if it is curated; URL otherwise. */
    public static TargetShape shapeFor(String tool) {
        for (Category c : categories()) {
            for (Entry e : c.entries) {
                if (e.tool.equals(tool)) return e.shape;
            }
        }
        return TargetShape.URL;
    }

    /** Lookup: tool -> its curated Entry (or null). */
    public static Entry entryFor(String tool) {
        for (Category c : categories()) {
            for (Entry e : c.entries) if (e.tool.equals(tool)) return e;
        }
        return null;
    }

    /** Map of category label -> entries, preserving order. */
    public static Map<String, List<Entry>> asMap() {
        Map<String, List<Entry>> m = new LinkedHashMap<>();
        for (Category c : categories()) m.put(c.label, c.entries);
        return m;
    }
}
