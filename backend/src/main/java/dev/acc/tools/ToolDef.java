package dev.acc.tools;

import dev.acc.common.In;

import java.util.*;
import java.util.function.Function;

/** One agent-facing tool. Schema is declared compactly as "name:type[!] description" (! = required). */
public record ToolDef(String name, String description, Map<String, Object> inputSchema, boolean mutating, Function<In, Object> handler) {

    public static ToolDef of(String name, String description, boolean mutating, Function<In, Object> handler, String... fields) {
        Map<String, Object> props = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (String f : fields) {
            String[] parts = f.split(" ", 2);
            String[] nt = parts[0].split(":");
            String fname = nt[0];
            String type = nt.length > 1 ? nt[1] : "string";
            boolean req = type.endsWith("!");
            if (req) { type = type.substring(0, type.length() - 1); required.add(fname); }
            Map<String, Object> p = new LinkedHashMap<>();
            if (type.endsWith("[]")) {
                p.put("type", "array");
                p.put("items", Map.of("type", type.substring(0, type.length() - 2)));
            } else {
                p.put("type", type);
            }
            if (parts.length > 1) p.put("description", parts[1]);
            props.put(fname, p);
        }
        if (mutating && !props.containsKey("idempotencyKey"))
            props.put("idempotencyKey", Map.of("type", "string", "description", "Optional. Same key => same result, no re-execution (safe retries)."));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        if (!required.isEmpty()) schema.put("required", required);
        return new ToolDef(name, description, schema, mutating, handler);
    }
}
