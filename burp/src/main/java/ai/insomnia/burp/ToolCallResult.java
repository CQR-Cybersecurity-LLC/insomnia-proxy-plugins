package ai.insomnia.burp;

import java.util.List;
import java.util.Map;

/** Flattened result of an MCP tools/call: the concatenated text + isError flag. */
public final class ToolCallResult {

    public final String text;
    public final boolean isError;
    public final Object raw;      // original result object (for structured content)

    private ToolCallResult(String text, boolean isError, Object raw) {
        this.text = text;
        this.isError = isError;
        this.raw = raw;
    }

    @SuppressWarnings("unchecked")
    public static ToolCallResult from(Object result) {
        if (result == null) return new ToolCallResult("(no result)", false, null);
        if (!(result instanceof Map)) {
            return new ToolCallResult(String.valueOf(result), false, result);
        }
        Map<?, ?> m = (Map<?, ?>) result;
        boolean isErr = Boolean.TRUE.equals(m.get("isError"));

        StringBuilder sb = new StringBuilder();
        Object content = m.get("content");
        if (content instanceof List) {
            for (Object c : (List<?>) content) {
                if (!(c instanceof Map)) { sb.append(String.valueOf(c)); continue; }
                Map<?, ?> cm = (Map<?, ?>) c;
                Object type = cm.get("type");
                if ("text".equals(type)) {
                    sb.append(str(cm.get("text")));
                } else if ("resource".equals(type)) {
                    Object res = cm.get("resource");
                    if (res instanceof Map) {
                        Object txt = ((Map<?, ?>) res).get("text");
                        if (txt != null) sb.append(str(txt));
                        else sb.append("[resource: ").append(str(((Map<?, ?>) res).get("uri"))).append("]");
                    }
                } else if (type != null) {
                    sb.append("[").append(str(type)).append(" content]");
                }
                sb.append('\n');
            }
        }

        // Fall back to structuredContent if there were no text blocks.
        if (sb.length() == 0) {
            Object structured = m.get("structuredContent");
            if (structured != null) sb.append(Json.write(structured));
        }
        if (sb.length() == 0) sb.append(Json.write(m));

        return new ToolCallResult(sb.toString().strip(), isErr, result);
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
