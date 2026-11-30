package dev.acc.service;

import dev.acc.common.Db;
import dev.acc.event.EventStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * Derives liveness from heartbeat/activity age and emits events on transitions only.
 * Heartbeat loss never fails a task: sessions become STALE -> UNKNOWN, and expired leases make tasks reclaimable.
 */
@Component
public class LivenessMonitor {
    private static final Logger log = LoggerFactory.getLogger(LivenessMonitor.class);
    private final Db db;
    private final EventStore events;
    private final SettingsService settings;
    private final RunService runs;

    public LivenessMonitor(Db db, EventStore events, SettingsService settings, RunService runs) {
        this.runs = runs;
        this.db = db;
        this.events = events;
        this.settings = settings;
    }

    @Scheduled(fixedDelayString = "${acc.liveness.interval-ms:10000}", initialDelay = 5000)
    @Transactional
    public void sweep() {
        int stale = settings.staleSeconds(), unknown = settings.unknownSeconds();
        var changed = db.list("""
                WITH calc AS (
                  SELECT id, liveness AS old,
                    CASE WHEN process_alive = false THEN 'PROCESS_EXITED'
                         WHEN coalesce(last_heartbeat_at, last_activity_at) < now() - make_interval(secs => ?) THEN 'UNKNOWN'
                         WHEN coalesce(last_heartbeat_at, last_activity_at) < now() - make_interval(secs => ?) THEN 'STALE'
                         ELSE 'OK' END AS new
                  FROM agent_session WHERE status <> 'ENDED')
                UPDATE agent_session s SET liveness = calc.new FROM calc
                WHERE s.id = calc.id AND calc.old <> calc.new
                RETURNING s.id, s.project_id, s.agent_id, calc.old, calc.new,
                  extract(epoch FROM now() - coalesce(s.last_heartbeat_at, s.last_activity_at))::int AS age""", unknown, stale);
        for (Map<String, Object> c : changed) {
            String type = "OK".equals(c.get("new")) ? "agent.connected" : "UNKNOWN".equals(c.get("new")) || "PROCESS_EXITED".equals(c.get("new"))
                    ? "agent.disconnected" : "session.stale";
            events.append(new EventStore.Envelope(dev.acc.common.Ids.next("evt"), type, EventStore.SCHEMA_VERSION,
                    (String) c.get("projectId"), (String) c.get("agentId"), (String) c.get("id"), null, java.time.Instant.now(),
                    "liveness-monitor", "INFERRED", Map.of("from", c.get("old"), "to", c.get("new"), "secondsSinceSignal", c.get("age"))));
        }
        var expired = db.list("""
                UPDATE task_lease l SET expired_notified = true FROM task t
                WHERE t.id = l.task_id AND l.expires_at <= now() AND NOT l.expired_notified AND t.status IN ('ASSIGNED','RUNNING')
                RETURNING l.task_id, l.holder_agent_id, l.holder_session_id, t.project_id""");
        for (Map<String, Object> e : expired) {
            events.append(new EventStore.Envelope(dev.acc.common.Ids.next("evt"), "task.lease.expired", EventStore.SCHEMA_VERSION,
                    (String) e.get("projectId"), (String) e.get("holderAgentId"), (String) e.get("holderSessionId"), (String) e.get("taskId"),
                    java.time.Instant.now(), "liveness-monitor", "INFERRED", Map.of("action", "task is reclaimable; not failed")));
        }
        int limited = runs.sweepLimits();
        if (limited > 0) log.info("limits: {} run(s) exceeded maxRunSeconds -> cancel requested", limited);
        if (!changed.isEmpty() || !expired.isEmpty()) log.info("liveness: {} session transitions, {} leases expired", changed.size(), expired.size());
    }

    /** Retention: events and execution logs older than the configured days are pruned daily. */
    @Scheduled(cron = "0 17 3 * * *")
    @Transactional
    public void retention() {
        int ev = db.update("DELETE FROM event WHERE received_at < now() - make_interval(days => ?)", settings.intValue("retention.event.days", 180));
        int lg = db.update("DELETE FROM execution_log WHERE created_at < now() - make_interval(days => ?)", settings.intValue("retention.execution_log.days", 30));
        db.update("DELETE FROM idempotency_record WHERE created_at < now() - interval '7 days'");
        log.info("retention: deleted {} events, {} log lines", ev, lg);
    }
}
