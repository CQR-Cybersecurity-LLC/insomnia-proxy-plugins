package ai.insomnia.burp;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.http.message.HttpRequestResponse;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * The "Insomnia" suite tab. Three stacked regions:
 *   1. Connection bar  — endpoint + API key + Connect/Refresh + status.
 *   2. Split body      — left: searchable tool list; right: params form +
 *                        loaded-request preview + Run button.
 *   3. Results         — console output of the last tool call.
 */
public final class InsomniaPanel extends JPanel {

    // Shared palette (kept in one place so the tab reads as one design system).
    static final Color ACCENT = new Color(0x7c, 0x3a, 0xed);   // Insomnia purple
    static final Color MUTED  = new Color(0x64, 0x74, 0x8b);   // slate-500
    static final Color OK_FG  = new Color(0x16, 0xa3, 0x4a);
    static final Color ERR_FG = new Color(0xdc, 0x26, 0x26);
    static final Color WARN_FG = new Color(0xb4, 0x53, 0x09);
    static final Color INFO_FG = new Color(0x25, 0x63, 0xeb);

    private final MontoyaApi api;
    private final McpClient client;
    private final BiConsumer<String, String> onPersist;

    // connection
    private final JTextField endpointField = new JTextField(32);
    private final JPasswordField apiKeyField = new JPasswordField(28);
    private final JLabel statusLabel = new JLabel("Not connected");
    private final JLabel balanceLabel = new JLabel(" ");

    // tool list
    private final DefaultListModel<ToolDef> toolModel = new DefaultListModel<>();
    private final JList<ToolDef> toolList = new JList<>(toolModel);
    private final JTextField toolSearch = new JTextField();
    private List<ToolDef> allTools = new ArrayList<>();

    // params form
    private final JPanel paramsPanel = new JPanel();
    private final Map<String, JComponent> paramInputs = new LinkedHashMap<>();
    private ToolDef currentTool;
    private final JLabel toolHeading = new JLabel("Select a tool");
    private final JTextArea toolDescArea = new JTextArea(3, 40);

    // loaded request preview
    private RequestAdapter.Extracted loadedRequest;
    private final JLabel loadedRequestLabel = new JLabel("No request loaded");

    // results
    private final JTextArea resultsArea = new JTextArea();
    private final ResultVizPanel vizPanel = new ResultVizPanel();
    private final JTabbedPane resultTabs = new JTabbedPane();
    private final JButton runButton = new JButton("Run tool");

    // progress (for long/backgrounded tools that return a job_id)
    private final JProgressBar progressBar = new JProgressBar();
    private final JLabel progressLabel = new JLabel(" ");
    private volatile SwingWorker<?, ?> activeJobWorker;

    // findings import (scan results -> Burp Issues/Vulnerability tab)
    private final FindingsSink findingsSink;
    private final JCheckBox importFindingsCheck =
            new JCheckBox("Import findings into Burp's Issues (Vulnerability) tab", true);

    public InsomniaPanel(MontoyaApi api, McpClient client, BiConsumer<String, String> onPersist) {
        super(new BorderLayout(8, 8));
        this.api = api;
        this.client = client;
        this.onPersist = onPersist;
        this.findingsSink = new FindingsSink(api);
        setBorder(new EmptyBorder(10, 10, 10, 10));

        JPanel north = new JPanel(new BorderLayout(0, 6));
        north.add(buildHeader(), BorderLayout.NORTH);
        north.add(buildConnectionBar(), BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        JSplitPane vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                buildMainSplit(), buildResults());
        vertical.setResizeWeight(0.62);
        vertical.setBorder(null);
        add(vertical, BorderLayout.CENTER);
    }

    // ---------------------------------------------------------------- UI build

    /** Branded header row: the Insomnia moon icon + title (Burp owns the tab
     *  label, so this is where our logo lives). */
    private JComponent buildHeader() {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        JLabel logo = new JLabel(new InsomniaIcon(22));
        header.add(logo);
        JLabel title = new JLabel("Insomnia  (MCP)");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
        title.setForeground(new Color(0x7c, 0x3a, 0xed));
        header.add(title);
        JLabel sub = new JLabel("— send captured requests to the Insomnia offensive toolkit");
        sub.setForeground(new Color(0x64, 0x74, 0x8b));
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
        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        bar.add(endpointField, c);
        c.weightx = 0; c.fill = GridBagConstraints.NONE;

        c.gridx = 2; bar.add(new JLabel("API key (Bearer):"), c);
        c.gridx = 3; bar.add(apiKeyField, c);

        JButton save = new JButton("Save settings");
        save.setToolTipText("Persist the MCP endpoint + API key across Burp restarts");
        save.addActionListener(e -> saveSettings());
        c.gridx = 4; bar.add(save, c);

        JButton connect = new JButton("Connect / Refresh tools");
        connect.addActionListener(e -> connectAsync());
        c.gridx = 5; bar.add(connect, c);

        // Second row: a hint line about local vs cloud usage.
        c.gridx = 0; c.gridy = 1; c.gridwidth = 6; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        JLabel hint = new JLabel("Cloud: https://mcp.insom.ai/mcp + your insom_ key  ·  "
                + "Local Insomnia: http://127.0.0.1:8765/mcp (key optional)");
        hint.setForeground(new Color(0x94, 0xa3, 0xb8));
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        bar.add(hint, c);

        c.gridx = 0; c.gridy = 2; c.gridwidth = 6; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        statusLabel.setForeground(new Color(0x64, 0x74, 0x8b));
        bar.add(statusLabel, c);

        c.gridx = 0; c.gridy = 3; c.gridwidth = 6; c.fill = GridBagConstraints.HORIZONTAL; c.weightx = 1;
        balanceLabel.setForeground(new Color(0x16, 0xa3, 0x4a));
        bar.add(balanceLabel, c);

        return bar;
    }

