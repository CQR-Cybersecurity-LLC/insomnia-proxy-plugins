package ai.insomnia.zap;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

/**
 * Rich, custom-painted visualization of an Insomnia MCP tool result for the Burp
 * suite tab — instead of (only) a raw text dump:
 *
 *   - a LIVE scan strip while a background job runs: phase, elapsed, a determinate
 *     or indeterminate bar, findings/open-port counters, and per-severity chips
 *     that fill as the scan runs (from progress.severities), plus an error banner;
 *   - a severity breakdown bar (custom paintComponent, critical→info) on completion;
 *   - one card per finding (severity-coloured rail, confidence bar, CVE/CWE/module,
 *     evidence) in a scroll list;
 *   - an open-ports JTable for port-scan/network results.
 *
 * All methods mutate Swing state and MUST be called on the EDT (callers invoke
 * from SwingWorker.done()/process() or SwingUtilities.invokeLater).
 */
public final class ResultVizPanel extends JPanel {

    // canonical severity colours (shared with the Caido viz tokens)
    static Color sevColor(String sev) {
        switch (sev == null ? "" : sev.trim().toLowerCase()) {
            case "critical": return new Color(0xdc, 0x26, 0x26);
            case "high":     return new Color(0xea, 0x58, 0x0c);
            case "medium": case "moderate": return new Color(0xb4, 0x53, 0x09);
            case "low":      return new Color(0x25, 0x63, 0xeb);
            default:         return new Color(0x64, 0x74, 0x8b);
        }
    }
    static final String[] SEV_ORDER = {"critical", "high", "medium", "low", "info"};

    private final JPanel body = new JPanel();

