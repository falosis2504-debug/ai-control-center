package dev.acc.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.event.EventStore;
import dev.acc.tools.ToolService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

/**
 * Accepts standard event envelopes (docs/07-event-schema.md) from adapters, hooks and collectors.
 * - dedup: eventId (advisory lock + unique index) -> "duplicate", handler not re-run
 * - each event maps to the same tool handler agents call directly, so rules (leases, transitions) are identical
 * - per-event result; one bad event never rejects the batch
 */
@Service
public class IngestService {
    static final Map<String, String> TOOL_FOR_EVENT = Map.ofEntries(
            Map.entry("agent.registered", "register_agent"), Map.entry("agent.connected", "register_agent"),
            Map.entry("session.started", "register_session"), Map.entry("session.heartbeat", "send_heartbeat"),
            Map.entry("session.activity", "report_activity"), Map.entry("session.ended", "close_session"),
            Map.entry("task.created", "create_task"), Map.entry("task.assigned", "claim_task"), Map.entry("task.started", "start_task"),
            Map.entry("task.progress.updated", "update_task_progress"), Map.entry("task.blocked", "report_blocker"),
            Map.entry("task.completed", "complete_task"), Map.entry("task.failed", "fail_task"),
            Map.entry("context.updated", "update_shared_context"), Map.entry("decision.published", "publish_decision"),
            Map.entry("skill.loaded", "record_skill_execution"), Map.entry("artifact.created", "publish_artifact"),
            Map.entry("approval.requested", "request_human_approval"), Map.entry("handoff.created", "create_handoff"),
            Map.entry("handoff.accepted", "accept_handoff"), Map.entry("file.touched", "record_file_activity"),
            Map.entry("token.usage", "report_token_usage"));
    /** Human-only or derived events can never be injected by producers. */
    static final Set<String> NOT_INGESTIBLE = Set.of("approval.resolved", "task.reassigned", "conflict.detected", "agent.disconnected",
            "task.lease.expired", "session.stale");
    static final Set<String> SUPPORTED_SCHEMA = Set.of("1.0");

    private final Db db;
    private final EventStore events;
    private final ToolService tools;
    private final TransactionTemplate tx;

    public IngestService(Db db, EventStore events, ToolService tools, TransactionTemplate tx) {
        this.db = db;
        this.events = events;
        this.tools = tools;
        this.tx = tx;
    }

    public Map<String, Object> ingest(JsonNode body) {
        List<JsonNode> batch = new ArrayList<>();
        if (body.isArray()) body.forEach(batch::add);
        else if (body.has("events")) body.get("events").forEach(batch::add);
        else batch.add(body);
        if (batch.size() > 500) throw ApiException.bad("max 500 events per batch");
        List<Map<String, Object>> results = new ArrayList<>();
        for (JsonNode e : batch) results.add(one(e));
        return Map.of("results", results);
    }

    private Map<String, Object> one(JsonNode e) {
        Map<String, Object> r = new LinkedHashMap<>();
        String eventId = text(e, "eventId");
        String type = text(e, "eventType");
        r.put("eventId", eventId);
        try {
            if (eventId == null || type == null) throw ApiException.bad("eventId and eventType are required");
            String sv = Optional.ofNullable(text(e, "schemaVersion")).orElse("1.0");
            if (!SUPPORTED_SCHEMA.contains(sv)) throw ApiException.bad("Unsupported schemaVersion " + sv + " (supported: " + SUPPORTED_SCHEMA + ")");
            if (NOT_INGESTIBLE.contains(type)) throw ApiException.forbidden("NOT_INGESTIBLE", type + " cannot be submitted by producers");
            Instant ts = text(e, "timestamp") == null ? Instant.now() : Instant.parse(text(e, "timestamp"));
            EventStore.Envelope env = new EventStore.Envelope(eventId, type, sv, text(e, "projectId"), text(e, "agentId"),
                    text(e, "sessionId"), text(e, "taskId"), ts, Optional.ofNullable(text(e, "source")).orElse("adapter"),
                    Optional.ofNullable(text(e, "provenance")).orElse("REPORTED"), e.get("payload"));
            String tool = TOOL_FOR_EVENT.get(type);
            ObjectNode input = merged(e, ts);
            Object out = tx.execute(st -> {
                db.scalar(Integer.class, "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtext(?))) x", eventId);
                if (events.exists(eventId)) return DUP;
                if (tool == null) {                       // unknown/custom type: store as-is (forward compatible)
                    events.append(env);
                    return Map.of();
                }
                Object res = events.withProducerEnvelope(env, () -> {
                    Object x = tools.call(tool, input).body();
                    if (events.producerPending() && !"session.heartbeat".equals(type)) events.append(env);  // receipt for dedup
                    return x;
                });
                return res;
            });
            if (out == DUP) { r.put("status", "duplicate"); return r; }
            r.put("status", "accepted");
            r.put("result", out);
        } catch (ApiException ex) {
            r.put("status", "rejected");
            r.put("error", Map.of("code", ex.code(), "message", ex.getMessage()));
        } catch (Exception ex) {
            r.put("status", "rejected");
            r.put("error", Map.of("code", "INVALID_EVENT", "message", String.valueOf(ex.getMessage())));
        }
        return r;
    }

    private static final Object DUP = new Object();

    private ObjectNode merged(JsonNode e, Instant ts) {
        ObjectNode in = e.has("payload") && e.get("payload").isObject() ? ((ObjectNode) e.get("payload")).deepCopy() : db.mapper().createObjectNode();
        for (String f : List.of("projectId", "agentId", "sessionId", "taskId"))
            if (!in.has(f) && e.hasNonNull(f)) in.put(f, e.get(f).asText());
        if (!in.has("timestamp")) in.put("timestamp", ts.toString());
        // Offline producers may not know our sessionId yet: resolve it from (provider, providerSessionId).
        if (!in.hasNonNull("sessionId") && in.hasNonNull("provider") && in.hasNonNull("providerSessionId")
                && !"session.started".equals(e.path("eventType").asText())) {
            db.one("SELECT id, agent_id, project_id FROM agent_session WHERE provider_id = ? AND provider_session_id = ?",
                    in.get("provider").asText(), in.get("providerSessionId").asText()).ifPresent(r -> {
                in.put("sessionId", (String) r.get("id"));
                if (!in.hasNonNull("agentId")) in.put("agentId", (String) r.get("agentId"));
                if (!in.hasNonNull("projectId") && r.get("projectId") != null) in.put("projectId", (String) r.get("projectId"));
            });
        }
        return in;
    }

    private static String text(JsonNode n, String f) {
        return n.hasNonNull(f) ? n.get(f).asText() : null;
    }
}
