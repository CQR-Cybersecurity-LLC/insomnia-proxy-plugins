package ai.insomnia.burp;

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

    // Harmless server-side startup noise that prepends to otherwise-clean output
    // (e.g. a compat-shim import warning on some container builds). It is not an
    // error in the tool result, so it should never clutter the user's view.
    private static final Pattern BOOT_NOISE = Pattern.compile(
            "^\\[WARNING\\][^\\r\\n]*module not available[^\\r\\n]*(?:\\r?\\n)",
            Pattern.MULTILINE);
    private static final Pattern ANSI =
            Pattern.compile("\\x1b\\[[0-9;]*[A-Za-z]");

    /** Strip transport noise but keep the human-readable scanner output. */
    public static String clean(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String t = raw;
        t = ANSI.matcher(t).replaceAll("");       // stray color escapes
        t = CMD_ECHO.matcher(t).replaceFirst("");
        t = EXIT_LINE.matcher(t).replaceAll("");
        t = SCAN_ID.matcher(t).replaceAll("");
        t = BOOT_NOISE.matcher(t).replaceAll("");
        t = MANY_BLANK.matcher(t).replaceAll("\n\n");
        return t.strip();
    }

    /**
     * Human-friendly one-line headline for the status bar, with the same boot
     * noise suppressed so a tool never "completes" with a warning as its summary.
     */
    public static String headline(String raw, int findingCount) {
        return summarize(clean(raw), findingCount);
    }

    /** A one-line summary for the status bar (best-effort). */
    public static String summarize(String cleanedText, int findingCount) {
        if (findingCount > 0) return findingCount + " finding(s)";
        if (cleanedText == null || cleanedText.isEmpty()) return "completed";
        var m = SUMMARY_LINE.matcher(cleanedText);
        if (m.find()) return m.group(1).replaceAll("\\s{2,}", "  ");
        for (String line : cleanedText.split("\n")) {
            String l = line.strip();
            if (!l.isEmpty()) return l.length() > 80 ? l.substring(0, 80) + "…" : l;
        }
        return "completed";
    }
}
