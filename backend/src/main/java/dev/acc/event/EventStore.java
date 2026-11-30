package dev.acc.event;

import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.SecretMasker;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Append-only event log. Deduplicates on eventId (ON CONFLICT DO NOTHING) so producers can retry safely.
 * Every state change in the services is recorded here in the same transaction; SSE fan-out happens after commit.
 */
@Service
public class EventStore {
    public static final String SCHEMA_VERSION = "1.0";
    private final Db db;
    private final EventBus bus;

    public EventStore(Db db, EventBus bus) {
        this.db = db;
        this.bus = bus;
    }

    public record Envelope(String eventId, String eventType, String schemaVersion, String projectId, String agentId,
                           String sessionId, String taskId, Instant timestamp, String source, String provenance,
                           Object payload) {
        public static Envelope of(String type, String projectId, String agentId, String sessionId, String taskId,
                                  String source, String provenance, Object payload) {
            return new Envelope(Ids.next("evt"), type, SCHEMA_VERSION, projectId, agentId, sessionId, taskId,
                    Instant.now(), source, provenance, payload);
        }
    }

    private static final ThreadLocal<Envelope> PRODUCER = new ThreadLocal<>();

    /**
     * Runs an ingest handler so that the first event it records carries the producer's eventId/timestamp/source/provenance.
     * That makes producer retries dedupe naturally on eventId.
     */
    public <T> T withProducerEnvelope(Envelope producer, java.util.function.Supplier<T> body) {
        PRODUCER.set(producer);
        try {
            return body.get();
        } finally {
            PRODUCER.remove();
        }
    }

    /** True if the producer envelope was not used by the handler (caller should store a receipt). */
    public boolean producerPending() { return PRODUCER.get() != null; }

    /** @return the assigned sequence number, or null when the eventId was already stored (duplicate). */
    public Long append(Envelope e) {
        Envelope p = PRODUCER.get();
        if (p != null) {
            PRODUCER.remove();
            e = new Envelope(p.eventId(), e.eventType(), p.schemaVersion(), e.projectId(), e.agentId(), e.sessionId(), e.taskId(),
                    p.timestamp() == null ? e.timestamp() : p.timestamp(), p.source(), p.provenance() == null ? e.provenance() : p.provenance(),
                    e.payload());
        }
        String payload = SecretMasker.mask(db.json(e.payload() == null ? Map.of() : e.payload()));
        Long seq = db.scalar(Long.class, """
                INSERT INTO event(event_id, schema_version, event_type, project_id, agent_id, session_id, task_id,
                                  occurred_at, source, provenance, principal_id, payload)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
                ON CONFLICT (event_id) DO NOTHING RETURNING seq""",
                e.eventId(), e.schemaVersion() == null ? SCHEMA_VERSION : e.schemaVersion(), e.eventType(),
                e.projectId(), e.agentId(), e.sessionId(), e.taskId(),
                java.sql.Timestamp.from(e.timestamp() == null ? Instant.now() : e.timestamp()),
                e.source() == null ? "api" : e.source(), e.provenance() == null ? "REPORTED" : e.provenance(),
                Auth.current().id(), payload);
        if (seq != null) publishAfterCommit(seq, e);
        return seq;
    }

    /** Convenience for service-internal state changes. */
    public Long record(String type, String projectId, String agentId, String sessionId, String taskId, Object payload) {
        return append(Envelope.of(type, projectId, agentId, sessionId, taskId, "control-plane", "OBSERVED", payload));
    }

    public boolean exists(String eventId) {
        return Boolean.TRUE.equals(db.scalar(Boolean.class, "SELECT EXISTS(SELECT 1 FROM event WHERE event_id = ?)", eventId));
    }

    private void publishAfterCommit(long seq, Envelope e) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("seq", seq);
        msg.put("eventType", e.eventType());
        msg.put("projectId", e.projectId());
        msg.put("taskId", e.taskId());
        msg.put("sessionId", e.sessionId());
        msg.put("agentId", e.agentId());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { bus.publish(msg); }
            });
        } else {
            bus.publish(msg);
        }
    }

}
