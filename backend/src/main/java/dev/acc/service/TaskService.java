package dev.acc.service;

import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import dev.acc.security.Principal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class TaskService {
    static final String TASK_SELECT = """
            SELECT t.*, p.key AS project_key, p.name AS project_name,
              (SELECT count(*) FROM task_checklist c WHERE c.task_id = t.id) AS checklist_total,
              (SELECT count(*) FROM task_checklist c WHERE c.task_id = t.id AND c.done) AS checklist_done,
              CASE t.assignee_type WHEN 'AGENT' THEN (SELECT a.name FROM agent_instance a WHERE a.id = t.assignee_id)
                                   WHEN 'HUMAN' THEN (SELECT u.name FROM principal u WHERE u.id = t.assignee_id) END AS assignee_name,
              CASE WHEN t.assignee_type = 'AGENT' THEN (SELECT a.provider_id FROM agent_instance a WHERE a.id = t.assignee_id) END AS assignee_provider,
              l.holder_agent_id AS lease_holder_agent_id, l.holder_session_id AS lease_holder_session_id, l.expires_at AS lease_expires_at,
              (l.expires_at IS NOT NULL AND l.expires_at > now()) AS lease_active,
              (t.status IN ('ASSIGNED','RUNNING') AND t.assignee_type = 'AGENT'
                 AND (l.task_id IS NULL OR l.expires_at <= now())) AS orphaned,
              (SELECT count(*) FROM task_dependency d JOIN task dt ON dt.id = d.depends_on_task_id
                 WHERE d.task_id = t.id AND dt.status <> 'DONE') AS unmet_dependencies,
              (SELECT count(*) FROM approval_request a WHERE a.task_id = t.id AND a.status = 'PENDING') AS pending_approvals,
              (SELECT count(*) FROM task_session ts JOIN agent_session s ON s.id = ts.session_id
                 WHERE ts.task_id = t.id AND ts.unlinked_at IS NULL AND s.status <> 'ENDED') AS active_sessions
            FROM task t JOIN project p ON p.id = t.project_id
            LEFT JOIN task_lease l ON l.task_id = t.id
            """;

    private final Db db;
    private final EventStore events;
    private final ProjectService projects;
    private final AgentService agents;
    private final SettingsService settings;
    private final ConflictService conflicts;

    public TaskService(Db db, EventStore events, ProjectService projects, AgentService agents, SettingsService settings,
                       ConflictService conflicts) {
        this.db = db;
        this.events = events;
        this.projects = projects;
        this.agents = agents;
        this.settings = settings;
        this.conflicts = conflicts;
    }

    // ------------------------------------------------------------------ reads
    public List<Map<String, Object>> list(Map<String, String> f) {
        StringBuilder sql = new StringBuilder(TASK_SELECT).append(" WHERE ").append(Auth.scope("t.project_id"));
        Map<String, Object> p = new HashMap<>();
        if (f.get("projectId") != null) { sql.append(" AND t.project_id = :pid"); p.put("pid", projects.resolveId(f.get("projectId"))); }
        if (f.get("status") != null) { sql.append(" AND t.status IN (:st)"); p.put("st", List.of(f.get("status").split(","))); }
        if ("true".equals(f.get("remaining"))) sql.append(" AND t.status NOT IN ('DONE','CANCELLED')");
        if (f.get("assigneeId") != null) { sql.append(" AND t.assignee_id = :aid"); p.put("aid", f.get("assigneeId")); }
        if (f.get("assigneeType") != null) { sql.append(" AND t.assignee_type = :at"); p.put("at", f.get("assigneeType")); }
        if (f.get("priority") != null) { sql.append(" AND t.priority IN (:pr)"); p.put("pr", List.of(f.get("priority").split(","))); }
        if (f.get("provider") != null) {
            sql.append(" AND t.assignee_type = 'AGENT' AND EXISTS (SELECT 1 FROM agent_instance a WHERE a.id = t.assignee_id AND a.provider_id = :prov)");
            p.put("prov", f.get("provider"));
        }
        if (f.get("sessionId") != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM task_session ts WHERE ts.task_id = t.id AND ts.session_id = :sid)");
            p.put("sid", f.get("sessionId"));
        }
        if (f.get("q") != null) { sql.append(" AND (t.title ILIKE :q OR t.key ILIKE :q)"); p.put("q", "%" + f.get("q") + "%"); }
        sql.append(" ").append("""
                 ORDER BY CASE t.status WHEN 'RUNNING' THEN 0 WHEN 'WAITING_APPROVAL' THEN 1 WHEN 'WAITING_INPUT' THEN 1
                   WHEN 'BLOCKED' THEN 2 WHEN 'FAILED' THEN 2 WHEN 'REVIEW' THEN 3 WHEN 'ASSIGNED' THEN 4 WHEN 'READY' THEN 5
                   WHEN 'BACKLOG' THEN 6 ELSE 9 END, t.priority, t.updated_at DESC LIMIT :lim""");
        p.put("lim", Integer.parseInt(f.getOrDefault("limit", "500")));
        List<Map<String, Object>> rows = db.listNamed(sql.toString(), p);
        rows.forEach(TaskService::decorate);
        return rows;
    }

    public Map<String, Object> get(String idOrKey) {
        String id = resolveId(idOrKey);
        Map<String, Object> t = db.one(TASK_SELECT + " WHERE t.id = ?", id).orElseThrow();
        Auth.checkProject((String) t.get("projectId"));
        decorate(t);
        t.put("checklist", db.list("SELECT * FROM task_checklist WHERE task_id = ? ORDER BY sort_order, id", id));
        t.put("dependencies", db.list("""
                SELECT dt.id, dt.key, dt.title, dt.status FROM task_dependency d JOIN task dt ON dt.id = d.depends_on_task_id
                WHERE d.task_id = ? ORDER BY dt.key""", id));
        t.put("dependents", db.list("""
                SELECT dt.id, dt.key, dt.title, dt.status FROM task_dependency d JOIN task dt ON dt.id = d.task_id
                WHERE d.depends_on_task_id = ? ORDER BY dt.key""", id));
        t.put("sessions", db.list("""
                SELECT ts.role, ts.linked_at, ts.unlinked_at, s.id, s.status, s.liveness, s.provider_id, s.git_branch, s.tmux_pane,
                       a.name AS agent_name FROM task_session ts JOIN agent_session s ON s.id = ts.session_id
                JOIN agent_instance a ON a.id = s.agent_id WHERE ts.task_id = ? ORDER BY ts.linked_at DESC""", id));
        t.put("assignments", db.list("SELECT * FROM task_assignment WHERE task_id = ? ORDER BY assigned_at DESC", id));
        t.put("approvals", db.list("SELECT * FROM approval_request WHERE task_id = ? ORDER BY created_at DESC", id));
        t.put("handoffs", db.list("SELECT * FROM handoff WHERE task_id = ? ORDER BY created_at DESC", id));
        t.put("artifacts", db.list("SELECT * FROM artifact WHERE task_id = ? ORDER BY created_at DESC", id));
        t.put("decisions", db.list("SELECT * FROM decision_record WHERE task_id = ? ORDER BY number", id));
        t.put("skills", db.list("SELECT * FROM skill_execution WHERE task_id = ? ORDER BY created_at DESC", id));
        t.put("events", db.list("SELECT * FROM event WHERE task_id = ? ORDER BY seq DESC LIMIT 100", id));
        return t;
    }

    /** Progress is derived from the checklist (evidence-based). Agent self-reports are shown separately and labelled. */
    static void decorate(Map<String, Object> t) {
        long total = ((Number) t.getOrDefault("checklistTotal", 0)).longValue();
        long done = ((Number) t.getOrDefault("checklistDone", 0)).longValue();
        Map<String, Object> progress = new LinkedHashMap<>();
        if ("DONE".equals(t.get("status"))) {
            progress.put("percent", 100); progress.put("source", "STATUS");
        } else if (total > 0) {
            progress.put("percent", (int) Math.floor(done * 100.0 / total)); progress.put("source", "CHECKLIST");
        } else if (t.get("reportedProgress") != null) {
            progress.put("percent", t.get("reportedProgress")); progress.put("source", "SELF_REPORTED");
        } else {
            progress.put("percent", null); progress.put("source", "NONE");
        }
        progress.put("done", done);
        progress.put("total", total);
        t.put("progress", progress);
    }

    public String resolveId(String idOrKey) {
        if (idOrKey == null || idOrKey.isBlank()) throw ApiException.bad("'taskId' is required");
        return db.one("SELECT id FROM task WHERE id = ? OR key = upper(?)", idOrKey, idOrKey)
                .map(r -> (String) r.get("id")).orElseThrow(() -> ApiException.notFound("Task", idOrKey));
    }

    private Map<String, Object> lock(String id) {
        Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ? FOR UPDATE", id).orElseThrow(() -> ApiException.notFound("Task", id));
        Auth.checkProject((String) t.get("projectId"));   // every mutation path goes through here
        return t;
    }

    // ------------------------------------------------------------------ create / edit
    @Transactional
    public Map<String, Object> create(In in) {
        Principal me = Auth.requireWrite();
        String projectId = projects.resolveFrom(in).orElseThrow(() -> ApiException.bad("projectId or projectKey is required"));
        Auth.checkProject(projectId);
        String title = in.req("title").trim();
        String status = in.oneOf("status", "BACKLOG", "BACKLOG", "READY");
        var seq = db.one("UPDATE project SET task_seq = task_seq + 1, updated_at = now() WHERE id = ? RETURNING key, task_seq", projectId).orElseThrow();
        String key = seq.get("key") + "-" + seq.get("taskSeq");
        String id = Ids.next("tsk");
        String assigneeType = in.oneOf("assigneeType", "NONE", "NONE", "AGENT", "HUMAN");
        String assigneeId = in.str("assigneeId");
        if (!"NONE".equals(assigneeType) && assigneeId == null) throw ApiException.bad("assigneeId required with assigneeType");
        if (!"NONE".equals(assigneeType) && Set.of("BACKLOG", "READY").contains(status)) status = "ASSIGNED";
        db.update("""
                INSERT INTO task(id, project_id, key, title, description, type, priority, status, assignee_type, assignee_id,
                  milestone_id, expected_output, acceptance_criteria, requires_review, planned_files, next_action, created_by)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?)""",
                id, projectId, key, title, in.str("description"), in.str("type", "FEATURE"),
                in.oneOf("priority", "P2", "P0", "P1", "P2", "P3"), status, assigneeType, assigneeId,
                in.str("milestoneId"), in.str("expectedOutput"), in.str("acceptanceCriteria"), in.bool("requiresReview", false),
                db.json(in.strings("plannedFiles")), in.str("nextAction"), me.id());
        int i = 0;
        for (String item : in.strings("checklist")) addChecklistRow(id, item, i++);
        for (String dep : in.strings("dependsOn")) addDependency(id, resolveId(dep));
        if (!"NONE".equals(assigneeType)) recordAssignment(id, assigneeType, assigneeId, me.id(), "initial");

        List<Map<String, Object>> dups = db.list("""
                SELECT id, key, title FROM task WHERE project_id = ? AND id <> ? AND status NOT IN ('DONE','CANCELLED')
                  AND lower(regexp_replace(title, '\\s+', ' ', 'g')) = lower(regexp_replace(?, '\\s+', ' ', 'g'))""", projectId, id, title);
        if (!dups.isEmpty())
            conflicts.open(projectId, "DUPLICATE_TASK", id, Map.of("task", key, "duplicates", dups.stream().map(d -> d.get("key")).toList()));
        events.record("task.created", projectId, null, in.str("sessionId"), id, Map.of("key", key, "title", title, "status", status));
        Map<String, Object> out = get(id);
        if (!dups.isEmpty()) out.put("warnings", List.of(Map.of("code", "POSSIBLE_DUPLICATE", "tasks", dups)));
        return out;
    }

    @Transactional
    public Map<String, Object> update(String idOrKey, In in) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        Auth.checkProject((String) t.get("projectId"));
        Integer expected = in.integer("version");
        if (expected == null) throw ApiException.bad("'version' is required (optimistic locking)");
        if (!expected.equals(t.get("version")))
            throw ApiException.conflict("VERSION_CONFLICT", "Task changed since you loaded it", Map.of("currentVersion", t.get("version")));
        db.update("""
                UPDATE task SET title = coalesce(?, title), description = coalesce(?, description), type = coalesce(?, type),
                  priority = coalesce(?, priority), expected_output = coalesce(?, expected_output),
                  acceptance_criteria = coalesce(?, acceptance_criteria), next_action = coalesce(?, next_action),
                  requires_review = coalesce(?, requires_review), milestone_id = coalesce(?, milestone_id),
                  planned_files = coalesce(?::jsonb, planned_files), version = version + 1, updated_at = now()
                WHERE id = ?""",
                in.str("title"), in.str("description"), in.str("type"), in.oneOf("priority", null, "P0", "P1", "P2", "P3"),
                in.str("expectedOutput"), in.str("acceptanceCriteria"), in.str("nextAction"), in.bool("requiresReview"),
                in.str("milestoneId"), in.has("plannedFiles") ? db.json(in.strings("plannedFiles")) : null, id);
        events.record("task.updated", (String) t.get("projectId"), null, null, id, in.node());
        if (in.has("status") && !in.str("status").equals(t.get("status"))) transition(id, in.str("status"), in.str("reason"), null);
        return get(id);
    }

    /** Generic status change (UI / operator). Agents use the specific tools which also enforce leases. */
    @Transactional
    public Map<String, Object> transition(String idOrKey, String to, String reason, String leaseToken) {
        Principal me = Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        String from = (String) t.get("status");
        if (!TaskStateMachine.ALL.contains(to)) throw ApiException.bad("Unknown status " + to);
        if (from.equals(to)) return get(id);
        if (!TaskStateMachine.allowed(from, to))
            throw ApiException.conflict("INVALID_TRANSITION", from + " -> " + to + " is not allowed");
        if (TaskStateMachine.requiresOperator(from, to) && !me.isOperator())
            throw ApiException.forbidden("FORBIDDEN", "Only an operator can " + (TaskStateMachine.TERMINAL.contains(from) ? "reopen" : "cancel") + " a task");
        if (me.isAgent()) checkLease(t, leaseToken);
        if ("DONE".equals(to)) requireChecklistComplete(id, me);
        setStatus(t, to, reason);
        if (Set.of("DONE", "FAILED", "CANCELLED", "READY", "BACKLOG").contains(to)) releaseLease(id);
        return get(id);
    }

    /** Internal transition used by other services after they performed their own authorization. */
    void systemSetStatus(String id, String to, String reason) {
        Map<String, Object> t = lock(id);
        if (!TaskStateMachine.allowed((String) t.get("status"), to))
            throw ApiException.conflict("INVALID_TRANSITION", t.get("status") + " -> " + to);
        setStatus(t, to, reason);
    }

    private void setStatus(Map<String, Object> t, String to, String reason) {
        String id = (String) t.get("id");
        String from = (String) t.get("status");
        db.update("""
                UPDATE task SET status = ?, updated_at = now(), version = version + 1,
                  started_at = CASE WHEN ? = 'RUNNING' AND started_at IS NULL THEN now() ELSE started_at END,
                  completed_at = CASE WHEN ? IN ('DONE','CANCELLED') THEN now() WHEN ? IN ('READY','BACKLOG','RUNNING') THEN NULL ELSE completed_at END,
                  blocker = CASE WHEN ? IN ('BLOCKED','WAITING_INPUT','WAITING_APPROVAL','FAILED') THEN coalesce(?, blocker) ELSE NULL END
                WHERE id = ?""", to, to, to, to, to, reason, id);
        String type = switch (to) {
            case "RUNNING" -> "task.started";
            case "BLOCKED", "WAITING_INPUT" -> "task.blocked";
            case "DONE" -> "task.completed";
            case "FAILED" -> "task.failed";
            default -> "task.status.changed";
        };
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", from);
        payload.put("to", to);
        payload.put("reason", reason);
        events.record(type, (String) t.get("projectId"), null, null, id, payload);
        projects.touch((String) t.get("projectId"));
        if ("DONE".equals(to)) unblockDependents(id);
    }

    /** When a task is DONE, dependents that were blocked only by dependencies become READY. */
    private void unblockDependents(String id) {
        for (Map<String, Object> d : db.list("""
                SELECT t.* FROM task_dependency dep JOIN task t ON t.id = dep.task_id
                WHERE dep.depends_on_task_id = ? AND t.status IN ('BLOCKED','BACKLOG')""", id)) {
            Integer unmet = db.scalar(Integer.class, """
                    SELECT count(*) FROM task_dependency x JOIN task y ON y.id = x.depends_on_task_id
                    WHERE x.task_id = ? AND y.status <> 'DONE'""", d.get("id"));
            boolean depBlocked = "BACKLOG".equals(d.get("status"))
                    || (d.get("blocker") != null && ((String) d.get("blocker")).startsWith("[DEPENDENCY]"));
            if (unmet != null && unmet == 0 && depBlocked) setStatus(d, "READY", "dependencies completed");
        }
    }

    private void requireChecklistComplete(String id, Principal me) {
        Integer open = db.scalar(Integer.class, "SELECT count(*) FROM task_checklist WHERE task_id = ? AND NOT done", id);
        if (open != null && open > 0)
            throw ApiException.conflict("CHECKLIST_INCOMPLETE", open + " checklist item(s) are not done; completion needs evidence",
                    Map.of("openItems", db.list("SELECT id, title FROM task_checklist WHERE task_id = ? AND NOT done", id)));
    }

    // ------------------------------------------------------------------ checklist & dependencies
    private void addChecklistRow(String taskId, String title, int order) {
        db.update("INSERT INTO task_checklist(id, task_id, title, sort_order) VALUES (?,?,?,?)", Ids.next("chk"), taskId, title, order);
    }

    @Transactional
    public Map<String, Object> addChecklist(String idOrKey, In in) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        Integer max = db.scalar(Integer.class, "SELECT coalesce(max(sort_order), -1) FROM task_checklist WHERE task_id = ?", id);
        int i = max == null ? 0 : max + 1;
        for (String s : in.strings("items")) addChecklistRow(id, s, i++);
        touchTask(id, "task.progress.updated", Map.of("checklistAdded", in.strings("items")));
        return get(id);
    }

    @Transactional
    public Map<String, Object> setChecklistItem(String itemId, boolean done, String evidence) {
        Principal me = Auth.requireWrite();
        Map<String, Object> c = db.require("Checklist item", "SELECT * FROM task_checklist WHERE id = ?", itemId);
        db.update("UPDATE task_checklist SET done = ?, evidence = coalesce(?, evidence), done_by = ?, done_at = CASE WHEN ? THEN now() END WHERE id = ?",
                done, evidence, done ? me.id() : null, done, itemId);
        touchTask((String) c.get("taskId"), "task.progress.updated", Map.of("checklistItem", c.get("title"), "done", done));
        return get((String) c.get("taskId"));
    }

    private void addDependency(String taskId, String dependsOn) {
        if (taskId.equals(dependsOn)) throw ApiException.bad("A task cannot depend on itself");
        // cycle check: does dependsOn (transitively) depend on taskId?
        Boolean cycle = db.scalar(Boolean.class, """
                WITH RECURSIVE up(id) AS (SELECT depends_on_task_id FROM task_dependency WHERE task_id = ?
                  UNION SELECT d.depends_on_task_id FROM task_dependency d JOIN up ON d.task_id = up.id)
                SELECT EXISTS(SELECT 1 FROM up WHERE id = ?)""", dependsOn, taskId);
        if (Boolean.TRUE.equals(cycle)) throw ApiException.conflict("DEPENDENCY_CYCLE", "Dependency would create a cycle");
        db.update("INSERT INTO task_dependency(task_id, depends_on_task_id) VALUES (?, ?) ON CONFLICT DO NOTHING", taskId, dependsOn);
    }

    @Transactional
    public Map<String, Object> setDependency(String idOrKey, String dependsOn, boolean add) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        String dep = resolveId(dependsOn);
        if (add) addDependency(id, dep);
        else db.update("DELETE FROM task_dependency WHERE task_id = ? AND depends_on_task_id = ?", id, dep);
        touchTask(id, "task.dependency.changed", Map.of("dependsOn", dep, "added", add));
        return get(id);
    }

    public List<Map<String, Object>> dependencyGraph(String projectId) {
        return db.list("""
                SELECT d.task_id AS from_id, d.depends_on_task_id AS to_id FROM task_dependency d
                JOIN task t ON t.id = d.task_id WHERE (?::text IS NULL OR t.project_id = ?) AND """ + Auth.scope("t.project_id"), projectId, projectId);
    }

    private void touchTask(String id, String type, Object payload) {
        Map<String, Object> t = db.one("SELECT project_id FROM task WHERE id = ?", id).orElseThrow();
        db.update("UPDATE task SET updated_at = now(), version = version + 1 WHERE id = ?", id);
        events.record(type, (String) t.get("projectId"), null, null, id, payload);
    }

    // ------------------------------------------------------------------ claim / lease (agents)
    /**
     * Claim with a fencing lease. Only one valid lease per task. Re-claim by the holder is idempotent (same token).
     * Taking over an expired lease bumps the epoch so the previous holder's token stops working.
     */
    @Transactional
    public Map<String, Object> claim(In in) {
        Auth.requireWrite();
        String id = resolveId(in.req("taskId"));
        String agentId = agents.requireAgent(in.req("agentId"));
        String sessionId = in.str("sessionId");
        if (sessionId != null) agents.requireSession(sessionId);
        Map<String, Object> t = lock(id);
        Auth.checkProject((String) t.get("projectId"));
        String status = (String) t.get("status");
        if (TaskStateMachine.TERMINAL.contains(status) || "REVIEW".equals(status))
            throw ApiException.conflict("NOT_CLAIMABLE", "Task is " + status);
        if ("HUMAN".equals(t.get("assigneeType")))
            throw ApiException.conflict("ASSIGNED_TO_HUMAN", "Task is assigned to a human");
        // Assigned to another agent: claimable only when that agent's lease EXPIRED (orphaned work).
        // No lease at all means an explicit operator assignment -> only the assignee (or force by operator) may claim.
        if ("AGENT".equals(t.get("assigneeType")) && t.get("assigneeId") != null && !agentId.equals(t.get("assigneeId"))
                && !(in.bool("force", false) && Auth.current().isOperator())) {
            var l = db.one("SELECT expires_at FROM task_lease WHERE task_id = ?", id);
            boolean expired = l.isPresent() && !((java.time.Instant) l.get().get("expiresAt")).isAfter(java.time.Instant.now());
            if (!expired)
                throw ApiException.conflict("ALREADY_CLAIMED", "Task is assigned to another agent", Map.of("assigneeId", t.get("assigneeId")));
        }
        Integer unmet = db.scalar(Integer.class, """
                SELECT count(*) FROM task_dependency d JOIN task dt ON dt.id = d.depends_on_task_id WHERE d.task_id = ? AND dt.status <> 'DONE'""", id);
        if (unmet != null && unmet > 0)
            throw ApiException.conflict("DEPENDENCY_NOT_MET", unmet + " dependency task(s) are not DONE",
                    Map.of("dependencies", db.list("""
                            SELECT dt.key, dt.status FROM task_dependency d JOIN task dt ON dt.id = d.depends_on_task_id
                            WHERE d.task_id = ? AND dt.status <> 'DONE'""", id)));

        var lease = db.one("SELECT * FROM task_lease WHERE task_id = ?", id);
        int ttl = in.integer("ttlSeconds", settings.leaseTtlSeconds());
        if (lease.isPresent() && ((java.time.Instant) lease.get().get("expiresAt")).isAfter(java.time.Instant.now())) {
            if (agentId.equals(lease.get().get("holderAgentId"))) {
                db.update("UPDATE task_lease SET expires_at = now() + make_interval(secs => ?), renewed_at = now(), holder_session_id = coalesce(?, holder_session_id) WHERE task_id = ?",
                        ttl, sessionId, id);
                agents.linkTask(id, sessionId);
                return claimResult(id, (String) lease.get().get("leaseToken"), false);
            }
            throw ApiException.conflict("ALREADY_CLAIMED", "Task is leased by another agent",
                    Map.of("holderAgentId", lease.get().get("holderAgentId"), "expiresAt", lease.get().get("expiresAt")));
        }
        String previousHolder = lease.map(l -> (String) l.get("holderAgentId")).orElse(null);
        int epoch = ((Number) t.get("leaseEpoch")).intValue() + 1;
        String token = epoch + "." + Ids.secret(12);
        db.update("""
                INSERT INTO task_lease(task_id, holder_agent_id, holder_session_id, lease_token, epoch, expires_at)
                VALUES (?,?,?,?,?, now() + make_interval(secs => ?))
                ON CONFLICT (task_id) DO UPDATE SET holder_agent_id = EXCLUDED.holder_agent_id, holder_session_id = EXCLUDED.holder_session_id,
                  lease_token = EXCLUDED.lease_token, epoch = EXCLUDED.epoch, acquired_at = now(), renewed_at = now(),
                  expires_at = EXCLUDED.expires_at, expired_notified = false""", id, agentId, sessionId, token, epoch, ttl);
        boolean reassigned = (previousHolder != null && !previousHolder.equals(agentId))
                || ("AGENT".equals(t.get("assigneeType")) && t.get("assigneeId") != null && !agentId.equals(t.get("assigneeId")));
        String newStatus = Set.of("BACKLOG", "READY", "FAILED").contains(status) ? "ASSIGNED" : status;
        db.update("""
                UPDATE task SET assignee_type = 'AGENT', assignee_id = ?, lease_epoch = ?, status = ?, updated_at = now(), version = version + 1
                WHERE id = ?""", agentId, epoch, newStatus, id);
        if (!agentId.equals(t.get("assigneeId"))) recordAssignment(id, "AGENT", agentId, Auth.current().id(), reassigned ? "takeover" : "claim");
        agents.linkTask(id, sessionId);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        payload.put("epoch", epoch);
        payload.put("previousHolder", previousHolder);
        events.append(new EventStore.Envelope(Ids.next("evt"), reassigned ? "task.reassigned" : "task.assigned", EventStore.SCHEMA_VERSION,
                (String) t.get("projectId"), agentId, sessionId, id, java.time.Instant.now(), "control-plane", "OBSERVED", payload));
        return claimResult(id, token, true);
    }

    private Map<String, Object> claimResult(String id, String token, boolean acquired) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("acquired", acquired);
        r.put("leaseToken", token);
        r.put("leaseExpiresAt", db.scalar(java.sql.Timestamp.class, "SELECT expires_at FROM task_lease WHERE task_id = ?", id).toInstant());
        r.put("task", get(id));
        return r;
    }

    /** Fencing check: only the current holder (valid token, matching epoch) may mutate. Operators bypass. */
    void checkLease(Map<String, Object> t, String token) {
        if (Auth.current().isOperator()) return;
        if (token == null) throw ApiException.conflict("LEASE_REQUIRED", "leaseToken is required; claim the task first");
        var lease = db.one("SELECT * FROM task_lease WHERE task_id = ?", t.get("id"));
        if (lease.isEmpty() || !token.equals(lease.get().get("leaseToken")))
            throw ApiException.conflict("LEASE_LOST", "Your lease is no longer valid (task was reassigned or released)",
                    Map.of("currentHolder", lease.map(l -> l.get("holderAgentId")).orElse("none")));
        if (!((java.time.Instant) lease.get().get("expiresAt")).isAfter(java.time.Instant.now())) {
            // expired but not taken over: allow the holder to continue by renewing
            db.update("UPDATE task_lease SET expires_at = now() + make_interval(secs => ?), renewed_at = now(), expired_notified = false WHERE task_id = ?",
                    settings.leaseTtlSeconds(), t.get("id"));
        }
    }

    void releaseLease(String taskId) {
        db.update("DELETE FROM task_lease WHERE task_id = ?", taskId);
        db.update("UPDATE file_reservation SET released_at = now() WHERE task_id = ? AND released_at IS NULL", taskId);
    }

    @Transactional
    public Map<String, Object> start(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        String status = (String) t.get("status");
        if (!"RUNNING".equals(status)) {
            if (!TaskStateMachine.allowed(status, "RUNNING")) throw ApiException.conflict("INVALID_TRANSITION", status + " -> RUNNING");
            setStatus(t, "RUNNING", null);
        }
        agents.linkTask(id, in.str("sessionId"));
        return get(id);
    }

    @Transactional
    public Map<String, Object> progress(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        if (TaskStateMachine.TERMINAL.contains(t.get("status")))
            throw ApiException.conflict("INVALID_TRANSITION", "Task is " + t.get("status") + "; progress updates are rejected");
        checkLease(t, in.str("leaseToken"));
        Principal me = Auth.current();
        for (String item : in.strings("checklistDone")) {
            int n = db.update("""
                    UPDATE task_checklist SET done = true, done_at = now(), done_by = ?, evidence = coalesce(?, evidence)
                    WHERE task_id = ? AND (id = ? OR title = ?) AND NOT done""", me.id(), in.str("evidence"), id, item, item);
            if (n == 0 && db.one("SELECT 1 FROM task_checklist WHERE task_id = ? AND (id = ? OR title = ?)", id, item, item).isEmpty())
                throw ApiException.bad("Unknown checklist item: " + item);
        }
        Integer max = db.scalar(Integer.class, "SELECT coalesce(max(sort_order), -1) FROM task_checklist WHERE task_id = ?", id);
        int order = max == null ? 0 : max + 1;
        for (String item : in.strings("addChecklist")) addChecklistRow(id, item, order++);
        Integer reported = in.integer("reportedProgress");
        if (reported != null && (reported < 0 || reported > 100)) throw ApiException.bad("reportedProgress must be 0..100");
        List<String> changed = in.strings("changedFiles");
        db.update("""
                UPDATE task SET reported_progress = coalesce(?, reported_progress), next_action = coalesce(?, next_action),
                  changed_files = CASE WHEN ?::jsonb IS NULL THEN changed_files
                                       ELSE (SELECT coalesce(jsonb_agg(DISTINCT x), '[]'::jsonb) FROM jsonb_array_elements(changed_files || ?::jsonb) x) END,
                  updated_at = now(), version = version + 1 WHERE id = ?""",
                reported, in.str("nextAction"), changed.isEmpty() ? null : db.json(changed), changed.isEmpty() ? null : db.json(changed), id);
        if (in.has("sessionId") && in.has("currentStep"))
            db.update("UPDATE agent_session SET current_step = ?, last_activity_at = now() WHERE id = ?", in.str("currentStep"), in.str("sessionId"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("checklistDone", in.strings("checklistDone"));
        payload.put("reportedProgress", reported);
        payload.put("note", in.str("note"));
        payload.put("currentStep", in.str("currentStep"));
        events.append(new EventStore.Envelope(Ids.next("evt"), "task.progress.updated", EventStore.SCHEMA_VERSION,
                (String) t.get("projectId"), in.str("agentId"), in.str("sessionId"), id, java.time.Instant.now(),
                "control-plane", "REPORTED", payload));
        return get(id);
    }

    @Transactional
    public Map<String, Object> reportBlocker(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        String kind = in.oneOf("kind", "EXTERNAL", "DEPENDENCY", "EXTERNAL", "INPUT", "TECHNICAL");
        String to = "INPUT".equals(kind) ? "WAITING_INPUT" : "BLOCKED";
        if (!TaskStateMachine.allowed((String) t.get("status"), to))
            throw ApiException.conflict("INVALID_TRANSITION", t.get("status") + " -> " + to);
        setStatus(t, to, "[" + kind + "] " + in.req("reason"));
        return get(id);
    }

    @Transactional
    public Map<String, Object> complete(In in) {
        Principal me = Auth.requireWrite();
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        String status = (String) t.get("status");
        boolean review = Boolean.TRUE.equals(t.get("requiresReview")) && !"REVIEW".equals(status);
        if ("REVIEW".equals(status) && !me.isOperator())
            throw ApiException.forbidden("REVIEW_REQUIRES_HUMAN", "Task is in REVIEW; a human operator must accept it");
        String to = review ? "REVIEW" : "DONE";
        if (!TaskStateMachine.allowed(status, to))
            throw ApiException.conflict("INVALID_TRANSITION", status + " -> " + to + " (start the task first)");
        requireChecklistComplete(id, me);
        List<String> changed = in.strings("changedFiles");
        db.update("""
                UPDATE task SET test_result = coalesce(?::jsonb, test_result),
                  changed_files = CASE WHEN ?::jsonb IS NULL THEN changed_files
                    ELSE (SELECT coalesce(jsonb_agg(DISTINCT x), '[]'::jsonb) FROM jsonb_array_elements(changed_files || ?::jsonb) x) END
                WHERE id = ?""", in.json("testResult") == null ? null : db.json(in.json("testResult")),
                changed.isEmpty() ? null : db.json(changed), changed.isEmpty() ? null : db.json(changed), id);
        setStatus(t, to, in.str("summary"));
        if ("DONE".equals(to)) releaseLease(id);
        return get(id);
    }

    @Transactional
    public Map<String, Object> fail(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        if (!TaskStateMachine.allowed((String) t.get("status"), "FAILED"))
            throw ApiException.conflict("INVALID_TRANSITION", t.get("status") + " -> FAILED");
        setStatus(t, "FAILED", in.req("reason"));
        releaseLease(id);
        return get(id);
    }

    @Transactional
    public Map<String, Object> release(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        releaseLease(id);
        if (Set.of("ASSIGNED", "RUNNING", "BLOCKED", "WAITING_INPUT").contains(t.get("status"))) setStatus(t, "READY", in.str("reason", "released"));
        db.update("UPDATE task SET assignee_type = 'NONE', assignee_id = NULL WHERE id = ?", id);
        return get(id);
    }

    /** Operator reassignment. Old lease is deleted and the epoch bumped, so the previous holder is fenced out. */
    @Transactional
    public Map<String, Object> reassign(String idOrKey, In in) {
        Principal me = Auth.requireOperator();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        String type = in.oneOf("assigneeType", "NONE", "NONE", "AGENT", "HUMAN");
        String assignee = in.str("assigneeId");
        if ("AGENT".equals(type)) agents.requireAgent(assignee);
        releaseLease(id);
        String status = (String) t.get("status");
        String newStatus = "NONE".equals(type) ? (TaskStateMachine.TERMINAL.contains(status) ? status : "READY")
                : (Set.of("BACKLOG", "READY", "RUNNING", "FAILED", "BLOCKED").contains(status) ? "ASSIGNED" : status);
        db.update("UPDATE task SET assignee_type = ?, assignee_id = ?, lease_epoch = lease_epoch + 1, updated_at = now(), version = version + 1 WHERE id = ?",
                type, "NONE".equals(type) ? null : assignee, id);
        recordAssignment(id, type, assignee, me.id(), in.str("reason", "reassigned by operator"));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", Map.of("type", t.get("assigneeType"), "id", String.valueOf(t.get("assigneeId"))));
        payload.put("to", Map.of("type", type, "id", String.valueOf(assignee)));
        payload.put("reason", in.str("reason"));
        events.record("task.reassigned", (String) t.get("projectId"), "AGENT".equals(type) ? assignee : null, null, id, payload);
        if (!newStatus.equals(status) && TaskStateMachine.allowed(status, newStatus)) setStatus(lock(id), newStatus, "reassigned");
        return get(id);
    }

    private void recordAssignment(String taskId, String type, String assignee, String by, String reason) {
        db.update("UPDATE task_assignment SET unassigned_at = now() WHERE task_id = ? AND unassigned_at IS NULL", taskId);
        db.update("INSERT INTO task_assignment(id, task_id, assignee_type, assignee_id, assigned_by, reason) VALUES (?,?,?,?,?,?)",
                Ids.next("asg"), taskId, type, assignee, by, reason);
    }

    // ------------------------------------------------------------------ agent queries
    /** Claimable now: open, unassigned-or-mine, no valid foreign lease, all dependencies DONE. */
    public List<Map<String, Object>> available(String projectId, String agentId, int limit) {
        Auth.checkProject(projectId);
        return db.list(TASK_SELECT + """
                 WHERE t.project_id = ? AND t.status IN ('BACKLOG','READY','ASSIGNED','FAILED')
                   AND (t.assignee_type = 'NONE' OR (t.assignee_type = 'AGENT' AND t.assignee_id = ?)
                        OR (t.assignee_type = 'AGENT' AND l.task_id IS NOT NULL AND l.expires_at <= now()))
                   AND NOT EXISTS (SELECT 1 FROM task_dependency d JOIN task dt ON dt.id = d.depends_on_task_id
                                   WHERE d.task_id = t.id AND dt.status <> 'DONE')
                 ORDER BY (t.assignee_id = ?) DESC NULLS LAST, t.priority, (t.status = 'READY') DESC, t.created_at
                 LIMIT ?""", projectId, agentId, agentId, limit).stream().peek(TaskService::decorate).toList();
    }

    /** Next work across all projects for the overview: READY (or BACKLOG) with dependencies satisfied. */
    public List<Map<String, Object>> nextUp(int limit) {
        return db.list(TASK_SELECT + """
                 WHERE t.status IN ('READY','ASSIGNED') AND NOT EXISTS (SELECT 1 FROM task_dependency d JOIN task dt ON dt.id = d.depends_on_task_id
                   WHERE d.task_id = t.id AND dt.status <> 'DONE') AND p.status = 'ACTIVE' AND """ + Auth.scope("t.project_id") + """
                 ORDER BY t.priority, t.created_at LIMIT ?""", limit).stream().peek(TaskService::decorate).toList();
    }

}
