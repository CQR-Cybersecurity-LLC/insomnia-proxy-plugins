package ai.insomnia.burp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One MCP tool as returned by tools/list, with its parsed input schema. */
public final class ToolDef {

    public final String name;
    public final String description;
    public final Map<String, Object> inputSchema;   // raw JSON-schema object
    public final List<Param> params;                // flattened top-level properties
    public final List<String> required;

    private ToolDef(String name, String description, Map<String, Object> schema,
                    List<Param> params, List<String> required) {
        this.name = name;
        this.description = description;
        this.inputSchema = schema;
        this.params = params;
        this.required = required;
    }

    /** A single top-level argument of a tool. */
    public static final class Param {
        public final String name;
        public final String type;        // string | integer | number | boolean | array | object | mixed
        public final boolean required;
        public final String description;
        public final Object defaultValue;

        Param(String name, String type, boolean required, String description, Object defaultValue) {
            this.name = name;
            this.type = type;
            this.required = required;
            this.description = description;
            this.defaultValue = defaultValue;
        }

        public boolean isBoolean() { return "boolean".equals(type); }
        public boolean isNumeric() { return "integer".equals(type) || "number".equals(type); }
    }

    @SuppressWarnings("unchecked")
    public static ToolDef from(Map<?, ?> m) {
        String name = str(m.get("name"));
        String desc = str(m.get("description"));
        Map<String, Object> schema = new LinkedHashMap<>();
        Object sc = m.get("inputSchema");
        if (sc instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) sc).entrySet()) {
                schema.put(String.valueOf(e.getKey()), e.getValue());
            }
        }

        List<String> required = new ArrayList<>();
        Object req = schema.get("required");
        if (req instanceof List) {
            for (Object r : (List<?>) req) required.add(String.valueOf(r));
        }

        List<Param> params = new ArrayList<>();
        Object props = schema.get("properties");
        if (props instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) props).entrySet()) {
                String pName = String.valueOf(e.getKey());
                Map<?, ?> pSchema = (e.getValue() instanceof Map) ? (Map<?, ?>) e.getValue() : null;
                String type = resolveType(pSchema);
                String pDesc = pSchema != null ? str(pSchema.get("description")) : "";
                Object def = pSchema != null ? pSchema.get("default") : null;
                params.add(new Param(pName, type, required.contains(pName), pDesc, def));
            }
        }
        // required params first, then alphabetical
        params.sort((a, b) -> {
            if (a.required != b.required) return a.required ? -1 : 1;
            return a.name.compareToIgnoreCase(b.name);
        });
        return new ToolDef(name, desc, schema, params, required);
    }

    /** Resolve a JSON-schema fragment to a simple type name, unwrapping anyOf/null. */
    private static String resolveType(Map<?, ?> schema) {
        if (schema == null) return "string";
        Object t = schema.get("type");
        if (t instanceof String) return (String) t;
        // FastMCP emits anyOf:[{type:X},{type:null}] for Optional[X].
        Object anyOf = schema.get("anyOf");
        if (anyOf == null) anyOf = schema.get("oneOf");
        if (anyOf instanceof List) {
            for (Object o : (List<?>) anyOf) {
                if (o instanceof Map) {
                    Object ot = ((Map<?, ?>) o).get("type");
                    if (ot instanceof String && !"null".equals(ot)) return (String) ot;
                }
            }
        }
        return "string";
    }

    /** One-line summary for a dropdown/list cell. */
    public String shortDescription() {
        String d = description == null ? "" : description.strip();
        int nl = d.indexOf('\n');
        if (nl >= 0) d = d.substring(0, nl);
        d = d.replaceAll("\\s+", " ").strip();
        return d.length() > 110 ? d.substring(0, 110) + "…" : d;
    }

    public Param param(String pname) {
        for (Param p : params) if (p.name.equals(pname)) return p;
        return null;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    @Override public String toString() { return name; }
}
