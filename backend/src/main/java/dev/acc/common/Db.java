package dev.acc.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.postgresql.util.PGobject;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Thin JDBC helper. Read models are returned as ordered maps with camelCase keys, jsonb parsed to JsonNode and
 * timestamps converted to Instant, so they serialise straight to the API contract.
 */
@Component
public class Db {
    private final JdbcClient jdbc;
    private final ObjectMapper om;
    private final RowMapper<Map<String, Object>> mapper;

    public Db(JdbcClient jdbc, ObjectMapper om) {
        this.jdbc = jdbc;
        this.om = om;
        this.mapper = (rs, n) -> {
            ResultSetMetaData md = rs.getMetaData();
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                Object v = rs.getObject(i);
                if (v instanceof PGobject pg && pg.getType() != null && pg.getType().startsWith("json")) {
                    v = parse(pg.getValue());
                } else if (v instanceof Timestamp ts) {
                    v = ts.toInstant();
                } else if (v instanceof java.sql.Date d) {
                    v = d.toLocalDate();
                }
                row.put(camel(md.getColumnLabel(i)), v);
            }
            return row;
        };
    }

    public JdbcClient jdbc() { return jdbc; }

    public JdbcClient.StatementSpec sql(String sql) { return jdbc.sql(sql); }

    public List<Map<String, Object>> list(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (Object p : params) spec = spec.param(p);
        return spec.query(mapper).list();
    }

    public List<Map<String, Object>> listNamed(String sql, Map<String, ?> params) {
        return jdbc.sql(sql).params(params).query(mapper).list();
    }

    public Optional<Map<String, Object>> one(String sql, Object... params) {
        List<Map<String, Object>> l = list(sql, params);
        return l.isEmpty() ? Optional.empty() : Optional.of(l.get(0));
    }

    public Map<String, Object> require(String what, String sql, Object id) {
        return one(sql, id).orElseThrow(() -> ApiException.notFound(what, id));
    }

    public int update(String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (Object p : params) spec = spec.param(p);
        return spec.update();
    }

    public <T> T scalar(Class<T> type, String sql, Object... params) {
        var spec = jdbc.sql(sql);
        for (Object p : params) spec = spec.param(p);
        return spec.query(type).optional().orElse(null);
    }

    /** jsonb parameter value (use with ?::jsonb). */
    public String json(Object o) {
        try {
            return o == null ? null : (o instanceof String s ? s : om.writeValueAsString(o));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JsonNode parse(String s) {
        try {
            return s == null ? null : om.readTree(s);
        } catch (Exception e) {
            return om.getNodeFactory().textNode(s);
        }
    }

    public ObjectMapper mapper() { return om; }

    static String camel(String snake) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : snake.toCharArray()) {
            if (c == '_') { up = true; continue; }
            sb.append(up ? Character.toUpperCase(c) : c);
            up = false;
        }
        return sb.toString();
    }
}
