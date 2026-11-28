package ai.insomnia.zap;

import java.util.regex.Pattern;

/**
 * Cleans Insomnia MCP tool output for display: strips the server-added
 * {@code $ <cmd>} / {@code [exit=N]} header and {@code __SCAN_ID__:…} markers
 * while PRESERVING the readable ASCII tables/banners the scanners emit, so each
 * command gets a tidy "fancy" output block. Also produces a one-line summary.
 *
 * Mirror of integrations/caido/src/shared/output.ts.
 */
public final class OutputFormatter {

    private OutputFormatter() {}

    private static final Pattern CMD_ECHO =
            Pattern.compile("^\\$ .*?insomnia(?:\\.py)?['\"]?.*(?:\\r?\\n)", Pattern.MULTILINE);
    private static final Pattern EXIT_LINE =
            Pattern.compile("^\\[exit=-?\\d+\\]\\s*(?:\\r?\\n)", Pattern.MULTILINE);
    private static final Pattern SCAN_ID =
            Pattern.compile("^__SCAN_ID__:.*(?:\\r?\\n)?", Pattern.MULTILINE);
    private static final Pattern MANY_BLANK =
            Pattern.compile("(?:\\r?\\n){3,}");
    private static final Pattern SUMMARY_LINE =
            Pattern.compile("([A-Z][A-Z ]+:\\s*\\d+(?:\\s{2,}[A-Z][A-Z -]+:\\s*\\d+)*)");

    // Harmless server-side startup noise that prepends to otherwise-clean output.
    // The real server emits TWO such lines on some container builds:
    //   [WARNING] pycompat module not available: No module named 'libs'
    //   [!] Warning: i18n module not available, --language flag ignored
    // Neither is an error in the tool result, so neither should clutter the view.
    private static final Pattern BOOT_NOISE = Pattern.compile(
            "^\\[WARNING\\][^\\r\\n]*module not available[^\\r\\n]*(?:\\r?\\n)",
            Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOT_NOISE2 = Pattern.compile(
            "^\\[!\\] Warning:[^\\r\\n]*module not available[^\\r\\n]*(?:\\r?\\n)",
            Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);
    private static final Pattern BOOT_NOISE3 = Pattern.compile(
            "^\\[!\\] Warning:[^\\r\\n]*--language[^\\r\\n]*(?:\\r?\\n)",
            Pattern.MULTILINE | Pattern.CASE_INSENSITIVE);
    private static final Pattern ANSI =
            Pattern.compile("\\x1b\\[[0-9;]*[A-Za-z]");

    // Decorative banner lines: the giant solid-block (█) INSOMNIA art + the
    // "Cybersecurity Suite vX" box-drawing title card + its taglines. ~15 lines
    // of pure logo on every result — stripped so output starts with content.
    private static final Pattern BLOCK_ROW = Pattern.compile("^[\\u2588\\s]*\\u2588[\\u2588\\s]*$");
    private static final Pattern SUITE_VER = Pattern.compile("Cybersecurity Suite v[\\d.]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUITE_NAME = Pattern.compile("^INSOMNIA Cybersecurity Suite$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLATFORM = Pattern.compile("^Platform:\\s*\\w+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BOX_ONLY = Pattern.compile("^[\\u2554\\u2557\\u255a\\u255d\\u2550\\u2551\\u2560\\u2563\\u2566\\u2569\\u256c]+$");

    /** Strip transport noise but keep the human-readable scanner output. */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String t = raw;
        t = ANSI.matcher(t).replaceAll("");       // stray color escapes
        t = CMD_ECHO.matcher(t).replaceFirst("");
        t = EXIT_LINE.matcher(t).replaceAll("");
        t = SCAN_ID.matcher(t).replaceAll("");
        t = BOOT_NOISE.matcher(t).replaceAll("");
        t = BOOT_NOISE2.matcher(t).replaceAll("");
        t = BOOT_NOISE3.matcher(t).replaceAll("");
        t = stripBanner(t);
        t = MANY_BLANK.matcher(t).replaceAll("\n\n");
        return t.strip();
    }

    /**
     * Remove the leading INSOMNIA ASCII-art banner / suite title card line-wise,
     * dropping only recognisably-decorative lines so section banners that carry
     * real text (e.g. "PASSIVE PORT SCANNER") survive.
     */
    static String stripBanner(String t) {
        String[] lines = t.split("\r?\n", -1);
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (String line : lines) {
            String s = line.strip();
            if (!s.isEmpty() && BLOCK_ROW.matcher(s).matches()) continue;  // █ art rows
            if (SUITE_VER.matcher(s).find()) continue;
            if (SUITE_NAME.matcher(s).matches()) continue;
            if (PLATFORM.matcher(s).matches()) continue;
            if (BOX_ONLY.matcher(s).matches()) continue;                   // pure box border
            if (!first) sb.append('\n');
            sb.append(line);
            first = false;
        }
        return sb.toString();
    }

    /**
     * Human-friendly one-line headline for the status bar, with the same boot
     * noise suppressed so a tool never "completes" with a warning as its summary.
     */
    public static String headline(String raw, int findingCount) {
        return summarize(clean(raw), findingCount);
    }

    private static final Pattern BAR_STATUS =
            Pattern.compile("^\\s*([A-Z][A-Za-z]+:\\s*[^\\n|]+(?:\\|[^\\n]+)+)\\s*$", Pattern.MULTILINE);
    private static final Pattern TOTAL_LINE =
            Pattern.compile("^\\s*\\[\\+\\]\\s*(Total:[^\\n]+)", Pattern.MULTILINE);
    private static final Pattern SECTION_COUNT =
            Pattern.compile("^\\s*([A-Za-z][\\w ]+\\(\\d+\\)):", Pattern.MULTILINE);

    /** A one-line summary for the status bar (best-effort). */
    public static String summarize(String cleanedText, int findingCount) {
        if (findingCount > 0) return findingCount + " finding(s)";
        if (cleanedText == null || cleanedText.isEmpty()) return "completed";
        // "Alive: 1/1 | Dead: 0 | Rate: 100%"
        var bar = BAR_STATUS.matcher(cleanedText);
        if (bar.find()) return bar.group(1).replaceAll("\\s*\\|\\s*", "  |  ").strip();
        // "[+] Total: 134 unique URLs"
        var total = TOTAL_LINE.matcher(cleanedText);
        if (total.find()) return total.group(1).strip();
        // "SUBDOMAINS DISCOVERED: 3   OPEN PORTS: 5"
        var m = SUMMARY_LINE.matcher(cleanedText);
        if (m.find()) return m.group(1).replaceAll("\\s{2,}", "  ");
        // "Subdomains (6):"
        var sec = SECTION_COUNT.matcher(cleanedText);
        if (sec.find()) return sec.group(1);
        for (String line : cleanedText.split("\n")) {
            String l = line.strip();
            if (!l.isEmpty()) return l.length() > 80 ? l.substring(0, 80) + "…" : l;
        }
        return "completed";
    }
}
