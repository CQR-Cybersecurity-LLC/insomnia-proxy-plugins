package ai.insomnia.zap;

import org.parosproxy.paros.network.HttpMessage;
import org.zaproxy.zap.view.popup.PopupMenuItemHttpMessageContainer;

/**
 * Right-click "Send to Insomnia ▸ &lt;tool&gt;" item on any HTTP message (History,
 * Sites, Search, request/response views, …). One instance per curated tool;
 * {@link PopupMenuItemHttpMessageContainer} hands us the selected
 * {@link HttpMessage} in {@link #performAction} (on the EDT).
 *
 * <p>The parent menu nesting ("Send to Insomnia", then a category submenu) is
 * produced by overriding {@link #getParentMenuName()} / {@link #isSubMenu()} so
 * ZAP groups these under one top-level entry like the Burp/Caido menus.
 */
public class SendToInsomniaPopupMenuItem extends PopupMenuItemHttpMessageContainer {

    protected final transient InsomniaResultsPanel panel;
    private final String tool;
    private final boolean runNow;
    private final String parentMenu;

    /**
     * @param label   the item text (e.g. "portscan (insomnia_portscan)")
     * @param parent  the submenu this item sits under (category label), or null for top-level
     * @param tool    the MCP tool name
     * @param runNow  true = run immediately; false = load into the Insomnia tab for review
     */
    public SendToInsomniaPopupMenuItem(String label, String parent, InsomniaResultsPanel panel,
                                       String tool, boolean runNow) {
        super(label);
        this.panel = panel;
        this.tool = tool;
        this.runNow = runNow;
        this.parentMenu = parent;
    }

    @Override
    public String getParentMenuName() {
        return parentMenu != null ? parentMenu : "Send to Insomnia";
    }

    @Override
    public boolean isSubMenu() {
        return true;
    }

    @Override
    protected void performAction(HttpMessage httpMessage) {
        if (httpMessage == null) return;
        // Gate: if we know the connected server lacks this tool, say so cleanly
        // rather than firing a call that returns "Tool not found on server".
        if (tool != null && !panel.serverHasTool(tool)) {
            panel.sendToTool(tool, httpMessage, false); // sendToTool emits the clear message
            return;
        }
        panel.sendToTool(tool, httpMessage, runNow);
    }

    @Override
    protected boolean isButtonEnabledForSelectedHttpMessage(HttpMessage httpMessage) {
        return httpMessage != null && httpMessage.getRequestHeader() != null
                && !httpMessage.getRequestHeader().isEmpty();
    }
}
