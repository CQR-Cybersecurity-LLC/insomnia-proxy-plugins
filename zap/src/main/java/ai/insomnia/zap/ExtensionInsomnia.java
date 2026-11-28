package ai.insomnia.zap;

import org.parosproxy.paros.Constant;
import org.parosproxy.paros.extension.ExtensionAdaptor;
import org.parosproxy.paros.extension.ExtensionHook;
import org.parosproxy.paros.model.Model;

import java.awt.EventQueue;

/**
 * Insomnia / Dominator — OWASP ZAP add-on.
 *
 * Bridges ZAP to the Insomnia MCP server (mcp.insom.ai) so any captured HTTP
 * message can be sent to the full offensive toolkit (scan, sqli, webexploit,
 * oneday, portscan, …). Mirror of the Burp + Caido plugins:
 *   - right-click "Send to Insomnia ▸ &lt;category&gt; ▸ &lt;tool&gt;" on any HTTP message
 *   - a dedicated "Insomnia" results tab (tool list + params + output)
 *   - findings land in ZAP's native Alerts tab
 *
 * All MCP HTTP runs off the EDT; findings are raised via ExtensionAlert. UI is
 * guarded by {@link #hasView()} so headless/daemon mode never builds Swing.
 */
public class ExtensionInsomnia extends ExtensionAdaptor {

    public static final String NAME = "ExtensionInsomnia";
    public static final String VERSION = "1.0.0";
    public static final String DEFAULT_ENDPOINT = "https://mcp.insom.ai/mcp";

    // Synthetic plugin id for the Alerts we raise (outside ZAP's scanner id space).
    public static final int PLUGIN_ID = 911000;

    // Config keys (persisted in ZAP's config via the Model).
    private static final String CFG_ENDPOINT = "insomnia.endpoint";
    private static final String CFG_APIKEY = "insomnia.apikey";

    private McpClient client;
    private InsomniaResultsPanel panel;
    private AlertSink alertSink;

    public ExtensionInsomnia() {
        super(NAME);
        setI18nPrefix("insomnia");
    }

    @Override
    public String getUIName() {
        return "Send to Insomnia (MCP)";
    }

    @Override
    public String getDescription() {
        return "Send a captured HTTP message to the Insomnia / Dominator MCP offensive toolkit "
                + "(scan, sqli, webexploit, portscan, 1day, and more); run any live MCP tool from a "
                + "dedicated tab and import findings into the Alerts panel.";
    }

    @Override
    public String getAuthor() {
        return "CQR Cybersecurity LLC";
    }

    @Override
    public void hook(ExtensionHook extensionHook) {
        super.hook(extensionHook);

        String endpoint = orDefault(readConfig(CFG_ENDPOINT), DEFAULT_ENDPOINT);
        String apiKey = orDefault(readConfig(CFG_APIKEY), "");
        this.client = new McpClient(endpoint, apiKey, m -> logInfo(m));
        this.alertSink = new AlertSink(PLUGIN_ID, m -> logInfo(m));

        if (hasView()) {
            this.panel = new InsomniaResultsPanel(client, alertSink, this::persistSettings, this::logInfo);
            this.panel.setEndpoint(McpClient.normalizeEndpoint(endpoint));
            this.panel.setApiKey(apiKey);

            // Results tab in the bottom status area.
            extensionHook.getHookView().addStatusPanel(panel);

            // Right-click "Send to Insomnia" menu on any HTTP message. One item per
            // curated tool, grouped by category; each sends the right target shape.
            addMenu(extensionHook);
        }

        logInfo(getUIName() + " v" + VERSION + " loaded.  Endpoint: " + McpClient.normalizeEndpoint(endpoint)
                + (apiKey.isEmpty() ? "  (no API key — set it in the Insomnia tab)" : "  (API key set)"));
    }

    /** Build the categorized send-to menu items from the shared ToolCatalog. */
    private void addMenu(ExtensionHook extensionHook) {
        // A top-level "Open in Insomnia tab" (load for review, pick any tool).
        extensionHook.getHookMenu().addPopupMenuItem(
                new SendToInsomniaPopupMenuItem("Open in Insomnia tab…", "Send to Insomnia",
                        panel, null, false) {
                    @Override
                    protected void performAction(org.parosproxy.paros.network.HttpMessage m) {
                        panel.loadMessage(m);
                    }
                });

        // A prominent "Active scan with Insomnia" top-level entry.
        extensionHook.getHookMenu().addPopupMenuItem(
                new SendToInsomniaPopupMenuItem("⚡ Active scan (insomnia_scan)", "Send to Insomnia",
                        panel, "insomnia_scan", true));

        for (ToolCatalog.Category cat : ToolCatalog.categories()) {
            for (ToolCatalog.Entry e : cat.entries) {
                String label = friendlyLabel(e.tool);
                extensionHook.getHookMenu().addPopupMenuItem(
                        new SendToInsomniaPopupMenuItem(label, "Send to Insomnia ▸ " + cat.label,
                                panel, e.tool, false));
                extensionHook.getHookMenu().addPopupMenuItem(
                        new SendToInsomniaPopupMenuItem("▶ run " + InsomniaResultsPanel.friendlyShort(e.tool) + " now",
                                "Send to Insomnia ▸ " + cat.label, panel, e.tool, true));
            }
        }
    }

    private static String friendlyLabel(String tool) {
        String base = tool.startsWith("insomnia_") ? tool.substring("insomnia_".length()) : tool;
        return base.replace('_', ' ') + "  (" + tool + ")";
    }

    void persistSettings(String endpoint, String apiKey) {
        try {
            Model.getSingleton().getOptionsParam().getConfig().setProperty(CFG_ENDPOINT, endpoint == null ? "" : endpoint);
            Model.getSingleton().getOptionsParam().getConfig().setProperty(CFG_APIKEY, apiKey == null ? "" : apiKey);
            Model.getSingleton().getOptionsParam().getConfig().save();
        } catch (Exception ex) {
            logInfo("[insomnia] could not persist settings: " + ex.getMessage());
        }
    }

    private String readConfig(String key) {
        try {
            return Model.getSingleton().getOptionsParam().getConfig().getString(key, "");
        } catch (Exception ex) {
            return "";
        }
    }

    private void logInfo(String m) {
        // ExtensionAdaptor has a logger; use the slf4j-style getLogger via the base.
        try {
            org.apache.logging.log4j.LogManager.getLogger(ExtensionInsomnia.class).info(m);
        } catch (Throwable t) {
            // Logging must never break the extension.
        }
    }

    @Override
    public boolean canUnload() {
        return true;
    }

    @Override
    public void unload() {
        super.unload();
    }

    private static String orDefault(String v, String d) {
        return (v == null || v.isEmpty()) ? d : v;
    }

    // Small guard: ensure EDT for any direct UI touch outside hook().
    @SuppressWarnings("unused")
    private static void onEdt(Runnable r) {
        if (EventQueue.isDispatchThread()) r.run();
        else EventQueue.invokeLater(r);
    }

    // Reference Constant so the i18n prefix compiles against the ZAP API even if
    // no message bundle is bundled (optional messages file).
    static {
        String ignored = Constant.messages == null ? "" : "";
    }
}
