package ai.insomnia.zap;

import org.parosproxy.paros.extension.AbstractPanel;
import org.parosproxy.paros.network.HttpMessage;
import org.zaproxy.zap.utils.ThreadUtils;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The "Insomnia" results tab (a ZAP status/work panel). Three stacked regions:
 *   1. Connection bar  — endpoint + API key + Connect + status + balance.
 *   2. Split body      — left: searchable tool list; right: params form + Run.
 *   3. Results         — cleaned console output of the last tool call.
 *
 * All MCP HTTP runs on a background thread; every Swing mutation is marshalled
 * back to the EDT via {@link ThreadUtils#invokeLater} (ZAP's EDT rule).
 */
public final class InsomniaResultsPanel extends AbstractPanel {

    static final Color ACCENT = new Color(0x7c, 0x3a, 0xed);
    static final Color MUTED  = new Color(0x64, 0x74, 0x8b);
    static final Color OK_FG  = new Color(0x16, 0xa3, 0x4a);
    static final Color ERR_FG = new Color(0xdc, 0x26, 0x26);
    static final Color WARN_FG = new Color(0xb4, 0x53, 0x09);
    static final Color INFO_FG = new Color(0x25, 0x63, 0xeb);

    private final McpClient client;
    private final AlertSink alertSink;
    private final java.util.function.BiConsumer<String, String> onPersist;
    private final java.util.function.Consumer<String> log;

    private final JTextField endpointField = new JTextField(28);
    private final JPasswordField apiKeyField = new JPasswordField(24);
    private final JLabel statusLabel = new JLabel("Not connected");
    private final JLabel balanceLabel = new JLabel(" ");

    private final DefaultListModel<ToolDef> toolModel = new DefaultListModel<>();
    private final JList<ToolDef> toolList = new JList<>(toolModel);
    private final JTextField toolSearch = new JTextField();
    private List<ToolDef> allTools = new ArrayList<>();

    private final JPanel paramsPanel = new JPanel();
    private final Map<String, JComponent> paramInputs = new LinkedHashMap<>();
    private ToolDef currentTool;
    private final JLabel toolHeading = new JLabel("Select a tool");
    private final JTextArea toolDescArea = new JTextArea(3, 36);

    private RequestAdapter.Extracted loadedRequest;
    private HttpMessage loadedMessage;
    private final JLabel loadedRequestLabel = new JLabel("No request loaded");

    private final JTextArea resultsArea = new JTextArea();
    private final ResultVizPanel vizPanel = new ResultVizPanel();
    private final JTabbedPane resultTabs = new JTabbedPane();
    private final JButton runButton = new JButton("Run tool");
    private final JCheckBox importAlerts =
            new JCheckBox("Import findings into ZAP's Alerts tab", true);

    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel progressLabel = new JLabel(" ");
    private volatile Thread activeJobThread;
    private volatile boolean cancelJob;

    public InsomniaResultsPanel(McpClient client, AlertSink alertSink,
                                java.util.function.BiConsumer<String, String> onPersist,
                                java.util.function.Consumer<String> log) {
        this.client = client;
        this.alertSink = alertSink;
        this.onPersist = onPersist;
        this.log = log == null ? m -> {} : log;

        setName("Insomnia");
        setLayout(new BorderLayout(6, 6));
        setBorder(new EmptyBorder(8, 8, 8, 8));

        JPanel north = new JPanel(new BorderLayout(0, 4));
        north.add(buildHeader(), BorderLayout.NORTH);
        north.add(buildConnectionBar(), BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        JSplitPane vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT, buildMainSplit(), buildResults());
        vertical.setResizeWeight(0.6);
        vertical.setBorder(null);
        add(vertical, BorderLayout.CENTER);
    }

    // ---------------------------------------------------------------- UI build

    private JComponent buildHeader() {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        JLabel title = new JLabel("Insomnia  (MCP)");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
        title.setForeground(ACCENT);
        header.add(title);
        JLabel sub = new JLabel("— send captured requests to the Insomnia offensive toolkit");
        sub.setForeground(MUTED);
        header.add(sub);
        return header;
    }

    private JComponent buildConnectionBar() {
        JPanel bar = new JPanel(new GridBagLayout());
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 4, 2, 4);
        c.anchor = GridBagConstraints.WEST;
        c.gridy = 0;

        c.gridx = 0; bar.add(new JLabel("MCP endpoint:"), c);
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL; bar.add(endpointField, c);
        c.weightx = 0; c.fill = GridBagConstraints.NONE;
        c.gridx = 2; bar.add(new JLabel("API key:"), c);
        c.gridx = 3; bar.add(apiKeyField, c);

        JButton save = new JButton("Save");
        save.addActionListener(e -> saveSettings());
        c.gridx = 4; bar.add(save, c);
        JButton connect = new JButton("Connect / Refresh");
        connect.addActionListener(e -> connectAsync(null));
        c.gridx = 5; bar.add(connect, c);

        c.gridx = 0; c.gridy = 1; c.gridwidth = 6; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        JLabel hint = new JLabel("Cloud: https://mcp.insom.ai/mcp + your insom_ key   ·   "
                + "Local: http://127.0.0.1:8765/mcp (key optional)");
        hint.setForeground(new Color(0x94, 0xa3, 0xb8));
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        bar.add(hint, c);
        c.gridy = 2; statusLabel.setForeground(MUTED); bar.add(statusLabel, c);
        c.gridy = 3; balanceLabel.setForeground(OK_FG); bar.add(balanceLabel, c);
        return bar;
    }

    private JComponent buildMainSplit() {
        JPanel left = new JPanel(new BorderLayout(4, 4));
        JPanel searchRow = new JPanel(new BorderLayout(4, 0));
        searchRow.add(new JLabel("Filter:"), BorderLayout.WEST);
        searchRow.add(toolSearch, BorderLayout.CENTER);
        left.add(searchRow, BorderLayout.NORTH);
        toolList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        toolList.setCellRenderer(new ToolCellRenderer());
        toolList.addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) onToolSelected(toolList.getSelectedValue()); });
        left.add(new JScrollPane(toolList), BorderLayout.CENTER);
        left.setPreferredSize(new Dimension(300, 360));
        toolSearch.getDocument().addDocumentListener(new SimpleDocListener(this::applyFilter));

        JPanel right = new JPanel(new BorderLayout(6, 6));
        JPanel header = new JPanel(new BorderLayout(4, 4));
        toolHeading.setFont(toolHeading.getFont().deriveFont(Font.BOLD, 14f));
        header.add(toolHeading, BorderLayout.NORTH);
        toolDescArea.setEditable(false); toolDescArea.setLineWrap(true); toolDescArea.setWrapStyleWord(true);
        toolDescArea.setOpaque(false); toolDescArea.setBorder(new EmptyBorder(2, 0, 2, 0));
        header.add(toolDescArea, BorderLayout.CENTER);
        right.add(header, BorderLayout.NORTH);

        paramsPanel.setLayout(new BoxLayout(paramsPanel, BoxLayout.Y_AXIS));
        JScrollPane paramScroll = new JScrollPane(paramsPanel);
        paramScroll.setBorder(BorderFactory.createTitledBorder("Parameters"));
        right.add(paramScroll, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(4, 4));
        loadedRequestLabel.setForeground(INFO_FG);
        JPanel reqRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        reqRow.add(loadedRequestLabel);
        JButton clearReq = new JButton("Clear");
        clearReq.addActionListener(e -> { loadedRequest = null; loadedMessage = null; loadedRequestLabel.setText("No request loaded"); });
        reqRow.add(clearReq);
        south.add(reqRow, BorderLayout.NORTH);
        JPanel runRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        runRow.add(importAlerts);
        runButton.addActionListener(e -> runCurrentToolAsync());
        runButton.setEnabled(false);
        runRow.add(runButton);
        south.add(runRow, BorderLayout.SOUTH);
        right.add(south, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.33);
        return split;
    }

    private JComponent buildResults() {
        JPanel p = new JPanel(new BorderLayout(4, 4));
        resultsArea.setEditable(false);
        resultsArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane sp = new JScrollPane(resultsArea);
        // Rich VISUALIZATION (live scan strip, severity bar, finding cards, port
        // table) + a RAW log tab. Viz is the default view.
        resultTabs.addTab("Visualization", vizPanel);
        resultTabs.addTab("Raw log", sp);
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        top.add(new JLabel("Result:"));
        JButton clear = new JButton("Clear");
        clear.addActionListener(e -> { resultsArea.setText(""); vizPanel.clear(); });
        top.add(clear);
        JButton copy = new JButton("Copy log");
        copy.addActionListener(e -> { resultsArea.selectAll(); resultsArea.copy(); resultsArea.select(0, 0); });
        top.add(copy);
        p.add(top, BorderLayout.NORTH);
        p.add(resultTabs, BorderLayout.CENTER);

        JPanel progress = new JPanel(new BorderLayout(6, 0));
        progress.setBorder(new EmptyBorder(4, 2, 0, 2));
        progressBar.setStringPainted(true);
        progressBar.setVisible(false);
        progressBar.setPreferredSize(new Dimension(220, 18));
        progressLabel.setForeground(MUTED);
        progress.add(progressLabel, BorderLayout.CENTER);
        JPanel pr = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        pr.add(progressBar);
        JButton stop = new JButton("Stop polling");
        stop.addActionListener(e -> cancelJob = true);
        pr.add(stop);
        progress.add(pr, BorderLayout.EAST);
        p.add(progress, BorderLayout.SOUTH);
        return p;
    }

    // ---------------------------------------------------------------- settings

    public void setEndpoint(String ep) { endpointField.setText(ep); }
    public void setApiKey(String key) { apiKeyField.setText(key); }
    private String currentEndpoint() { return endpointField.getText().trim(); }
    private String currentApiKey() { return new String(apiKeyField.getPassword()).trim(); }

    public boolean serverHasTool(String name) {
        if (allTools == null || allTools.isEmpty()) return true;
        for (ToolDef t : allTools) if (t.name.equals(name)) return true;
        return false;
    }

    private void saveSettings() {
        String endpoint = McpClient.normalizeEndpoint(currentEndpoint());
        String apiKey = currentApiKey();
        endpointField.setText(endpoint);
        client.configure(endpoint, apiKey);
        onPersist.accept(endpoint, apiKey);
        setStatus("Settings saved — " + endpoint + (apiKey.isEmpty() ? " (local/no-auth)" : " (key set)"), INFO_FG);
    }

    // ---------------------------------------------------------------- connect

    private void connectAsync(Runnable after) {
        String endpoint = McpClient.normalizeEndpoint(currentEndpoint());
        String apiKey = currentApiKey();
        endpointField.setText(endpoint);
        client.configure(endpoint, apiKey);
        onPersist.accept(endpoint, apiKey);
        setStatus("Connecting to " + endpoint + " …", Color.GRAY);
        new Thread(() -> {
            try {
                client.ensureInitialized();
                List<ToolDef> tools = client.listTools();
                ThreadUtils.invokeLater(() -> {
                    allTools = tools;
                    applyFilter();
                    setStatus("Connected — " + tools.size() + " tools  (protocol "
                            + client.negotiatedProtocol() + ")", OK_FG);
                    if (after != null) after.run();
                });
                refreshBalanceAsync();
            } catch (Exception ex) {
                String msg = ex.getMessage();
                ThreadUtils.invokeLater(() -> setStatus("Connection failed: " + msg, ERR_FG));
                log.accept("[insomnia] connect failed: " + ex);
            }
        }, "insomnia-connect").start();
    }

    private void refreshBalanceAsync() {
        new Thread(() -> {
            try {
                ToolCallResult r = client.callTool("insomnia_billing", Json.obj("action", "status"));
                Object parsed;
                try {
                    int s = r.text.indexOf('{');
                    parsed = Json.parse(r.text.substring(Math.max(0, s)));
                } catch (Exception e) { return; }
                if (!(parsed instanceof Map)) return;
                Map<?, ?> m = (Map<?, ?>) parsed;
                boolean billingEnabled = Boolean.TRUE.equals(m.get("billing_enabled"));
                Object acctO = m.get("account");
                if (!(acctO instanceof Map)) return;
                Map<?, ?> a = (Map<?, ?>) acctO;
                String tier = a.get("tier") == null ? "" : String.valueOf(a.get("tier"));
                String txt;
                if (!billingEnabled) {
                    txt = tier + " · unmetered (local)";
                } else {
                    Object cr = a.get("credits_remaining");
                    txt = tier + " · " + (cr == null ? "?" : String.valueOf(cr)) + " credits";
                }
                final String f = txt;
                ThreadUtils.invokeLater(() -> balanceLabel.setText(f));
            } catch (Exception ignore) { /* best-effort */ }
        }, "insomnia-balance").start();
    }

    // ---------------------------------------------------------------- tool list

    private void applyFilter() {
        String q = toolSearch.getText().trim().toLowerCase();
        toolModel.clear();
        for (ToolDef t : allTools) {
            if (q.isEmpty() || t.name.toLowerCase().contains(q) || t.description.toLowerCase().contains(q)) {
                toolModel.addElement(t);
            }
        }
    }

    private void onToolSelected(ToolDef tool) {
        this.currentTool = tool;
        if (tool == null) {
            toolHeading.setText("Select a tool");
            toolDescArea.setText("");
            paramsPanel.removeAll(); paramsPanel.revalidate(); paramsPanel.repaint();
            runButton.setEnabled(false);
            return;
        }
        toolHeading.setText(tool.name);
        toolDescArea.setText(tool.description == null ? "" : tool.description.strip());
        toolDescArea.setCaretPosition(0);
        rebuildParamsForm(tool, loadedRequest);
        runButton.setEnabled(true);
    }

    private static final java.util.Set<String> ADVANCED_HINTS = java.util.Set.of(
            "timing", "threads", "timeout", "concurrency", "rate", "delay", "retries",
            "top", "udp", "proxy", "user_agent", "verbose", "debug", "fmt", "format",
            "output", "report", "background", "insecure", "follow_redirects", "max_depth", "depth", "limit");

    private void rebuildParamsForm(ToolDef tool, RequestAdapter.Extracted req) {
        paramsPanel.removeAll();
        paramInputs.clear();
        Map<String, Object> prefill = (req != null) ? RequestAdapter.buildArgs(tool, req) : Map.of();
        if (tool.params.isEmpty()) {
            JLabel none = new JLabel("No parameters needed — just click Run.");
            none.setForeground(MUTED);
            none.setBorder(new EmptyBorder(8, 6, 8, 6));
            none.setAlignmentX(Component.LEFT_ALIGNMENT);
            paramsPanel.add(none);
            paramsPanel.revalidate(); paramsPanel.repaint();
            return;
        }
        List<ToolDef.Param> essential = new ArrayList<>();
        List<ToolDef.Param> advanced = new ArrayList<>();
        for (ToolDef.Param p : tool.params) {
            boolean prefilled = prefill.get(p.name) != null;
            boolean primary = p.name.equalsIgnoreCase("target") || p.name.equalsIgnoreCase("url") || p.name.equalsIgnoreCase("host");
            boolean adv = !p.required && !prefilled && !primary && ADVANCED_HINTS.contains(p.name.toLowerCase());
            (adv ? advanced : essential).add(p);
        }
        if (essential.isEmpty() && !advanced.isEmpty()) essential.add(advanced.remove(0));
        JPanel essGrid = fieldGrid(essential, prefill);
        essGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
        paramsPanel.add(essGrid);
        if (!advanced.isEmpty()) {
            final JPanel advGrid = fieldGrid(advanced, prefill);
            advGrid.setVisible(false);
            advGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
            final JButton toggle = new JButton("▸ Advanced (" + advanced.size() + ")");
            toggle.setAlignmentX(Component.LEFT_ALIGNMENT);
            toggle.setBorderPainted(false); toggle.setContentAreaFilled(false);
            toggle.setForeground(ACCENT); toggle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            toggle.addActionListener(e -> {
                boolean show = !advGrid.isVisible();
                advGrid.setVisible(show);
                toggle.setText((show ? "▾" : "▸") + " Advanced (" + advanced.size() + ")");
                paramsPanel.revalidate(); paramsPanel.repaint();
            });
            paramsPanel.add(Box.createVerticalStrut(6));
            paramsPanel.add(toggle);
            paramsPanel.add(advGrid);
        }
        paramsPanel.add(Box.createVerticalGlue());
        paramsPanel.revalidate(); paramsPanel.repaint();
    }

    private JPanel fieldGrid(List<ToolDef.Param> params, Map<String, Object> prefill) {
        JPanel grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(5, 4, 5, 6);
        c.anchor = GridBagConstraints.WEST;
        int row = 0;
        for (ToolDef.Param p : params) {
            c.gridx = 0; c.gridy = row; c.weightx = 0; c.fill = GridBagConstraints.NONE;
            JLabel lab = new JLabel(prettyLabel(p.name));
            if (p.required) lab.setForeground(WARN_FG);
            if (p.description != null && !p.description.isEmpty()) lab.setToolTipText(p.description);
            grid.add(lab, c);
            c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
            JComponent input = buildInput(p, prefill.get(p.name));
            paramInputs.put(p.name, input);
            grid.add(input, c);
            row++;
        }
        return grid;
    }

    private static String prettyLabel(String name) {
        if (name == null || name.isEmpty()) return name;
        String s = name.replace('_', ' ').trim();
        java.util.Map<String, String> acr = java.util.Map.of(
                "url", "URL", "uri", "URI", "api", "API", "ip", "IP",
                "dns", "DNS", "id", "ID", "tls", "TLS", "ssl", "SSL");
        String low = s.toLowerCase();
        if (acr.containsKey(low)) return acr.get(low);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private JComponent buildInput(ToolDef.Param p, Object prefill) {
        Object v = prefill != null ? prefill : p.defaultValue;
        if (p.isBoolean()) {
            JCheckBox cb = new JCheckBox();
            cb.setOpaque(false);
            cb.setSelected(Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v)));
            return cb;
        }
        if (p.hasEnum()) {
            JComboBox<String> combo = new JComboBox<>();
            if (!p.required) combo.addItem("");
            for (String opt : p.enumValues) combo.addItem(opt);
            combo.setSelectedItem(v == null ? "" : String.valueOf(v));
            return combo;
        }
        String name = p.name.toLowerCase();
        boolean multiline = name.equals("headers") || name.equals("body") || name.equals("data")
                || name.equals("extra_args") || name.equals("modules");
        String initial = v == null ? "" : String.valueOf(v);
        if (multiline) {
            JTextArea ta = new JTextArea(initial, 3, 26);
            ta.setLineWrap(true);
            JScrollPane sp = new JScrollPane(ta);
            sp.putClientProperty("insomnia.textarea", ta);
            return sp;
        }
        return new JTextField(initial, 22);
    }

    // ---------------------------------------------------------------- run

    private Map<String, Object> collectArgs() {
        Map<String, Object> args = new LinkedHashMap<>();
        if (currentTool == null) return args;
        for (ToolDef.Param p : currentTool.params) {
            Object val = readInput(paramInputs.get(p.name), p);
            if (val == null) continue;
            if (val instanceof String && ((String) val).isEmpty() && !p.required) continue;
            args.put(p.name, val);
        }
        return args;
    }

    private Object readInput(JComponent comp, ToolDef.Param p) {
        if (comp instanceof JCheckBox) return ((JCheckBox) comp).isSelected();
        String text;
        if (comp instanceof JComboBox) {
            Object sel = ((JComboBox<?>) comp).getSelectedItem();
            text = sel == null ? "" : String.valueOf(sel);
        } else if (comp instanceof JScrollPane) {
            Object ta = ((JScrollPane) comp).getClientProperty("insomnia.textarea");
            text = (ta instanceof JTextArea) ? ((JTextArea) ta).getText() : "";
        } else if (comp instanceof JTextField) {
            text = ((JTextField) comp).getText();
        } else {
            text = "";
        }
        if (text == null) text = "";
        if (text.isEmpty()) return p.required ? "" : null;
        if (p.isNumeric()) {
            try {
                if ("integer".equals(p.type)) return Long.parseLong(text.trim());
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException nfe) { return text; }
        }
        return text;
    }

    private void runCurrentToolAsync() {
        if (currentTool == null) return;
        final ToolDef tool = currentTool;
        final Map<String, Object> args = collectArgs();
        List<String> missing = new ArrayList<>();
        for (ToolDef.Param p : tool.params) {
            if (p.required) {
                Object v = args.get(p.name);
                if (v == null || (v instanceof String && ((String) v).isEmpty())) missing.add(p.name);
            }
        }
        if (!missing.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Fill required parameter(s): " + String.join(", ", missing),
                    "Missing parameters", JOptionPane.WARNING_MESSAGE);
            return;
        }
        appendResult("\n▶ " + tool.name + "  " + Json.write(args) + "\n");
        runButton.setEnabled(false);
        setStatus("Running " + tool.name + " …", Color.GRAY);
        final HttpMessage src = loadedMessage;
        final String baseUrl = loadedRequest != null ? loadedRequest.url : null;
        cancelJob = false;

        activeJobThread = new Thread(() -> {
            try {
                client.configure(McpClient.normalizeEndpoint(currentEndpoint()), currentApiKey());
                ToolCallResult r = client.callTool(tool.name, args);
                String jobId = McpClient.detectJobId(r.text);
                if (jobId != null && !r.isError) {
                    ThreadUtils.invokeLater(() -> {
                        appendResult("… started background job " + jobId + " — polling for progress\n");
                        showProgress(true);
                        vizPanel.startLive(tool.name);   // mount the live scan viz
                    });
                    pollJobLoop(tool, jobId, src, baseUrl);
                    return;
                }
                final String text = r.text;
                final boolean err = r.isError;
                ThreadUtils.invokeLater(() -> {
                    runButton.setEnabled(true);
                    appendResult("\n── " + tool.name + " ──\n" + OutputFormatter.clean(text) + "\n");
                    finalizeResult(tool, text, err, src, baseUrl, null);
                });
            } catch (Exception ex) {
                final String msg = ex.getMessage();
                ThreadUtils.invokeLater(() -> {
                    runButton.setEnabled(true);
                    appendResult("[error] " + msg + "\n");
                    setStatus(tool.name + " failed: " + msg, ERR_FG);
                });
                log.accept("[insomnia] tool call failed: " + ex);
            }
        }, "insomnia-run");
        activeJobThread.start();
    }

    /** Poll a backgrounded job on this worker thread; marshal UI to the EDT. */
    private void pollJobLoop(ToolDef tool, String jobId, HttpMessage src, String baseUrl) {
        int polls = 0;
        try {
            while (true) {
                if (cancelJob) {
                    ThreadUtils.invokeLater(() -> {
                        showProgress(false);
                        runButton.setEnabled(true);
                        setStatus(tool.name + " — polling stopped (job may still run on server).", WARN_FG);
                    });
                    return;
                }
                McpClient.JobSnapshot snap = client.pollJob(jobId);
                polls++;
                StringBuilder line = new StringBuilder(InsomniaResultsPanel.friendlyShort(tool.name) + " — " + snap.state);
                if (snap.elapsedS != null) line.append("  ·  ").append(Math.round(snap.elapsedS)).append("s");
                if (snap.progress != null && !snap.progress.isEmpty()) line.append("  ·  ").append(snap.progress);
                else if (snap.lastActivity != null && !snap.lastActivity.isEmpty()) line.append("  ·  ").append(snap.lastActivity);
                final String text = line.toString();
                final Integer pct = snap.percent != null ? (int) Math.round(snap.percent) : null;
                final McpClient.JobSnapshot liveSnap = snap;
                ThreadUtils.invokeLater(() -> {
                    vizPanel.updateLive(liveSnap);   // feed the rich live scan viz
                    progressLabel.setText(text);
                    if (pct != null && pct >= 0 && pct <= 100) {
                        progressBar.setIndeterminate(false); progressBar.setValue(pct); progressBar.setString(pct + "%");
                    } else {
                        progressBar.setIndeterminate(true); progressBar.setString(null);
                    }
                });
                if (snap.isTerminal()) {
                    final String out = snap.result != null ? snap.result
                            : (snap.error != null ? "[job " + snap.state + "] " + snap.error : "[job " + snap.state + "]");
                    final boolean err = "failed".equals(snap.state) || "timed_out".equals(snap.state);
                    final Double dur = snap.elapsedS;
                    ThreadUtils.invokeLater(() -> {
                        showProgress(false);
                        vizPanel.endLive();
                        runButton.setEnabled(true);
                        appendResult("\n── " + tool.name + " ──\n" + OutputFormatter.clean(out) + "\n");
                        finalizeResult(tool, out, err, src, baseUrl, dur);
                    });
                    return;
                }
                Thread.sleep(Math.min(5000L, 1500L + polls * 250L));
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            final String msg = ex.getMessage();
            ThreadUtils.invokeLater(() -> {
                showProgress(false);
                runButton.setEnabled(true);
                appendResult("[error polling job] " + msg + "\n");
                setStatus(tool.name + " job poll failed: " + msg, ERR_FG);
            });
        }
    }

    private void finalizeResult(ToolDef tool, String text, boolean isError, HttpMessage src,
                                String baseUrl, Double durationS) {
        // Render the rich visualization (findings cards / severity bar / port table).
        java.util.List<Map<String, Object>> findings = alertSink.extractFindings(text);
        java.util.List<OutputFormatter.Port> ports = findings.isEmpty()
                ? OutputFormatter.parsePorts(text) : java.util.List.of();
        String target = baseUrl != null ? baseUrl : (loadedRequest != null ? loadedRequest.url : null);
        vizPanel.showResult(tool.name, target, durationS, findings, ports,
                OutputFormatter.clean(text), isError);
        resultTabs.setSelectedIndex(0);

        if (isError) { setStatus(tool.name + " returned an error result.", WARN_FG); return; }
        if (importAlerts.isSelected() && !findings.isEmpty()) {
            try {
                AlertSink.Ingested ing = alertSink.ingest(text, src, baseUrl);
                if (ing.count > 0) {
                    appendResult("✓ " + ing.note + "\n");
                    setStatus(tool.name + " completed — " + ing.note, OK_FG);
                    return;
                }
            } catch (Exception ex) {
                log.accept("[insomnia] alert import error: " + ex.getMessage());
            }
        }
        setStatus(tool.name + " completed — " + OutputFormatter.summarize(OutputFormatter.clean(text), 0), OK_FG);
    }

    private void showProgress(boolean on) {
        progressBar.setVisible(on);
        progressBar.setIndeterminate(on);
        if (!on) progressLabel.setText(" ");
    }

    // -------------------------------------------- external entry points (menu)

    public void loadMessage(HttpMessage msg) {
        this.loadedMessage = msg;
        this.loadedRequest = RequestAdapter.extract(msg);
        ThreadUtils.invokeLater(() -> {
            loadedRequestLabel.setText("Loaded: " + loadedRequest.method + " " + truncate(loadedRequest.url, 64));
            if (allTools.isEmpty()) connectAsync(null);
            if (currentTool != null) rebuildParamsForm(currentTool, loadedRequest);
        });
    }

    public void sendToTool(String toolName, HttpMessage msg, boolean run) {
        this.loadedMessage = msg;
        this.loadedRequest = RequestAdapter.extract(msg);
        ThreadUtils.invokeLater(() -> {
            loadedRequestLabel.setText("Loaded: " + loadedRequest.method + " " + truncate(loadedRequest.url, 64));
            if (allTools.isEmpty()) connectAsync(() -> selectToolAndMaybeRun(toolName, run));
            else selectToolAndMaybeRun(toolName, run);
        });
    }

    private void selectToolAndMaybeRun(String toolName, boolean run) {
        ToolDef found = null;
        for (ToolDef t : allTools) if (t.name.equals(toolName)) { found = t; break; }
        if (found == null) {
            setStatus("\"" + friendlyShort(toolName) + "\" isn't available on this server ("
                    + allTools.size() + " tools loaded) — it may be local-only. "
                    + "Pick another tool from the list; your request is loaded.", WARN_FG);
            return;
        }
        toolSearch.setText("");
        applyFilter();
        toolList.setSelectedValue(found, true);
        onToolSelected(found);
        if (run) runCurrentToolAsync();
    }

    // ---------------------------------------------------------------- helpers

    static String friendlyShort(String toolName) {
        if (toolName == null) return "";
        return toolName.startsWith("insomnia_") ? toolName.substring("insomnia_".length()) : toolName;
    }

    private void setStatus(String msg, Color color) {
        ThreadUtils.invokeLater(() -> { statusLabel.setText(msg); statusLabel.setForeground(color); });
    }

    private void appendResult(String text) {
        ThreadUtils.invokeLater(() -> {
            resultsArea.append(text);
            resultsArea.setCaretPosition(resultsArea.getDocument().getLength());
        });
    }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    // Minimal DocumentListener that runs a Runnable on any change.
    private static final class SimpleDocListener implements javax.swing.event.DocumentListener {
        private final Runnable r;
        SimpleDocListener(Runnable r) { this.r = r; }
        public void insertUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
        public void removeUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
        public void changedUpdate(javax.swing.event.DocumentEvent e) { r.run(); }
    }

    /** Two-line tool cell (bold name over muted description), plain-text (theme-proof). */
    private static final class ToolCellRenderer implements ListCellRenderer<Object> {
        private static final Color DESC_FG = new Color(0x64, 0x74, 0x8b);
        private final JPanel panel = new JPanel();
        private final JLabel nameLabel = new JLabel();
        private final JLabel descLabel = new JLabel();
        ToolCellRenderer() {
            panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
            panel.setBorder(new EmptyBorder(3, 6, 3, 6));
            nameLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            descLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            Font base = nameLabel.getFont();
            if (base != null) {
                nameLabel.setFont(base.deriveFont(Font.BOLD));
                descLabel.setFont(base.deriveFont(base.getSize2D() - 1f));
            }
            panel.add(nameLabel);
            panel.add(descLabel);
        }
        @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                boolean isSelected, boolean cellHasFocus) {
            String name = "", desc = "";
            if (value instanceof ToolDef) { ToolDef t = (ToolDef) value; name = t.name; desc = t.shortDescription(); }
            else if (value != null) name = String.valueOf(value);
            nameLabel.setText(name);
            descLabel.setText(desc);
            descLabel.setVisible(!desc.isEmpty());
            Color bg = isSelected ? list.getSelectionBackground() : list.getBackground();
            Color fg = isSelected ? list.getSelectionForeground() : list.getForeground();
            panel.setOpaque(true);
            panel.setBackground(bg);
            nameLabel.setForeground(fg);
            descLabel.setForeground(isSelected ? fg : DESC_FG);
            panel.setToolTipText(desc.isEmpty() ? null : desc);
            return panel;
        }
    }
}
