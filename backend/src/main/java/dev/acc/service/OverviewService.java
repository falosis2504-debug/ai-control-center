package dev.acc.service;

import dev.acc.common.Db;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class OverviewService {
    private final Db db;
    private final TaskService tasks;

    public OverviewService(Db db, TaskService tasks) {
        this.db = db;
        this.tasks = tasks;
    }

    public Map<String, Object> overview() {
        Map<String, Object> o = new LinkedHashMap<>();
        // all aggregates are restricted to the caller's visible projects
        String P = Auth.scope("id"), T = Auth.scope("project_id"), S = Auth.scope("project_id");
        o.put("counts", db.one(
                "SELECT (SELECT count(*) FROM project WHERE status <> 'ARCHIVED' AND " + P + ") AS projects_total," +
                " (SELECT count(*) FROM project WHERE status = 'ACTIVE' AND " + P + ") AS projects_active," +
                " (SELECT count(DISTINCT agent_id) FROM agent_session WHERE status <> 'ENDED' AND liveness = 'OK' AND " + S + ") AS agents_running," +
                " (SELECT count(*) FROM agent_session WHERE status <> 'ENDED' AND " + S + ") AS sessions_active," +
                " (SELECT count(*) FROM agent_session WHERE status <> 'ENDED' AND liveness <> 'OK' AND " + S + ") AS sessions_degraded," +
                " (SELECT count(*) FROM task WHERE status = 'RUNNING' AND " + T + ") AS tasks_running," +
                " (SELECT count(*) FROM task WHERE status NOT IN ('DONE','CANCELLED') AND " + T + ") AS tasks_remaining," +
                " (SELECT count(*) FROM task WHERE status = 'FAILED' AND " + T + ") AS tasks_failed," +
                " (SELECT count(*) FROM task WHERE status = 'BLOCKED' AND " + T + ") AS tasks_blocked," +
                " (SELECT count(*) FROM task WHERE status IN ('WAITING_APPROVAL','WAITING_INPUT') AND " + T + ") AS tasks_waiting," +
                " (SELECT count(*) FROM task WHERE status = 'VERIFYING' AND " + T + ") AS tasks_verifying," +
                " (SELECT count(*) FROM task WHERE status = 'REVIEW' AND " + T + ") AS tasks_review," +
                " (SELECT count(*) FROM approval_request WHERE status = 'PENDING' AND " + T + ") AS approvals_pending," +
                " (SELECT count(*) FROM task WHERE assignee_type = 'HUMAN' AND status NOT IN ('DONE','CANCELLED') AND " + T + ") AS human_tasks_open," +
                " (SELECT count(*) FROM conflict WHERE status = 'OPEN' AND " + T + ") AS conflicts_open," +
                " (SELECT count(*) FROM task t JOIN task_lease l ON l.task_id = t.id WHERE t.status IN ('ASSIGNED','RUNNING') AND l.expires_at <= now() AND "
                        + Auth.scope("t.project_id") + ") AS tasks_orphaned").orElseThrow());
        o.put("projects", db.list("""
                SELECT p.id, p.key, p.name, p.phase, p.status,
                  (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status <> 'CANCELLED') AS task_total,
                  (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status = 'DONE') AS task_done,
                  (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status IN ('BLOCKED','FAILED','WAITING_APPROVAL','WAITING_INPUT')) AS task_attention,
                  (SELECT count(*) FROM agent_session s WHERE s.project_id = p.id AND s.status <> 'ENDED') AS sessions_active,
                  (SELECT json_agg(json_build_object('id', t.id, 'key', t.key, 'title', t.title, 'status', t.status,
                       'assignee', CASE t.assignee_type WHEN 'AGENT' THEN (SELECT a.name FROM agent_instance a WHERE a.id = t.assignee_id)
                                                        WHEN 'HUMAN' THEN (SELECT u.name FROM principal u WHERE u.id = t.assignee_id) END)
                       ORDER BY t.updated_at DESC)
                     FROM task t WHERE t.project_id = p.id AND t.status IN ('RUNNING','WAITING_APPROVAL','WAITING_INPUT','BLOCKED','REVIEW')) AS current_tasks
                FROM project p WHERE p.status = 'ACTIVE' AND """ + Auth.scope("p.id") + """
                ORDER BY p.updated_at DESC"""));
        o.put("recentCompleted", db.list("""
                SELECT t.id, t.key, t.title, t.completed_at, p.key AS project_key FROM task t JOIN project p ON p.id = t.project_id
                WHERE t.status = 'DONE' AND """ + Auth.scope("t.project_id") + """
                ORDER BY t.completed_at DESC NULLS LAST LIMIT 8"""));
        o.put("attention", db.list("""
                SELECT t.id, t.key, t.title, t.status, t.blocker, t.updated_at, p.key AS project_key FROM task t JOIN project p ON p.id = t.project_id
                WHERE t.status IN ('BLOCKED','FAILED','WAITING_APPROVAL','WAITING_INPUT') AND """ + Auth.scope("t.project_id") + """
                ORDER BY t.priority, t.updated_at DESC LIMIT 10"""));
        o.put("nextUp", tasks.nextUp(8));
        o.put("recentEvents", db.list("""
                SELECT e.seq, e.event_type, e.occurred_at, e.received_at, e.provenance, e.source, e.payload, e.project_id, e.task_id, e.session_id,
                       e.agent_id, p.key AS project_key, t.key AS task_key, a.name AS agent_name
                FROM event e LEFT JOIN project p ON p.id = e.project_id LEFT JOIN task t ON t.id = e.task_id
                LEFT JOIN agent_instance a ON a.id = e.agent_id WHERE """ + Auth.scope("e.project_id") + """
                ORDER BY e.seq DESC LIMIT 25"""));
        o.put("latestSeq", db.scalar(Long.class, "SELECT coalesce(max(seq), 0) FROM event WHERE " + Auth.scope("project_id")));
        return o;
    }

    public List<Map<String, Object>> events(Long after, Long before, String projectId, String taskId, String sessionId, String type, int limit) {
        return db.listNamed("""
                SELECT e.*, p.key AS project_key, t.key AS task_key, a.name AS agent_name FROM event e
                LEFT JOIN project p ON p.id = e.project_id LEFT JOIN task t ON t.id = e.task_id LEFT JOIN agent_instance a ON a.id = e.agent_id
                WHERE (CAST(:after AS bigint) IS NULL OR e.seq > :after) AND (CAST(:before AS bigint) IS NULL OR e.seq < :before)
                  AND (CAST(:pid AS text) IS NULL OR e.project_id = :pid) AND (CAST(:tid AS text) IS NULL OR e.task_id = :tid)
                  AND (CAST(:sid AS text) IS NULL OR e.session_id = :sid) AND (CAST(:type AS text) IS NULL OR e.event_type LIKE :type)
                  AND """ + Auth.scope("e.project_id") + " ORDER BY e.seq " + (after != null ? "ASC" : "DESC") + " LIMIT :lim",
                ContextService.mapOf("after", after, "before", before, "pid", projectId, "tid", taskId, "sid", sessionId,
                        "type", type == null ? null : type.replace('*', '%'), "lim", limit));
    }

    public List<Map<String, Object>> search(String q) {
        String like = "%" + q + "%";
        String sp = Auth.scope("id"), sc = Auth.scope("project_id");
        // agents are listed only for unscoped callers (an agent may span projects)
        String agents = Auth.unrestricted() ? "UNION ALL (SELECT 'agent', id, provider_id, name, NULL, NULL FROM agent_instance WHERE name ILIKE ? OR model ILIKE ? LIMIT 5) "
                : "UNION ALL (SELECT 'agent', id, provider_id, name, NULL, NULL FROM agent_instance WHERE FALSE AND (? = ? ) LIMIT 1) ";
        return db.list(
                "(SELECT 'project' AS type, id, key AS label, name AS title, NULL AS status, id AS project_id FROM project WHERE (key ILIKE ? OR name ILIKE ?) AND " + sp + " LIMIT 5) " +
                "UNION ALL (SELECT 'task', id, key, title, status, project_id FROM task WHERE (key ILIKE ? OR title ILIKE ?) AND " + sc + " ORDER BY updated_at DESC LIMIT 10) " +
                agents +
                "UNION ALL (SELECT 'session', id, provider_id, coalesce(provider_session_id, id), status, project_id FROM agent_session " +
                "  WHERE (id ILIKE ? OR provider_session_id ILIKE ? OR git_branch ILIKE ?) AND " + sc + " LIMIT 5) " +
                "UNION ALL (SELECT 'context', id, kind, title, NULL, project_id FROM shared_context WHERE status = 'ACTIVE' AND title ILIKE ? AND (scope = 'GLOBAL' OR " + sc + ") LIMIT 5) " +
                "UNION ALL (SELECT 'decision', id, 'ADR-' || number, title, status, project_id FROM decision_record WHERE title ILIKE ? AND " + sc + " LIMIT 5)",
                like, like, like, like, like, like, like, like, like, like, like);
    }
}
