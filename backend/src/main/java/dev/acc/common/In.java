package dev.acc.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;

import java.util.ArrayList;
import java.util.List;

/** Typed accessors over a JSON tool/API input with consistent VALIDATION_ERROR messages. */
public record In(JsonNode node) {
    public static In of(JsonNode n) { return new In(n == null ? NullNode.getInstance() : n); }

    public boolean has(String f) { return node.hasNonNull(f); }

    public String str(String f) {
        JsonNode v = node.get(f);
        return v == null || v.isNull() ? null : (v.isTextual() ? v.asText() : v.toString());
    }

    public String str(String f, String def) { String s = str(f); return s == null || s.isBlank() ? def : s; }

    public String req(String f) {
        String s = str(f);
        if (s == null || s.isBlank()) throw ApiException.bad("'" + f + "' is required");
        return s;
    }

    public Integer integer(String f) { JsonNode v = node.get(f); return v == null || v.isNull() ? null : v.asInt(); }

    public int integer(String f, int def) { Integer i = integer(f); return i == null ? def : i; }

    public Long lng(String f) { JsonNode v = node.get(f); return v == null || v.isNull() ? null : v.asLong(); }

    public Boolean bool(String f) { JsonNode v = node.get(f); return v == null || v.isNull() ? null : v.asBoolean(); }

    public boolean bool(String f, boolean def) { Boolean b = bool(f); return b == null ? def : b; }

    public JsonNode json(String f) { JsonNode v = node.get(f); return v == null || v.isNull() ? null : v; }

    public In obj(String f) { return In.of(node.get(f)); }

    public List<String> strings(String f) {
        List<String> out = new ArrayList<>();
        JsonNode v = node.get(f);
        if (v != null && v.isArray()) v.forEach(x -> out.add(x.isTextual() ? x.asText() : x.toString()));
        else if (v != null && v.isTextual() && !v.asText().isBlank()) out.add(v.asText());
        return out;
    }

    public List<In> list(String f) {
        List<In> out = new ArrayList<>();
        JsonNode v = node.get(f);
        if (v != null && v.isArray()) v.forEach(x -> out.add(In.of(x)));
        return out;
    }

    public String oneOf(String f, String def, String... allowed) {
        String s = str(f, def);
        if (s == null) return null;
        for (String a : allowed) if (a.equals(s)) return s;
        throw ApiException.bad("'" + f + "' must be one of " + String.join(",", allowed) + " (got " + s + ")");
    }
}