    public ResultVizPanel() {
        super(new BorderLayout());
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(new EmptyBorder(6, 6, 6, 6));
        JScrollPane sp = new JScrollPane(body,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        add(sp, BorderLayout.CENTER);
    }

    public void clear() {
        body.removeAll();
        body.revalidate();
        body.repaint();
    }

    // ---------------------------------------------------------------- live scan

    private LiveStrip live;

    /** Mount a fresh live-scan strip (call when a background job starts). */
    public void startLive(String toolName) {
        clear();
        live = new LiveStrip(toolName);
        live.setAlignmentX(LEFT_ALIGNMENT);
        body.add(live);
        body.revalidate();
        body.repaint();
    }

    /** Feed a job snapshot to the live strip each poll tick. */
    public void updateLive(McpClient.JobSnapshot snap) {
        if (live != null) live.update(snap);
    }

    public void endLive() { live = null; }

    // ---------------------------------------------------------------- results

    /**
     * Render a completed result: meta strip + (findings → severity bar + cards)
     * or (ports → table) or cleaned text.
     */
    public void showResult(String toolName, String target, Double durationS,
                           List<Map<String, Object>> findings, List<OutputFormatter.Port> ports,
                           String cleanedText, boolean isError) {
        clear();
        body.add(metaStrip(toolName, target, durationS, findings.size(),
                countOpen(ports), isError ? "failed" : "completed"));

        if (isError) {
            body.add(vspace(6));
            JTextArea err = new JTextArea(cleanedText == null ? "" : cleanedText);
            err.setEditable(false);
            err.setLineWrap(true);
            err.setForeground(new Color(0xdc, 0x26, 0x26));
            err.setBorder(new EmptyBorder(6, 6, 6, 6));
            err.setAlignmentX(LEFT_ALIGNMENT);
            body.add(err);
            body.revalidate(); body.repaint();
            return;
        }

        if (!findings.isEmpty()) {
            body.add(vspace(8));
            body.add(sectionLabel("Severity breakdown"));
            SeverityBar bar = new SeverityBar(severityCounts(findings));
            bar.setAlignmentX(LEFT_ALIGNMENT);
            body.add(bar);
            body.add(vspace(8));
            body.add(sectionLabel("Findings (" + findings.size() + ")"));
            for (Map<String, Object> f : findings) {
                FindingCard card = new FindingCard(f);
                card.setAlignmentX(LEFT_ALIGNMENT);
                body.add(card);
                body.add(vspace(6));
            }
        } else if (!ports.isEmpty()) {
            body.add(vspace(8));
            body.add(sectionLabel("Open ports (" + countOpen(ports) + ")"));
            body.add(portTable(ports));
        } else {
            body.add(vspace(6));
            JTextArea ta = new JTextArea(cleanedText == null ? "" : cleanedText);
            ta.setEditable(false);
            ta.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
            ta.setBorder(new EmptyBorder(6, 6, 6, 6));
            ta.setAlignmentX(LEFT_ALIGNMENT);
            body.add(ta);
        }
        body.revalidate();
        body.repaint();
    }

    // ---------------------------------------------------------------- helpers

    private static int countOpen(List<OutputFormatter.Port> ports) {
        int n = 0;
        for (OutputFormatter.Port p : ports) if ("open".equals(p.state)) n++;
        return n;
    }

    /** Ordered severity counts, most-severe first, zero levels dropped. */
    static java.util.List<int[]> severityCountsIdx(List<Map<String, Object>> findings) {
        int[] c = new int[SEV_ORDER.length];
        for (Map<String, Object> f : findings) {
            String sev = String.valueOf(f.getOrDefault("severity", "info")).toLowerCase();
            int idx = 4;
            for (int i = 0; i < SEV_ORDER.length; i++) if (SEV_ORDER[i].equals(sev)) { idx = i; break; }
            c[idx]++;
        }
        java.util.List<int[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < c.length; i++) if (c[i] > 0) out.add(new int[]{i, c[i]});
        return out;
    }

    static Map<String, Integer> severityCounts(List<Map<String, Object>> findings) {
        Map<String, Integer> c = new LinkedHashMap<>();
        for (String s : SEV_ORDER) c.put(s, 0);
        for (Map<String, Object> f : findings) {
            String sev = String.valueOf(f.getOrDefault("severity", "info")).toLowerCase();
            if (!c.containsKey(sev)) sev = "info";
            c.put(sev, c.get(sev) + 1);
        }
        c.values().removeIf(v -> v == 0);
        return c;
    }

    private static JComponent vspace(int h) {
        return (JComponent) Box.createVerticalStrut(h);
    }

    private static JComponent sectionLabel(String text) {
        JLabel l = new JLabel(text.toUpperCase());
        l.setForeground(new Color(0x64, 0x74, 0x8b));
        l.setFont(l.getFont().deriveFont(Font.BOLD, 10.5f));
        l.setBorder(new EmptyBorder(0, 2, 4, 0));
        l.setAlignmentX(LEFT_ALIGNMENT);
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(l, BorderLayout.WEST);
        wrap.setAlignmentX(LEFT_ALIGNMENT);
        wrap.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
        return wrap;
    }

    private JComponent metaStrip(String tool, String target, Double durationS,
                                 int findings, int openPorts, String state) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        p.setBackground(new Color(0xfa, 0xf5, 0xff));
        p.setBorder(BorderFactory.createLineBorder(new Color(0xe9, 0xd5, 0xff)));
        p.setAlignmentX(LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        JLabel t = new JLabel(InsomniaResultsPanel.friendlyShort(tool));
        t.setForeground(new Color(0x7c, 0x3a, 0xed));
        t.setFont(t.getFont().deriveFont(Font.BOLD, 12f));
        p.add(t);
        if (target != null && !target.isEmpty()) p.add(pill("target", truncate(target, 44), new Color(0x47, 0x55, 0x69)));
        if (durationS != null) p.add(pill("took", String.format("%.1fs", durationS), new Color(0x47, 0x55, 0x69)));
        p.add(pill("findings", String.valueOf(findings), findings > 0 ? new Color(0xdc, 0x26, 0x26) : new Color(0x16, 0xa3, 0x4a)));
        if (openPorts > 0) p.add(pill("open ports", String.valueOf(openPorts), new Color(0x47, 0x55, 0x69)));
        p.add(pill("state", state, "completed".equals(state) ? new Color(0x16, 0xa3, 0x4a) : new Color(0xb4, 0x53, 0x09)));
        return p;
    }

    private static JComponent pill(String label, String val, Color valColor) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        p.setOpaque(false);
        JLabel k = new JLabel(label);
        k.setForeground(new Color(0x94, 0xa3, 0xb8));
        k.setFont(k.getFont().deriveFont(11f));
        JLabel v = new JLabel(val);
        v.setForeground(valColor);
        v.setFont(v.getFont().deriveFont(Font.BOLD, 11f));
        p.add(k); p.add(v);
        return p;
    }

