package dev.acc.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Versioned policy: GLOBAL (common security/cost/record rules) -> PROJECT (customer specifics) -> task overrides.
 * Only human operators publish versions; agent-authored text never becomes policy. Runs snapshot the version refs.
 */
@Service
public class PolicyService {
    private final Db db;
    private final EventStore events;
    private final AuditService audit;

    public PolicyService(Db db, EventStore events, AuditService audit) {
        this.db = db;
        this.events = events;
        this.audit = audit;
    }

    public record Effective(ObjectNode body, Map<String, Object> refs) {
        public JsonNode at(String path) {
            JsonNode n = body;
            for (String p : path.split("\\.")) { n = n == null ? null : n.get(p); }
            return n == null || n.isNull() || n.isMissingNode() ? null : n;
        }
        public int intAt(String path, int def) { JsonNode n = at(path); return n == null ? def : n.asInt(def); }
    }

    public Effective effective(String projectId, JsonNode taskOverrides) {
        ObjectNode merged = db.mapper().createObjectNode();
        Map<String, Object> refs = new LinkedHashMap<>();
        db.one("SELECT version, body FROM policy_version WHERE scope = 'GLOBAL' ORDER BY version DESC LIMIT 1").ifPresent(r -> {
            merge(merged, (JsonNode) r.get("body"));
            refs.put("global", r.get("version"));
        });
        if (projectId != null)
            db.one("SELECT version, body FROM policy_version WHERE scope = 'PROJECT' AND project_id = ? ORDER BY version DESC LIMIT 1", projectId)
                    .ifPresent(r -> { merge(merged, (JsonNode) r.get("body")); refs.put("project", r.get("version")); });
        if (taskOverrides != null && taskOverrides.isObject() && taskOverrides.size() > 0) {
            merge(merged, taskOverrides);
            refs.put("taskOverrides", true);
        }
        return new Effective(merged, refs);
    }

    /** Deep merge objects; arrays and scalars replace. */
    static void merge(ObjectNode into, JsonNode from) {
        if (from == null || !from.isObject()) return;
        from.fields().forEachRemaining(e -> {
            JsonNode cur = into.get(e.getKey());
            if (cur != null && cur.isObject() && e.getValue().isObject()) merge((ObjectNode) cur, e.getValue());
            else into.set(e.getKey(), e.getValue().deepCopy());
        });
    }

    @Transactional
    public Map<String, Object> publish(String scope, String projectId, JsonNode body, String note) {
        var me = Auth.requireOperator();
        if (!"GLOBAL".equals(scope) && !"PROJECT".equals(scope)) throw ApiException.bad("scope must be GLOBAL or PROJECT");
        if ("PROJECT".equals(scope) && projectId == null) throw ApiException.bad("projectId required");
        if (body == null || !body.isObject()) throw ApiException.bad("body must be a JSON object");
        validate(body);
        Integer next = db.scalar(Integer.class, "SELECT coalesce(max(version), 0) + 1 FROM policy_version WHERE scope = ? AND coalesce(project_id,'') = coalesce(?, '')",
                scope, "GLOBAL".equals(scope) ? null : projectId);
        String id = Ids.next("pol");
        db.update("INSERT INTO policy_version(id, scope, project_id, version, body, note, created_by) VALUES (?,?,?,?,?::jsonb,?,?)",
                id, scope, "GLOBAL".equals(scope) ? null : projectId, next, db.json(body), note, me.id());
        events.record("policy.published", projectId, null, null, null, Map.of("scope", scope, "version", next));
        audit.record("policy.publish", "policy", id, projectId, null, Map.of("scope", scope, "version", next, "note", String.valueOf(note)));
        return db.one("SELECT * FROM policy_version WHERE id = ?", id).orElseThrow();
    }

    /** Rejects malformed rules up front (bad regex would otherwise fail inside every hook). */
    static void validate(JsonNode body) {
        JsonNode rules = body.get("commandRules");
        if (rules != null) {
            if (!rules.isArray()) throw ApiException.bad("commandRules must be an array");
            for (JsonNode r : rules) {
                String a = r.path("action").asText();
                if (!List.of("DENY", "ASK", "ALLOW").contains(a)) throw ApiException.bad("commandRules.action must be DENY|ASK|ALLOW");
                try { Pattern.compile(r.path("pattern").asText()); } catch (Exception e) { throw ApiException.bad("invalid regex in commandRules: " + r.path("id").asText()); }
            }
        }
        JsonNode budget = body.get("budget");
        if (budget != null && !budget.isNull() && (!budget.has("amount") || !budget.has("currency")))
            throw ApiException.bad("budget needs amount and currency");
    }

    public List<Map<String, Object>> versions(String projectId) {
        if (projectId != null) Auth.checkProject(projectId);
        return db.list("""
                SELECT * FROM policy_version WHERE scope = 'GLOBAL' OR (?::text IS NOT NULL AND project_id = ?)
                ORDER BY scope, version DESC""", projectId, projectId);
    }
}