    private JComponent buildMainSplit() {
        // LEFT: searchable tool list
        JPanel left = new JPanel(new BorderLayout(4, 4));
        JPanel searchRow = new JPanel(new BorderLayout(4, 0));
        searchRow.add(new JLabel("Filter:"), BorderLayout.WEST);
        searchRow.add(toolSearch, BorderLayout.CENTER);
        left.add(searchRow, BorderLayout.NORTH);

        toolList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        toolList.setCellRenderer(new ToolCellRenderer());
        toolList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) onToolSelected(toolList.getSelectedValue());
        });
        left.add(new JScrollPane(toolList), BorderLayout.CENTER);
        left.setPreferredSize(new Dimension(320, 400));

        toolSearch.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { applyFilter(); }
            public void removeUpdate(DocumentEvent e) { applyFilter(); }
            public void changedUpdate(DocumentEvent e) { applyFilter(); }
        });

        // RIGHT: tool heading + desc + params + loaded request + run
        JPanel right = new JPanel(new BorderLayout(6, 6));

        JPanel header = new JPanel(new BorderLayout(4, 4));
        toolHeading.setFont(toolHeading.getFont().deriveFont(Font.BOLD, 14f));
        header.add(toolHeading, BorderLayout.NORTH);
        toolDescArea.setEditable(false);
        toolDescArea.setLineWrap(true);
        toolDescArea.setWrapStyleWord(true);
        toolDescArea.setOpaque(false);
        toolDescArea.setBorder(new EmptyBorder(2, 0, 2, 0));
        header.add(toolDescArea, BorderLayout.CENTER);
        right.add(header, BorderLayout.NORTH);

        paramsPanel.setLayout(new GridBagLayout());
        JScrollPane paramScroll = new JScrollPane(paramsPanel);
        paramScroll.setBorder(BorderFactory.createTitledBorder("Parameters"));
        right.add(paramScroll, BorderLayout.CENTER);

        JPanel south = new JPanel(new BorderLayout(4, 4));
        loadedRequestLabel.setForeground(new Color(0x25, 0x63, 0xeb));
        JPanel reqRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        reqRow.add(loadedRequestLabel);
        JButton clearReq = new JButton("Clear request");
        clearReq.addActionListener(e -> { loadedRequest = null; loadedRequestLabel.setText("No request loaded"); });
        reqRow.add(clearReq);
        south.add(reqRow, BorderLayout.NORTH);

        JPanel runRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        JButton copyJson = new JButton("Copy call JSON");
        copyJson.addActionListener(e -> copyCallJson());
        runRow.add(copyJson);
        runButton.addActionListener(e -> runCurrentToolAsync());
        runButton.setEnabled(false);
        runRow.add(runButton);
        south.add(runRow, BorderLayout.SOUTH);

        right.add(south, BorderLayout.SOUTH);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.34);
        return split;
    }

    private JComponent buildResults() {
        JPanel p = new JPanel(new BorderLayout(4, 4));
        resultsArea.setEditable(false);
        resultsArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        resultsArea.setLineWrap(false);
        JScrollPane sp = new JScrollPane(resultsArea);

        // Two views: the rich VISUALIZATION (live scan strip, severity bar,
        // finding cards, port table) and the RAW log. The viz is the default.
        resultTabs.addTab("Visualization", vizPanel);
        resultTabs.addTab("Raw log", sp);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        top.add(new JLabel("Result:"));
        JButton clear = new JButton("Clear");
        clear.addActionListener(e -> { resultsArea.setText(""); vizPanel.clear(); });
        top.add(clear);
        JButton copy = new JButton("Copy log");
        copy.addActionListener(e -> {
            resultsArea.selectAll();
            resultsArea.copy();
            resultsArea.select(0, 0);
        });
        top.add(copy);
        top.add(importFindingsCheck);
        p.add(top, BorderLayout.NORTH);
        p.add(resultTabs, BorderLayout.CENTER);

        // Progress strip for long/backgrounded tools (job_id auto-poll).
        JPanel progress = new JPanel(new BorderLayout(6, 0));
        progress.setBorder(new EmptyBorder(4, 2, 0, 2));
        progressBar.setStringPainted(true);
        progressBar.setVisible(false);
        progressBar.setPreferredSize(new Dimension(220, 18));
        JButton cancelJob = new JButton("Stop polling");
        cancelJob.addActionListener(e -> cancelActiveJob());
        progressLabel.setForeground(new Color(0x64, 0x74, 0x8b));
        progress.add(progressLabel, BorderLayout.CENTER);
        JPanel pr = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        pr.add(progressBar);
        pr.add(cancelJob);
        progress.add(pr, BorderLayout.EAST);
        p.add(progress, BorderLayout.SOUTH);
        return p;
    }

    // ---------------------------------------------------------------- settings

    public void setEndpoint(String ep) { endpointField.setText(ep); }
    public void setApiKey(String key) { apiKeyField.setText(key); }

    private String currentEndpoint() { return endpointField.getText().trim(); }
    private String currentApiKey() { return new String(apiKeyField.getPassword()).trim(); }

    /**
     * Whether the connected server actually exposes a tool by this name. Used by
     * the context-menu builder to hide curated entries the live server doesn't
     * have (e.g. the cloud gate strips some tools), so the menu never offers a
     * tool that would come back "Tool not found on server".
     *
     * <p>Before the first successful connect {@code allTools} is empty — in that
     * state we return {@code true} (don't hide anything) because the panel
     * auto-connects when a request is sent, and the server will validate then.
     */
    public boolean serverHasTool(String name) {
        if (allTools == null || allTools.isEmpty()) return true;
        for (ToolDef t : allTools) if (t.name.equals(name)) return true;
        return false;
    }

    /** True once a tools/list has been received (so menus can trust serverHasTool). */
    public boolean toolsLoaded() { return allTools != null && !allTools.isEmpty(); }

    /** Persist endpoint + key explicitly (also reconfigures the client). */
    private void saveSettings() {
        String endpoint = McpClient.normalizeEndpoint(currentEndpoint());
        String apiKey = currentApiKey();
        endpointField.setText(endpoint);
        client.configure(endpoint, apiKey);
        onPersist.accept(endpoint, apiKey);
        setStatus("Settings saved — endpoint " + endpoint
                + (apiKey.isEmpty() ? " (no key: local/no-auth mode)" : " (key set)"),
                new Color(0x25, 0x63, 0xeb));
    }

    // ---------------------------------------------------------------- connect

    private void connectAsync() {
        String endpoint = McpClient.normalizeEndpoint(currentEndpoint());
        String apiKey = currentApiKey();
        endpointField.setText(endpoint);
        client.configure(endpoint, apiKey);
        onPersist.accept(endpoint, apiKey);

        setStatus("Connecting to " + endpoint + " …", Color.GRAY);
        new SwingWorker<List<ToolDef>, Void>() {
            @Override protected List<ToolDef> doInBackground() throws Exception {
                client.ensureInitialized();
                return client.listTools();
            }
            @Override protected void done() {
                try {
                    List<ToolDef> tools = get();
                    allTools = tools;
                    applyFilter();
                    setStatus("Connected — " + tools.size() + " tools  (protocol "
                            + client.negotiatedProtocol() + ")", new Color(0x16, 0xa3, 0x4a));
                    refreshBalanceAsync();
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    setStatus("Connection failed: " + cause.getMessage(), new Color(0xdc, 0x26, 0x26));
                    api.logging().logToError("[insomnia] connect failed: " + cause);
                }
            }
        }.execute();
    }

    /**
     * Fetch the account's MCP credit balance / tier via insomnia_billing and show
     * it in the connection bar. Runs off-EDT; updates the label on the EDT.
     */
    private void refreshBalanceAsync() {
        new SwingWorker<String, Void>() {
            @Override protected String doInBackground() throws Exception {
                ToolCallResult r = client.callTool("insomnia_billing", Json.obj("action", "status"));
                Object parsed;
                try {
                    int s = r.text.indexOf('{');
                    parsed = Json.parse(r.text.substring(Math.max(0, s)));
                } catch (Exception e) {
                    return "";
                }
                if (!(parsed instanceof java.util.Map)) return "";
                java.util.Map<?, ?> m = (java.util.Map<?, ?>) parsed;
                boolean billingEnabled = Boolean.TRUE.equals(m.get("billing_enabled"));
                Object acctO = m.get("account");
                if (!(acctO instanceof java.util.Map)) return "";
                java.util.Map<?, ?> a = (java.util.Map<?, ?>) acctO;
                Object tierO = a.get("tier");
                String tier = tierO == null ? "" : String.valueOf(tierO);
                Object cr = a.get("credits_remaining");
                Object ct = a.get("calls_today");
                if (!billingEnabled) {
                    return tier + " · unmetered (local)";
                }
                String credits = cr == null ? "?" : formatInt(cr);
                return tier + " · " + credits + " credits"
                        + (ct != null ? "  ·  " + formatInt(ct) + " calls today" : "");
            }
            @Override protected void done() {
                try {
                    String txt = get();
                    if (txt != null && !txt.isEmpty()) {
                        boolean low = txt.matches(".*\\b([0-9]|[1-9][0-9])\\s+credits.*");
                        balanceLabel.setText(txt);
                        balanceLabel.setForeground(low ? new Color(0xdc, 0x26, 0x26)
                                                       : new Color(0x16, 0xa3, 0x4a));
                    }
                } catch (Exception ignore) { /* balance is best-effort */ }
            }
        }.execute();
    }

    private static String formatInt(Object o) {
        try { return String.format("%,d", Long.parseLong(String.valueOf(o).replaceAll("\\..*$", ""))); }
        catch (Exception e) { return String.valueOf(o); }
    }

    // ---------------------------------------------------------------- tool list

    private void applyFilter() {
        String q = toolSearch.getText().trim().toLowerCase();
        toolModel.clear();
        for (ToolDef t : allTools) {
            if (q.isEmpty()
                    || t.name.toLowerCase().contains(q)
                    || t.description.toLowerCase().contains(q)) {
                toolModel.addElement(t);
            }
        }
        if (!toolModel.isEmpty() && toolList.getSelectedIndex() < 0) {
            // keep selection cleared until user clicks
        }
    }

    private void onToolSelected(ToolDef tool) {
        this.currentTool = tool;
        if (tool == null) {
            toolHeading.setText("Select a tool");
            toolDescArea.setText("");
            paramsPanel.removeAll();
            paramsPanel.revalidate();
            paramsPanel.repaint();
            runButton.setEnabled(false);
            return;
        }
        toolHeading.setText(tool.name);
        toolDescArea.setText(tool.description == null ? "" : tool.description.strip());
        toolDescArea.setCaretPosition(0);
        rebuildParamsForm(tool, loadedRequest);
        runButton.setEnabled(true);
    }

    // Params that are almost always noise for a proxy-driven call — kept out of
    // the default (Essential) view and shown only under "Advanced". The primary
    // target/url and any required param always stay Essential regardless.
    private static final java.util.Set<String> ADVANCED_HINTS = java.util.Set.of(
            "timing", "threads", "timeout", "concurrency", "rate", "delay",
            "retries", "top", "udp", "proxy", "user_agent", "verbose", "debug",
            "fmt", "format", "output", "report", "background", "insecure",
            "follow_redirects", "max_depth", "depth", "limit");

    private void rebuildParamsForm(ToolDef tool, RequestAdapter.Extracted req) {
        paramsPanel.removeAll();
        paramInputs.clear();
        paramsPanel.setLayout(new BoxLayout(paramsPanel, BoxLayout.Y_AXIS));

        Map<String, Object> prefill = (req != null) ? RequestAdapter.buildArgs(tool, req) : Map.of();

        if (tool.params.isEmpty()) {
            JLabel none = new JLabel("No parameters needed — just click Run.");
            none.setForeground(MUTED);
            none.setBorder(new EmptyBorder(8, 6, 8, 6));
            none.setAlignmentX(Component.LEFT_ALIGNMENT);
            paramsPanel.add(none);
            paramsPanel.revalidate();
            paramsPanel.repaint();
            return;
        }

        // Split into Essential vs Advanced. Essential = required, OR has a value
        // we prefilled from the request, OR is the obvious primary target.
        List<ToolDef.Param> essential = new ArrayList<>();
        List<ToolDef.Param> advanced = new ArrayList<>();
        for (ToolDef.Param p : tool.params) {
            boolean prefilled = prefill.get(p.name) != null;
            boolean primary = p.name.equalsIgnoreCase("target") || p.name.equalsIgnoreCase("url")
                    || p.name.equalsIgnoreCase("host");
            boolean adv = !p.required && !prefilled && !primary
                    && ADVANCED_HINTS.contains(p.name.toLowerCase());
            (adv ? advanced : essential).add(p);
        }
        // If nothing qualified as essential (all optional/advanced), promote the
        // first one so the form is never empty-looking.
        if (essential.isEmpty() && !advanced.isEmpty()) essential.add(advanced.remove(0));

        JPanel essGrid = fieldGrid(essential, prefill);
        essGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
        paramsPanel.add(essGrid);

        if (!advanced.isEmpty()) {
            // Collapsible "Advanced" group — hidden by default so the common case
            // is just the target field + Run.
            final JPanel advGrid = fieldGrid(advanced, prefill);
            advGrid.setVisible(false);
            advGrid.setAlignmentX(Component.LEFT_ALIGNMENT);
            final JButton toggle = new JButton("▸ Advanced (" + advanced.size() + ")");
            toggle.setAlignmentX(Component.LEFT_ALIGNMENT);
            toggle.setFocusPainted(false);
            toggle.setBorderPainted(false);
            toggle.setContentAreaFilled(false);
            toggle.setForeground(ACCENT);
            toggle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            toggle.addActionListener(e -> {
                boolean show = !advGrid.isVisible();
                advGrid.setVisible(show);
                toggle.setText((show ? "▾" : "▸") + " Advanced (" + advanced.size() + ")");
                paramsPanel.revalidate();
                paramsPanel.repaint();
            });
            paramsPanel.add(Box.createVerticalStrut(6));
            paramsPanel.add(toggle);
            paramsPanel.add(advGrid);
        }

        paramsPanel.add(Box.createVerticalGlue());
        paramsPanel.revalidate();
        paramsPanel.repaint();
    }

    /** Build a clean two-column label/input grid for a set of params. */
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
            lab.setFont(lab.getFont().deriveFont(Font.PLAIN));
            if (p.required) lab.setForeground(new Color(0xb4, 0x53, 0x09));
            String tip = (p.description != null && !p.description.isEmpty())
                    ? p.description : (p.required ? "Required." : "Optional.");
            lab.setToolTipText("<html><body style='width:320px'>"
                    + escapeHtml(tip) + "</body></html>");
            grid.add(lab, c);

            c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
            JComponent input = buildInput(p, prefill.get(p.name));
            paramInputs.put(p.name, input);
            grid.add(input, c);
            row++;
        }
        return grid;
    }

    /** "user_agent" → "User agent", "url" → "URL", with a * on required fields. */
    private static String prettyLabel(String name) {
        if (name == null || name.isEmpty()) return name;
        String s = name.replace('_', ' ').trim();
        // Keep well-known acronyms upper.
        java.util.Map<String, String> acr = java.util.Map.of(
                "url", "URL", "uri", "URI", "api", "API", "ip", "IP",
                "dns", "DNS", "id", "ID", "tls", "TLS", "ssl", "SSL");
        String low = s.toLowerCase();
        if (acr.containsKey(low)) return acr.get(low);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private JComponent buildInput(ToolDef.Param p, Object prefill) {
        Object v = prefill != null ? prefill : p.defaultValue;

        // Boolean → checkbox.
        if (p.isBoolean()) {
            JCheckBox cb = new JCheckBox();
            cb.setOpaque(false);
            cb.setSelected(Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v)));
            return cb;
        }

        // Enum → dropdown (optionals get a blank first entry so they can be unset).
        if (p.hasEnum()) {
            JComboBox<String> combo = new JComboBox<>();
            if (!p.required) combo.addItem("");
            for (String opt : p.enumValues) combo.addItem(opt);
            String sel = v == null ? "" : String.valueOf(v);
            combo.setSelectedItem(sel);
            return combo;
        }

        // Multiline for free-form, potentially long fields.
        String name = p.name.toLowerCase();
        boolean multiline = name.equals("headers") || name.equals("body") || name.equals("data")
                || name.equals("extra_args") || name.equals("modules");
        String initial = toStr(v);
        if (multiline) {
            JTextArea ta = new JTextArea(initial, 3, 28);
            ta.setLineWrap(true);
            ta.setWrapStyleWord(false);
            JScrollPane sp = new JScrollPane(ta);
            sp.putClientProperty("insomnia.textarea", ta);
            return sp;
        }

        JTextField tf = new JTextField(initial, 24);
        // Lightweight placeholder hint from the description's first clause.
        if (initial.isEmpty() && p.description != null && !p.description.isEmpty()) {
            tf.setToolTipText("<html><body style='width:320px'>"
                    + escapeHtml(p.description) + "</body></html>");
        }
        return tf;
    }

    // ---------------------------------------------------------------- run

    private Map<String, Object> collectArgs() {
        Map<String, Object> args = new LinkedHashMap<>();
        if (currentTool == null) return args;
        for (ToolDef.Param p : currentTool.params) {
            JComponent comp = paramInputs.get(p.name);
            Object val = readInput(comp, p);
            if (val == null) continue;
            if (val instanceof String && ((String) val).isEmpty() && !p.required) continue;
            args.put(p.name, val);
        }
        return args;
    }

    private Object readInput(JComponent comp, ToolDef.Param p) {
        if (comp instanceof JCheckBox) {
            return ((JCheckBox) comp).isSelected();
        }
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
        text = text == null ? "" : text;
        if (text.isEmpty()) return p.required ? "" : null;
        if (p.isNumeric()) {
            try {
                if ("integer".equals(p.type)) return Long.parseLong(text.trim());
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException nfe) {
                return text; // send as-is; server will validate
            }
        }
        return text;
    }

    private void runCurrentToolAsync() {
        if (currentTool == null) return;
        final ToolDef tool = currentTool;
        final Map<String, Object> args = collectArgs();

        // required-field check
        List<String> missing = new ArrayList<>();
        for (ToolDef.Param p : tool.params) {
            if (p.required) {
                Object v = args.get(p.name);
                if (v == null || (v instanceof String && ((String) v).isEmpty())) missing.add(p.name);
            }
        }
        if (!missing.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Fill required parameter(s): " + String.join(", ", missing),
                    "Missing parameters", JOptionPane.WARNING_MESSAGE);
            return;
        }

        appendResult("\n▶ " + tool.name + "  " + Json.write(args) + "\n", true);
        runButton.setEnabled(false);
        setStatus("Running " + tool.name + " …", Color.GRAY);

        final HttpRequestResponse rr = (loadedRequest != null) ? loadedRequest.source : null;
        final String baseUrl = (loadedRequest != null) ? loadedRequest.url : null;

        new SwingWorker<ToolCallResult, Void>() {
            @Override protected ToolCallResult doInBackground() throws Exception {
                client.configure(McpClient.normalizeEndpoint(currentEndpoint()), currentApiKey());
                return client.callTool(tool.name, args);
            }
            @Override protected void done() {
                try {
                    ToolCallResult r = get();
                    String jobId = McpClient.detectJobId(r.text);
                    if (jobId != null && !r.isError) {
                        // Backgrounded tool: it returned a job_id immediately.
                        // Mount the LIVE scan visualization and auto-poll.
                        appendResult("… started background job " + jobId
                                + " — polling for progress\n", false);
                        vizPanel.startLive(tool.name);
                        pollJobAsync(tool, jobId, rr, baseUrl);
                        return; // runButton re-enabled when polling finishes
                    }
                    runButton.setEnabled(true);
                    appendResult("\n── " + tool.name + " ──\n"
                            + OutputFormatter.clean(r.text) + "\n", false);
                    finalizeResult(tool, r.text, r.isError, rr, baseUrl, null);
                } catch (Exception ex) {
                    runButton.setEnabled(true);
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    appendResult("[error] " + cause.getMessage() + "\n", false);
                    setStatus(tool.name + " failed: " + cause.getMessage(), new Color(0xdc, 0x26, 0x26));
                    api.logging().logToError("[insomnia] tool call failed: " + cause);
                }
            }
        }.execute();
    }

    /**
     * Auto-poll a backgrounded job's progress and finalize when it completes.
     * All HTTP happens in doInBackground(); progress text is pushed to the EDT
     * via publish()/process(). Honors CLAUDE.md rule 5 (no widget touch off-EDT).
     */
    private void pollJobAsync(ToolDef tool, String jobId,
                              HttpRequestResponse rr, String baseUrl) {
        showProgress(true, 0, tool.name + " running …");
        SwingWorker<McpClient.JobSnapshot, McpClient.JobSnapshot> w = new SwingWorker<>() {
            @Override protected McpClient.JobSnapshot doInBackground() throws Exception {
                McpClient.JobSnapshot snap;
                int polls = 0;
                while (true) {
                    if (isCancelled()) return null;
                    snap = client.pollJob(jobId);
                    polls++;
                    // Publish the whole snapshot so process() can drive BOTH the
                    // compact progress bar AND the live scan visualization.
                    publish(snap);
                    if (snap.isTerminal()) return snap;
                    // Poll cadence: fast at first, then back off to 5s (bounded).
                    long waitMs = Math.min(5000L, 1500L + polls * 250L);
                    Thread.sleep(waitMs);
                }
            }
            @Override protected void process(List<McpClient.JobSnapshot> chunks) {
                if (chunks.isEmpty()) return;
                McpClient.JobSnapshot snap = chunks.get(chunks.size() - 1);
                // Feed the rich live-scan viz (phase/%/findings/ports/severities/error).
                vizPanel.updateLive(snap);
                // Keep the compact progress strip in sync too.
                StringBuilder line = new StringBuilder(friendlyShort(tool.name) + " — " + snap.state);
                if (snap.elapsedS != null) line.append("  ·  ").append(Math.round(snap.elapsedS)).append("s");
                if (snap.progress != null && !snap.progress.isEmpty())
                    line.append("  ·  ").append(snap.progress);
                else if (snap.lastActivity != null && !snap.lastActivity.isEmpty())
                    line.append("  ·  ").append(snap.lastActivity);
                progressLabel.setText(line.toString());
                if (snap.percent != null) {
                    progressBar.setIndeterminate(false);
                    progressBar.setValue((int) Math.round(snap.percent));
                    progressBar.setString(Math.round(snap.percent) + "%");
                } else {
                    progressBar.setIndeterminate(true);
                    progressBar.setString(null);
                }
            }
            @Override protected void done() {
                runButton.setEnabled(true);
                showProgress(false, 0, " ");
                vizPanel.endLive();
                if (isCancelled()) {
                    setStatus(tool.name + " — polling stopped (job may still run on server).",
                            new Color(0xb4, 0x53, 0x09));
                    return;
                }
                try {
                    McpClient.JobSnapshot snap = get();
                    if (snap == null) return;
                    String out = snap.result != null ? snap.result
                            : (snap.error != null ? "[job " + snap.state + "] " + snap.error
                                                  : "[job " + snap.state + "]");
                    appendResult("\n── " + tool.name + " ──\n"
                            + OutputFormatter.clean(out) + "\n", false);
                    boolean err = "failed".equals(snap.state) || "timed_out".equals(snap.state);
                    finalizeResult(tool, out, err, rr, baseUrl, snap.elapsedS);
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    appendResult("[error polling job] " + cause.getMessage() + "\n", false);
                    setStatus(tool.name + " job poll failed: " + cause.getMessage(),
                            new Color(0xdc, 0x26, 0x26));
                }
            }
        };
        this.activeJobWorker = w;
        w.execute();
    }

    /** Stop the active job-poll worker (the job itself keeps running on server). */
    private void cancelActiveJob() {
        SwingWorker<?, ?> w = activeJobWorker;
        if (w != null && !w.isDone()) w.cancel(true);
    }

    /**
     * Common post-processing for a completed tool result: set status and, when
     * the import box is ticked, parse findings and add them to Burp's Issues tab.
     */
    private void finalizeResult(ToolDef tool, String text, boolean isError,
                                HttpRequestResponse rr, String baseUrl, Double durationS) {
        // Parse once for the rich visualization (findings + ports).
        java.util.List<Map<String, Object>> findings = findingsSink.extractFindings(text);
        java.util.List<OutputFormatter.Port> ports = findings.isEmpty()
                ? OutputFormatter.parsePorts(text) : java.util.List.of();
        String target = baseUrl != null ? baseUrl : (loadedRequest != null ? loadedRequest.url : null);
        vizPanel.showResult(tool.name, target, durationS, findings, ports,
                OutputFormatter.clean(text), isError);
        // Keep the viz tab in front on a fresh result.
        resultTabs.setSelectedIndex(0);

        if (isError) {
            setStatus(tool.name + " returned an error result.", new Color(0xb4, 0x53, 0x09));
            return;
        }
        if (importFindingsCheck.isSelected() && !findings.isEmpty()) {
            try {
                FindingsSink.Ingested ing = findingsSink.ingest(text, rr, baseUrl);
                if (ing.count > 0) {
                    appendResult("✓ " + ing.note + "\n", false);
                    setStatus(tool.name + " completed — " + ing.count
                            + " finding(s) added to the Issues/Vulnerability tab.",
                            new Color(0x16, 0xa3, 0x4a));
                    return;
                }
            } catch (Exception ex) {
                api.logging().logToError("[insomnia] findings import error: " + ex.getMessage());
            }
        }
        setStatus(tool.name + " completed — " + OutputFormatter.summarize(OutputFormatter.clean(text), 0),
                new Color(0x16, 0xa3, 0x4a));
    }

    private void showProgress(boolean on, int pct, String label) {
        SwingUtilities.invokeLater(() -> {
            progressBar.setVisible(on);
            progressBar.setIndeterminate(on);
            progressLabel.setText(label == null ? " " : label);
        });
    }

    private void copyCallJson() {
        if (currentTool == null) return;
        Map<String, Object> call = Json.obj("name", currentTool.name, "arguments", collectArgs());
        String json = Json.write(call);
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new java.awt.datatransfer.StringSelection(json), null);
        setStatus("Copied tools/call JSON to clipboard.", new Color(0x25, 0x63, 0xeb));
    }

    // -------------------------------------------- external entry points (menu)

    /** Load a Burp request into the tab (switches focus and prefills params). */
    public void loadRequest(HttpRequestResponse rr) {
        this.loadedRequest = RequestAdapter.extract(rr);
        SwingUtilities.invokeLater(() -> {
            loadedRequestLabel.setText("Loaded: " + loadedRequest.method + " " + truncate(loadedRequest.url, 70));
            if (allTools.isEmpty()) {
                // auto-connect so the tool list is populated
                connectAsync();
            }
            if (currentTool != null) rebuildParamsForm(currentTool, loadedRequest);
            api.logging().logToOutput("[insomnia] request loaded into tab: " + loadedRequest.method + " " + loadedRequest.url);
        });
    }

    /**
     * Called from the context menu. Prefills the given tool with the request and
     * either opens the tab for review (run=false) or runs immediately (run=true).
     */
    public void sendToTool(String toolName, HttpRequestResponse rr, boolean run) {
        this.loadedRequest = RequestAdapter.extract(rr);
        SwingUtilities.invokeLater(() -> {
            loadedRequestLabel.setText("Loaded: " + loadedRequest.method + " " + truncate(loadedRequest.url, 70));
            if (allTools.isEmpty()) {
                // connect first, then select+run once tools arrive
                connectThen(() -> selectToolAndMaybeRun(toolName, run));
            } else {
                selectToolAndMaybeRun(toolName, run);
            }
        });
    }

    private void connectThen(Runnable after) {
        String endpoint = McpClient.normalizeEndpoint(currentEndpoint());
        String apiKey = currentApiKey();
        endpointField.setText(endpoint);
        client.configure(endpoint, apiKey);
        onPersist.accept(endpoint, apiKey);
        setStatus("Connecting …", Color.GRAY);
        new SwingWorker<List<ToolDef>, Void>() {
            @Override protected List<ToolDef> doInBackground() throws Exception {
                client.ensureInitialized();
                return client.listTools();
            }
            @Override protected void done() {
                try {
                    allTools = get();
                    applyFilter();
                    setStatus("Connected — " + allTools.size() + " tools.", new Color(0x16, 0xa3, 0x4a));
                    after.run();
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    setStatus("Connection failed: " + cause.getMessage(), new Color(0xdc, 0x26, 0x26));
                }
            }
        }.execute();
    }

    private void selectToolAndMaybeRun(String toolName, boolean run) {
        ToolDef found = null;
        for (ToolDef t : allTools) if (t.name.equals(toolName)) { found = t; break; }
        if (found == null) {
            // The connected server doesn't expose this tool (the cloud build
            // gates some tools the local build has). Explain clearly rather than
            // a bare "not found", and leave the request loaded so the user can
            // pick another tool from the list on the left.
            setStatus("\"" + friendlyToolLabel(toolName) + "\" isn't available on this server ("
                    + allTools.size() + " tools loaded) — it may be local-only. "
                    + "Pick another tool from the list; your request is loaded.",
                    new Color(0xb4, 0x53, 0x09));
            return;
        }
        // make sure it is visible in the (possibly filtered) list, then select
        toolSearch.setText("");
        applyFilter();
        toolList.setSelectedValue(found, true);
        onToolSelected(found);
        if (run) runCurrentToolAsync();
    }

    // ---------------------------------------------------------------- helpers

    private void setStatus(String msg, Color color) {
        SwingUtilities.invokeLater(() -> {
            statusLabel.setText(msg);
            statusLabel.setForeground(color);
        });
    }

    private void appendResult(String text, boolean header) {
        SwingUtilities.invokeLater(() -> {
            resultsArea.append(text);
            resultsArea.setCaretPosition(resultsArea.getDocument().getLength());
        });
    }

    static String friendlyToolLabel(String toolName) {
        String base = toolName.startsWith("insomnia_") ? toolName.substring("insomnia_".length()) : toolName;
        return base.replace('_', ' ') + "  (" + toolName + ")";
    }

    /** "insomnia_portscan" -> "portscan" (compact label for status/progress lines). */
    static String friendlyShort(String toolName) {
        if (toolName == null) return "";
        return toolName.startsWith("insomnia_") ? toolName.substring("insomnia_".length()) : toolName;
    }

    private static String toStr(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String truncate(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // ---------------------------------------------------------------- renderer

    /**
     * Two-line tool cell (bold name over a muted description) rendered with real
     * Swing components — NOT an HTML {@code <html>…} string.
     *
     * <p>A previous version set the label text to {@code "<html><b>name</b><br>
     * <span style='…'>desc</span></html>"}. Swing's {@code JLabel} only renders
     * that as rich text when HTML is enabled, but Burp's FlatLaf/Darcula themes
     * set {@code "html.disable"=TRUE} on list/table cell renderers for
     * performance — so the markup showed up as <em>literal text</em> in the tool
     * list (the reported bug). Building the cell from a {@code JPanel} with two
     * {@code JLabel}s is theme-proof: it looks the same regardless of that flag,
     * and it also lets us colour the description and honour selection colours
     * correctly.
     */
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

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                      boolean isSelected, boolean cellHasFocus) {
            String name = "";
            String desc = "";
            if (value instanceof ToolDef) {
                ToolDef t = (ToolDef) value;
                name = t.name;
                desc = t.shortDescription();
            } else if (value != null) {
                name = String.valueOf(value);
            }
            // Plain text — never HTML — so nothing can leak tags into the UI and
            // no theme flag can turn this into literal markup.
            nameLabel.putClientProperty("html.disable", Boolean.TRUE);
            descLabel.putClientProperty("html.disable", Boolean.TRUE);
            nameLabel.setText(name);
            descLabel.setText(desc);
            descLabel.setVisible(!desc.isEmpty());

            Color bg = isSelected ? list.getSelectionBackground() : list.getBackground();
            Color fg = isSelected ? list.getSelectionForeground() : list.getForeground();
            panel.setOpaque(true);
            panel.setBackground(bg);
            nameLabel.setForeground(fg);
            // Keep the description readable on both the normal and selected row:
            // muted grey normally, the selection foreground when highlighted.
            descLabel.setForeground(isSelected ? fg : DESC_FG);
            panel.setToolTipText(desc.isEmpty() ? null : desc);
            return panel;
        }
    }
}
