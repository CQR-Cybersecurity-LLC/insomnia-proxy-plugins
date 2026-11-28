package ai.insomnia.burp;

import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.Registration;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.persistence.PersistedObject;
import burp.api.montoya.ui.contextmenu.ContextMenuEvent;
import burp.api.montoya.ui.contextmenu.ContextMenuItemsProvider;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Insomnia / Dominator — Burp Suite extension.
 *
 * Bridges Burp to the Insomnia MCP server (mcp.insom.ai) so any captured
 * request/response can be sent to the full offensive toolkit (155 tools: scan,
 * sqli, webexploit, oneday, jwt, graphql, request-replay, …), and every tool is
 * also runnable ad-hoc from a dedicated suite tab.
 *
 * Load: Burp → Extensions → Add → Extension type: Java → select the built
 * insomnia-burp.jar.
 */
public final class InsomniaBurpExtension implements BurpExtension {

    public static final String NAME = "Insomnia (MCP)";
    public static final String VERSION = "1.0.0";
    public static final String DEFAULT_ENDPOINT = "https://mcp.insom.ai/mcp";

    // persistence keys
    static final String K_ENDPOINT = "insomnia.endpoint";
    static final String K_APIKEY = "insomnia.apikey";

    private MontoyaApi api;
    private McpClient client;
    private InsomniaPanel panel;
    private PersistedObject store;

    @Override
    public void initialize(MontoyaApi api) {
        this.api = api;
        api.extension().setName(NAME);

        this.store = api.persistence().extensionData();
        String endpoint = orDefault(store.getString(K_ENDPOINT), DEFAULT_ENDPOINT);
        String apiKey = orDefault(store.getString(K_APIKEY), "");

        this.client = new McpClient(endpoint, apiKey, m -> api.logging().logToOutput(m));

        this.panel = new InsomniaPanel(api, client, this::persistSettings);
        // restore persisted settings into the panel fields
        panel.setEndpoint(McpClient.normalizeEndpoint(endpoint));
        panel.setApiKey(apiKey);

        // Suite tab
        api.userInterface().registerSuiteTab("Insomnia", panel);

        // Right-click context menu on requests/responses
        api.userInterface().registerContextMenuItemsProvider(new ContextMenu());

        api.logging().logToOutput(NAME + " v" + VERSION + " loaded.");
        api.logging().logToOutput("Endpoint: " + client.endpoint()
                + (apiKey.isEmpty() ? "  (no API key set — open the Insomnia tab to configure)" : "  (API key set)"));

        api.extension().registerUnloadingHandler(() -> api.logging().logToOutput(NAME + " unloaded."));
    }

    void persistSettings(String endpoint, String apiKey) {
        store.setString(K_ENDPOINT, endpoint == null ? "" : endpoint);
        store.setString(K_APIKEY, apiKey == null ? "" : apiKey);
    }

    private static String orDefault(String v, String d) {
        return (v == null || v.isEmpty()) ? d : v;
    }

    // ------------------------------------------------------------- context menu

    private final class ContextMenu implements ContextMenuItemsProvider {
        @Override
        public List<Component> provideMenuItems(ContextMenuEvent event) {
            List<HttpRequestResponse> selected = collect(event);
            if (selected.isEmpty()) return List.of();

            HttpRequestResponse primary = selected.get(0);
            List<Component> items = new ArrayList<>();

            JMenu root = new JMenu("Send to Insomnia");

            // Prominent active-scan shortcut: when someone wants to actively scan a
            // request, offer to run the Insomnia vulnerability scan on it too. Asks
            // for confirmation (an active scan is noisy/outbound) before running.
            JMenuItem activeScan = new JMenuItem("⚡ Active scan with Insomnia (insomnia_scan)…");
            activeScan.addActionListener(ev -> {
                int ok = JOptionPane.showConfirmDialog(panel,
                        "Run an Insomnia active vulnerability scan on:\n  "
                                + RequestAdapter.extract(primary).url
                                + "\n\nFindings will be added to Burp's Issues (Vulnerability) tab.",
                        "Active scan with Insomnia", JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.QUESTION_MESSAGE);
                if (ok == JOptionPane.OK_OPTION) {
                    panel.sendToTool("insomnia_scan", primary, /*run=*/true);
                }
            });
            root.add(activeScan);
            root.addSeparator();

            // Categorized quick-send submenus (Recon/Network, Scan, Web, Replay).
            // Each category sends the right target shape (host/IP vs full URL).
            // Entries the connected server doesn't expose are hidden, so the menu
            // never offers a tool that returns "Tool not found on server" (the
            // cloud build gates some tools the local build has). Before the first
            // connect nothing is hidden (serverHasTool returns true).
            for (ToolCatalog.Category cat : ToolCatalog.categories()) {
                JMenu sub = new JMenu(cat.label);
                boolean any = false;
                for (ToolCatalog.Entry e : cat.entries) {
                    if (!panel.serverHasTool(e.tool)) continue;
                    String label = InsomniaPanel.friendlyToolLabel(e.tool);
                    // "load into tab for review"
                    JMenuItem open = new JMenuItem(label);
                    open.addActionListener(ev -> panel.sendToTool(e.tool, primary, /*run=*/false));
                    sub.add(open);
                    // "run now" shortcut
                    JMenuItem run = new JMenuItem("    ▶ run " + friendlyShort(e.tool) + " now");
                    run.addActionListener(ev -> panel.sendToTool(e.tool, primary, /*run=*/true));
                    sub.add(run);
                    sub.addSeparator();
                    any = true;
                }
                if (any) root.add(sub);   // drop empty categories entirely
            }

            root.addSeparator();

            // "Open in Insomnia tab (pick any tool)…" — loads the request, lets
            // the user choose from the FULL live tool list and edit params first.
            JMenuItem pick = new JMenuItem("Open in Insomnia tab (choose any tool)…");
            pick.addActionListener(ev -> panel.loadRequest(primary));
            root.add(pick);

            // Quick raw replay
            JMenuItem replay = new JMenuItem("Replay via insomnia_request (run now)");
            replay.addActionListener(ev -> panel.sendToTool("insomnia_request", primary, /*run=*/true));
            root.add(replay);

            items.add(root);
            return items;
        }

        private List<HttpRequestResponse> collect(ContextMenuEvent event) {
            List<HttpRequestResponse> out = new ArrayList<>();
            // From the proxy history / site map / etc.
            out.addAll(event.selectedRequestResponses());
            // From a message editor (Repeater, Intruder, request/response viewer).
            if (out.isEmpty()) {
                event.messageEditorRequestResponse().ifPresent(ed ->
                        out.add(ed.requestResponse()));
            }
            return out;
        }

        /** "insomnia_portscan" -> "portscan" for compact run-now labels. */
        private String friendlyShort(String tool) {
            return tool.startsWith("insomnia_") ? tool.substring("insomnia_".length()) : tool;
        }
    }
}