    private JComponent portTable(List<OutputFormatter.Port> ports) {
        String[] cols = {"Port", "Proto", "State", "Service", "Version"};
        DefaultTableModel model = new DefaultTableModel(cols, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        for (OutputFormatter.Port p : ports) {
            model.addRow(new Object[]{p.port, p.proto, p.state, p.service, p.version});
        }
        JTable table = new JTable(model);
        table.setRowHeight(22);
        table.setFillsViewportHeight(true);
        table.getColumnModel().getColumn(0).setMaxWidth(70);
        table.getColumnModel().getColumn(1).setMaxWidth(60);
        table.getColumnModel().getColumn(2).setMaxWidth(90);
        JScrollPane sp = new JScrollPane(table);
        sp.setAlignmentX(LEFT_ALIGNMENT);
        sp.setPreferredSize(new Dimension(520, Math.min(260, 26 + ports.size() * 22)));
        sp.setMaximumSize(new Dimension(Integer.MAX_VALUE, Math.min(300, 40 + ports.size() * 22)));
        return sp;
    }

    static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    // ============================================================ sub-components

    /** A custom-painted stacked severity bar + count chips. */
    static final class SeverityBar extends JPanel {
        private final Map<String, Integer> counts;
        SeverityBar(Map<String, Integer> counts) {
            this.counts = counts;
            setLayout(new BorderLayout(0, 4));
            setOpaque(false);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
            JPanel barHolder = new JPanel(new BorderLayout());
            barHolder.setOpaque(false);
            barHolder.setPreferredSize(new Dimension(10, 14));
            barHolder.add(new BarPaint(), BorderLayout.CENTER);
            add(barHolder, BorderLayout.NORTH);
            JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
            chips.setOpaque(false);
            for (Map.Entry<String, Integer> e : counts.entrySet()) chips.add(chip(e.getKey(), e.getValue()));
            add(chips, BorderLayout.CENTER);
        }
        private JComponent chip(String sev, int n) {
            Color c = sevColor(sev);
            JLabel l = new JLabel(sev.toUpperCase() + "  " + n);
            l.setOpaque(true);
            l.setBackground(blend(c, Color.WHITE, 0.86f));
            l.setForeground(c);
            l.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(blend(c, Color.WHITE, 0.55f)),
                    new EmptyBorder(1, 8, 1, 8)));
            l.setFont(l.getFont().deriveFont(Font.BOLD, 11f));
            return l;
        }
        private final class BarPaint extends JComponent {
            BarPaint() { setPreferredSize(new Dimension(10, 14)); }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                int total = 0;
                for (int v : counts.values()) total += v;
                g2.setColor(new Color(0xf1, 0xf5, 0xf9));
                g2.fillRoundRect(0, 0, w, h, 7, 7);
                if (total > 0) {
                    int x = 0;
                    for (String sev : SEV_ORDER) {
                        Integer v = counts.get(sev);
                        if (v == null || v == 0) continue;
                        int segW = Math.max(2, Math.round(w * (v / (float) total)));
                        g2.setColor(sevColor(sev));
                        g2.fillRect(x, 0, segW, h);
                        x += segW;
                    }
                }
                g2.dispose();
            }
        }
    }

    /** A single finding card: severity rail + title + confidence bar + tags + evidence. */
    static final class FindingCard extends JPanel {
        FindingCard(Map<String, Object> f) {
            super(new BorderLayout(8, 0));
            String sev = String.valueOf(f.getOrDefault("severity", "info")).toLowerCase();
            Color c = sevColor(sev);
            setBackground(Color.WHITE);
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 4, 1, 1, c),
                    new EmptyBorder(6, 8, 6, 8)));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
            setAlignmentX(LEFT_ALIGNMENT);

            String name = firstNonEmpty(str(f.get("title")), str(f.get("name")), str(f.get("type")), "finding");
            String url = firstNonEmpty(str(f.get("url")), str(f.get("endpoint")), str(f.get("target")), "");
            String cve = str(f.get("cve"));
            String cwe = str(f.get("cwe"));
            String module = str(f.get("module"));
            String evidence = firstNonEmpty(str(f.get("evidence")), str(f.get("proof")), str(f.get("payload")));
            Double conf = toDouble(f.get("confidence"));

            JPanel head = new JPanel();
            head.setOpaque(false);
            head.setLayout(new BoxLayout(head, BoxLayout.X_AXIS));
            JLabel badge = new JLabel(" " + sev.toUpperCase() + " ");
            badge.setOpaque(true);
            badge.setBackground(c);
            badge.setForeground(Color.WHITE);
            badge.setFont(badge.getFont().deriveFont(Font.BOLD, 10f));
            head.add(badge);
            head.add(Box.createHorizontalStrut(8));
            JLabel title = new JLabel(name);
            title.setForeground(new Color(0x1e, 0x29, 0x3b));
            title.setFont(title.getFont().deriveFont(Font.BOLD, 13f));
            head.add(title);
            head.add(Box.createHorizontalGlue());
            if (conf != null) head.add(new ConfidenceBar(conf));
            add(head, BorderLayout.NORTH);

            JPanel details = new JPanel();
            details.setOpaque(false);
            details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
            details.setBorder(new EmptyBorder(4, 0, 0, 0));
            if (!url.isEmpty()) details.add(kv("Location", url, true));
            StringBuilder tags = new StringBuilder();
            if (!cve.isEmpty()) tags.append(cve).append("   ");
            if (!cwe.isEmpty()) tags.append("CWE-").append(cwe.replaceAll("(?i)^cwe-?", "")).append("   ");
            if (!module.isEmpty()) tags.append(module);
            if (tags.length() > 0) details.add(kv("", tags.toString().strip(), false));
            if (!evidence.isEmpty()) {
                JTextArea ev = new JTextArea(evidence);
                ev.setEditable(false);
                ev.setLineWrap(true);
                ev.setWrapStyleWord(false);
                ev.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
                ev.setBackground(new Color(0xf8, 0xfa, 0xfc));
                ev.setBorder(BorderFactory.createCompoundBorder(
                        BorderFactory.createLineBorder(new Color(0xe2, 0xe8, 0xf0)),
                        new EmptyBorder(4, 6, 4, 6)));
                ev.setRows(Math.min(5, Math.max(1, evidence.split("\n").length)));
                JPanel evWrap = new JPanel(new BorderLayout());
                evWrap.setOpaque(false);
                evWrap.setBorder(new EmptyBorder(4, 0, 0, 0));
                JLabel evl = new JLabel("EVIDENCE");
                evl.setForeground(new Color(0x94, 0xa3, 0xb8));
                evl.setFont(evl.getFont().deriveFont(Font.BOLD, 9.5f));
                evWrap.add(evl, BorderLayout.NORTH);
                evWrap.add(ev, BorderLayout.CENTER);
                details.add(evWrap);
            }
            add(details, BorderLayout.CENTER);
        }
        private static JComponent kv(String label, String val, boolean mono) {
            JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1));
            p.setOpaque(false);
            if (!label.isEmpty()) {
                JLabel k = new JLabel(label);
                k.setForeground(new Color(0x94, 0xa3, 0xb8));
                k.setFont(k.getFont().deriveFont(11f));
                p.add(k);
            }
            JLabel v = new JLabel(truncate(val, 110));
            v.setForeground(new Color(0x33, 0x41, 0x55));
            if (mono) v.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 11));
            v.setToolTipText(val);
            p.add(v);
            return p;
        }
    }

    /** A small confidence meter (0..1 → a filled bar + percent). */
    static final class ConfidenceBar extends JComponent {
        private final int pct;
        private final Color c;
        ConfidenceBar(double conf) {
            pct = (int) Math.round(Math.max(0, Math.min(1, conf)) * 100);
            c = pct >= 85 ? new Color(0x16, 0xa3, 0x4a) : pct >= 50 ? new Color(0xb4, 0x53, 0x09) : new Color(0x94, 0xa3, 0xb8);
            setPreferredSize(new Dimension(72, 16));
            setMaximumSize(new Dimension(72, 16));
            setToolTipText("scanner confidence " + pct + "%");
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int barW = 40, h = 6, y = (getHeight() - h) / 2;
            g2.setColor(new Color(0xf1, 0xf5, 0xf9));
            g2.fillRoundRect(0, y, barW, h, 3, 3);
            g2.setColor(c);
            g2.fillRoundRect(0, y, Math.round(barW * pct / 100f), h, 3, 3);
            g2.setFont(getFont().deriveFont(Font.BOLD, 10f));
            g2.drawString(pct + "%", barW + 5, getHeight() - 4);
            g2.dispose();
        }
    }

    /** The live-scan strip shown while a background job runs. */
    final class LiveStrip extends JPanel {
        private final JLabel phase = new JLabel("starting…");
        private final JLabel elapsed = new JLabel("0s");
        private final JProgressBar bar = new JProgressBar(0, 100);
        private final JLabel tF = new JLabel("0"), tP = new JLabel("0"), tPct = new JLabel("—");
        private final JPanel sevRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        private final JLabel errorBanner = new JLabel();
        LiveStrip(String toolName) {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(0xe2, 0xe8, 0xf0)),
                    new EmptyBorder(8, 10, 8, 10)));
            setBackground(new Color(0xfc, 0xfc, 0xff));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 160));

            JPanel head = row();
            JLabel t = new JLabel(InsomniaResultsPanel.friendlyShort(toolName) + " running");
            t.setForeground(new Color(0x7c, 0x3a, 0xed));
            t.setFont(t.getFont().deriveFont(Font.BOLD, 12f));
            head.add(t);
            head.add(Box.createHorizontalGlue());
            elapsed.setForeground(new Color(0x64, 0x74, 0x8b));
            head.add(elapsed);
            add(head);

            phase.setForeground(new Color(0x47, 0x55, 0x69));
            phase.setAlignmentX(LEFT_ALIGNMENT);
            add(leftWrap(phase));

            bar.setIndeterminate(true);
            bar.setStringPainted(true);
            bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 16));
            bar.setAlignmentX(LEFT_ALIGNMENT);
            add(bar);

            JPanel tiles = row();
            tiles.add(tile(tF, "findings"));
            tiles.add(tile(tP, "open ports"));
            tiles.add(tile(tPct, "progress"));
            add(tiles);

            sevRow.setOpaque(false);
            sevRow.setAlignmentX(LEFT_ALIGNMENT);
            add(sevRow);

            errorBanner.setForeground(new Color(0xdc, 0x26, 0x26));
            errorBanner.setFont(errorBanner.getFont().deriveFont(Font.BOLD, 11f));
            errorBanner.setVisible(false);
            errorBanner.setAlignmentX(LEFT_ALIGNMENT);
            add(leftWrap(errorBanner));
        }

        void update(McpClient.JobSnapshot snap) {
            if (snap.elapsedS != null) elapsed.setText(Math.round(snap.elapsedS) + "s");
            phase.setText(snap.phase != null && !snap.phase.isEmpty() ? snap.phase
                    : ("running".equals(snap.state) ? "working…" : snap.state));
            if (snap.percent != null) {
                bar.setIndeterminate(false);
                bar.setValue((int) Math.round(snap.percent));
                bar.setString(Math.round(snap.percent) + "%");
                tPct.setText(Math.round(snap.percent) + "%");
            } else {
                bar.setIndeterminate(true);
                bar.setString(null);
                tPct.setText("—");
            }
            tF.setText(String.valueOf(snap.findingsCount != null ? snap.findingsCount : 0));
            tP.setText(String.valueOf(snap.openPorts != null ? snap.openPorts : 0));
            sevRow.removeAll();
            if (snap.severities != null && !snap.severities.isEmpty()) {
                for (String sev : SEV_ORDER) {
                    Integer n = snap.severities.get(sev.toUpperCase());
                    if (n == null || n == 0) continue;
                    Color c = sevColor(sev);
                    JLabel l = new JLabel(sev.toUpperCase() + " " + n);
                    l.setOpaque(true);
                    l.setBackground(blend(c, Color.WHITE, 0.86f));
                    l.setForeground(c);
                    l.setBorder(new EmptyBorder(1, 7, 1, 7));
                    l.setFont(l.getFont().deriveFont(Font.BOLD, 10.5f));
                    sevRow.add(l);
                }
            }
            if (Boolean.TRUE.equals(snap.errorDetected)) {
                errorBanner.setVisible(true);
                errorBanner.setText("⚠ scanner reported an error (traceback/import) — results may be incomplete");
            } else {
                errorBanner.setVisible(false);
            }
            sevRow.revalidate();
            revalidate();
            repaint();
        }

        private JPanel row() {
            JPanel p = new JPanel();
            p.setOpaque(false);
            p.setLayout(new BoxLayout(p, BoxLayout.X_AXIS));
            p.setAlignmentX(LEFT_ALIGNMENT);
            p.setBorder(new EmptyBorder(3, 0, 3, 0));
            return p;
        }
        private JComponent leftWrap(JComponent c) {
            JPanel p = new JPanel(new BorderLayout());
            p.setOpaque(false);
            p.setAlignmentX(LEFT_ALIGNMENT);
            p.add(c, BorderLayout.WEST);
            p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
            return p;
        }
        private JComponent tile(JLabel value, String label) {
            JPanel t = new JPanel();
            t.setLayout(new BoxLayout(t, BoxLayout.Y_AXIS));
            t.setBackground(new Color(0xf8, 0xfa, 0xfc));
            t.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(new Color(0xe2, 0xe8, 0xf0)),
                    new EmptyBorder(4, 10, 4, 10)));
            value.setFont(value.getFont().deriveFont(Font.BOLD, 18f));
            value.setForeground(new Color(0x1e, 0x29, 0x3b));
            value.setAlignmentX(CENTER_ALIGNMENT);
            JLabel l = new JLabel(label.toUpperCase());
            l.setForeground(new Color(0x64, 0x74, 0x8b));
            l.setFont(l.getFont().deriveFont(9f));
            l.setAlignmentX(CENTER_ALIGNMENT);
            t.add(value); t.add(l);
            JPanel pad = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            pad.setOpaque(false);
            pad.add(t);
            pad.setBorder(new EmptyBorder(0, 0, 0, 8));
            return pad;
        }
    }

    // ---------------------------------------------------------------- utils

    static Color blend(Color a, Color b, float t) {
        return new Color(
                Math.round(a.getRed() * (1 - t) + b.getRed() * t),
                Math.round(a.getGreen() * (1 - t) + b.getGreen() * t),
                Math.round(a.getBlue() * (1 - t) + b.getBlue() * t));
    }
    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static String firstNonEmpty(String... vs) {
        for (String v : vs) if (v != null && !v.isEmpty()) return v;
        return "";
    }
    static Double toDouble(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        if (o != null) { try { return Double.parseDouble(String.valueOf(o)); } catch (Exception ignore) {} }
        return null;
    }
}
