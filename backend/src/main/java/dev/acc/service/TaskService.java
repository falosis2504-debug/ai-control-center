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
                 WHERE ts.task_id = t.id AND ts.unlinked_at IS NULL AND s.status <> 'ENDED') AS active_sessions,
              (SELECT name FROM principal o WHERE o.id = t.owner_id) AS owner_name,
              (SELECT name FROM principal r WHERE r.id = t.reviewer_id) AS reviewer_name,
              (SELECT count(*) FROM task_run x WHERE x.task_id = t.id) AS attempts,
              (SELECT json_build_object('id', r.id, 'attempt', r.attempt_no, 'controlLevel', r.control_level, 'channel', r.control_channel,
                      'cancelRequestedAt', r.cancel_requested_at, 'cancelReason', r.cancel_reason, 'startedAt', r.started_at, 'model', r.model)
                 FROM task_run r WHERE r.task_id = t.id AND r.status = 'RUNNING') AS active_run,
              (SELECT json_build_object('kind', v.kind, 'status', v.status, 'provenance', v.provenance, 'at', v.created_at)
                 FROM verification v WHERE v.task_id = t.id ORDER BY v.created_at DESC LIMIT 1) AS last_verification
            FROM task t JOIN project p ON p.id = t.project_id
            LEFT JOIN task_lease l ON l.task_id = t.id
            """;

    private final Db db;
    private final EventStore events;
    private final ProjectService projects;
    private final AgentService agents;
    private final SettingsService settings;
    private final ConflictService conflicts;
    private final RunService runs;
    private final VerificationService verifications;
    private final AuditService audit;

    public TaskService(Db db, EventStore events, ProjectService projects, AgentService agents, SettingsService settings,
                       ConflictService conflicts, RunService runs, VerificationService verifications, AuditService audit) {
        this.runs = runs;
        this.verifications = verifications;
        this.audit = audit;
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
        else if (!"true".equals(f.get("includeArchived"))) sql.append(" AND").append(Auth.active("t.project_id"));
        if (f.get("status") != null) { sql.append(" AND t.status IN (:st)"); p.put("st", List.of(f.get("status").split(","))); }
        if ("true".equals(f.get("remaining"))) sql.append(" AND t.status NOT IN ('DONE','CANCELLED')");
        if (f.get("assigneeId") != null) { sql.append(" AND t.assignee_id = :aid"); p.put("aid", f.get("assigneeId")); }
        if (f.get("assigneeType") != null) { sql.append(" AND t.assignee_type = :at"); p.put("at", f.get("assigneeType")); }
        if (f.get("reviewerId") != null) { sql.append(" AND t.reviewer_id = :rev"); p.put("rev", "me".equals(f.get("reviewerId")) ? Auth.current().id() : f.get("reviewerId")); }
        if (f.get("ownerId") != null) { sql.append(" AND t.owner_id = :own"); p.put("own", "me".equals(f.get("ownerId")) ? Auth.current().id() : f.get("ownerId")); }
        if (f.get("risk") != null) { sql.append(" AND t.risk = :risk"); p.put("risk", f.get("risk")); }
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
        t.put("runs", runs.runsForTask(id));
        t.put("verifications", verifications.forTask(id));
        Map<String, Object> raw = db.one("SELECT * FROM task WHERE id = ?", id).orElseThrow();
        PolicyService.Effective pol = runs.policyFor(raw);
        Map<String, Object> gate = new LinkedHashMap<>();
        gate.put("requirements", verifications.requirements(raw, pol));
        gate.put("missing", verifications.missing(raw, pol));
        gate.put("acceptReported", pol.at("completion.acceptReported") != null && pol.at("completion.acceptReported").asBoolean());
        t.put("completionGate", gate);
        Map<String, Object> pinfo = new LinkedHashMap<>();
        pinfo.put("refs", pol.refs());
        pinfo.put("limits", pol.at("limits"));
        pinfo.put("allowedModels", runs.allowedModels(pol, (String) raw.get("risk")));
        t.put("policy", pinfo);
        t.put("budget", Map.of("project", runs.budgetsStatus("PROJECT", (String) raw.get("projectId"), pol.at("budget")),
                "task", runs.budgetsStatus("TASK", id, pol.at("taskBudget"))));
        t.put("costs", db.list("""
                SELECT usage_kind, currency, cost_status, sum(cost_amount) AS amount, sum(input_tokens) AS input_tokens, sum(output_tokens) AS output_tokens,
                  sum(cache_read_tokens) AS cache_read_tokens, sum(cache_write_tokens) AS cache_write_tokens, count(*) AS records
                FROM token_usage WHERE task_id = ? GROUP BY usage_kind, currency, cost_status""", id));
        t.put("controls", controls(t));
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
        String st = (String) t.get("status");
        t.put("phase", PHASE.getOrDefault(st, st));
        // who acts next, derived from status + explicit assignments only
        t.put("nextActor", switch (st == null ? "" : st) {
            case "REVIEW" -> t.get("reviewerName") != null ? "reviewer: " + t.get("reviewerName") : "any reviewer";
            case "WAITING_APPROVAL", "WAITING_INPUT" -> "human (approval)";
            case "VERIFYING" -> "verification (acc verify / CI)";
            case "BLOCKED", "FAILED" -> t.get("ownerName") != null ? "owner: " + t.get("ownerName") : "operator";
            case "READY", "BACKLOG" -> "any agent";
            case "DONE", "CANCELLED" -> "—";
            default -> t.get("assigneeName") != null ? String.valueOf(t.get("assigneeName")) : "-";
        });
    }

    /** Display phases (8 user-facing meanings) mapped onto the existing, finer status model. */
    static final Map<String, String> PHASE = Map.ofEntries(
            Map.entry("BACKLOG", "WAITING"), Map.entry("READY", "WAITING"), Map.entry("ASSIGNED", "WAITING"),
            Map.entry("RUNNING", "RUNNING"), Map.entry("BLOCKED", "BLOCKED"), Map.entry("WAITING_APPROVAL", "BLOCKED"),
            Map.entry("WAITING_INPUT", "BLOCKED"), Map.entry("VERIFYING", "VERIFYING"), Map.entry("REVIEW", "REVIEW"),
            Map.entry("DONE", "DONE"), Map.entry("FAILED", "FAILED"), Map.entry("CANCELLED", "CANCELLED"));

    /** Only controls the system can actually carry out are offered. */
    @SuppressWarnings("unchecked")
    Map<String, Object> controls(Map<String, Object> t) {
        String st = (String) t.get("status");
        Map<String, Object> run = t.get("activeRun") instanceof com.fasterxml.jackson.databind.JsonNode n && !n.isNull()
                ? db.mapper().convertValue(n, Map.class) : null;
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("cancel", !TaskStateMachine.TERMINAL.contains(st));
        c.put("stop", run != null && run.get("cancelRequestedAt") == null);
        c.put("stopEnforced", run != null && "CONTROLLED".equals(run.get("controlLevel")));
        c.put("retry", "FAILED".equals(st));
        c.put("resume", "BLOCKED".equals(st) || "CANCELLED".equals(st));
        c.put("note", run == null ? null : "CONTROLLED".equals(run.get("controlLevel"))
                ? "Stop is delivered to the executor (" + run.get("channel") + ") and confirmed only when observed."
                : "Observe-only attempt: a stop request is recorded but cannot be enforced on the executor.");
        return c;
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
        String ownerId = in.str("ownerId", me.isHuman() ? me.id() : null);
        String reviewerId = in.str("reviewerId");
        requireHuman(ownerId, "ownerId");
        requireHuman(reviewerId, "reviewerId");
        if (in.has("policyOverrides") && !me.isOperator())
            throw ApiException.forbidden("FORBIDDEN", "Only operators can set task policy overrides (budgets/limits)");
        db.update("""
                INSERT INTO task(id, project_id, key, title, description, type, priority, status, assignee_type, assignee_id,
                  milestone_id, expected_output, acceptance_criteria, requires_review, planned_files, next_action, created_by,
                  owner_id, reviewer_id, risk, policy_overrides)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?::jsonb)""",
                id, projectId, key, title, in.str("description"), in.str("type", "FEATURE").toUpperCase(),
                in.oneOf("priority", "P2", "P0", "P1", "P2", "P3"), status, assigneeType, assigneeId,
                in.str("milestoneId"), in.str("expectedOutput"), in.str("acceptanceCriteria"), in.bool("requiresReview", reviewerId != null),
                db.json(in.strings("plannedFiles")), in.str("nextAction"), me.id(), ownerId, reviewerId,
                in.oneOf("risk", "MEDIUM", "LOW", "MEDIUM", "HIGH"), db.json(in.json("policyOverrides") == null ? Map.of() : in.json("policyOverrides")));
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

    private void requireHuman(String principalId, String field) {
        if (principalId == null) return;
        var p = db.one("SELECT kind FROM principal WHERE id = ?", principalId).orElseThrow(() -> ApiException.bad(field + ": unknown principal"));
        if (!"HUMAN".equals(p.get("kind"))) throw ApiException.bad(field + " must be a human principal");
    }

    @Transactional
    public Map<String, Object> update(String idOrKey, In in) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        Auth.checkProject((String) t.get("projectId"));
        Integer expected = in.integer("version");
        if (expected == null) throw ApiException.bad("'version' is required (optimistic locking)");
        requireHuman(in.str("ownerId"), "ownerId");
        requireHuman(in.str("reviewerId"), "reviewerId");
        if ((in.has("policyOverrides") || in.has("ownerId") || in.has("reviewerId")) && !Auth.current().isOperator())
            throw ApiException.forbidden("FORBIDDEN", "Only operators change owner, reviewer or policy overrides");
        // fields that decide the completion gate cannot be changed by agents (type selects required checks)
        if ((in.has("type") || in.has("requiresReview") || in.has("acceptanceCriteria") || in.has("risk")) && !Auth.current().isHuman())
            throw ApiException.forbidden("FORBIDDEN", "Agents cannot change type, review requirement, acceptance criteria or risk");
        if (!expected.equals(t.get("version")))
            throw ApiException.conflict("VERSION_CONFLICT", "Task changed since you loaded it", Map.of("currentVersion", t.get("version")));
        db.update("""
                UPDATE task SET title = coalesce(?, title), description = coalesce(?, description), type = coalesce(?, type),
                  priority = coalesce(?, priority), expected_output = coalesce(?, expected_output),
                  acceptance_criteria = coalesce(?, acceptance_criteria), next_action = coalesce(?, next_action),
                  requires_review = coalesce(?, requires_review), milestone_id = coalesce(?, milestone_id),
                  planned_files = coalesce(?::jsonb, planned_files), owner_id = coalesce(?, owner_id), reviewer_id = coalesce(?, reviewer_id),
                  risk = coalesce(?, risk), policy_overrides = coalesce(?::jsonb, policy_overrides), version = version + 1, updated_at = now()
                WHERE id = ?""",
                in.str("title"), in.str("description"), in.str("type"), in.oneOf("priority", null, "P0", "P1", "P2", "P3"),
                in.str("expectedOutput"), in.str("acceptanceCriteria"), in.str("nextAction"), in.bool("requiresReview"),
                in.str("milestoneId"), in.has("plannedFiles") ? db.json(in.strings("plannedFiles")) : null,
                in.str("ownerId"), in.str("reviewerId"), in.oneOf("risk", null, "LOW", "MEDIUM", "HIGH"),
                in.has("policyOverrides") ? db.json(in.json("policyOverrides")) : null, id);
        events.record("task.updated", (String) t.get("projectId"), null, null, id, in.node());
        if (in.has("ownerId") || in.has("reviewerId") || in.has("policyOverrides"))
            audit.record("task.accountability", "task", id, (String) t.get("projectId"), id,
                    Map.of("ownerId", String.valueOf(in.str("ownerId")), "reviewerId", String.valueOf(in.str("reviewerId")), "overrides", in.has("policyOverrides")));
        if (in.has("status") && !in.str("status").equals(t.get("status"))) transition(id, in.str("status"), in.str("reason"), null);
        return get(id);
    }

    /** Generic status change (UI / operator). Agents use the specific tools which also enforce leases. */
    @Transactional
    public Map<String, Object> transition(String idOrKey, String to, String reason, String leaseToken) {
        return transition(idOrKey, to, reason, leaseToken, false);
    }

    @Transactional
    public Map<String, Object> transition(String idOrKey, String to, String reason, String leaseToken, boolean force) {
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
        if ("DONE".equals(to)) {
            requireChecklistComplete(id, me);
            List<String> missing = verifications.missing(t, runs.policyFor(t));
            if (!missing.isEmpty()) {
                if (!force || !me.isOperator() || reason == null || reason.isBlank())
                    throw ApiException.conflict("VERIFICATION_REQUIRED", "Unverified completion requirements: " + missing
                            + " (an operator may force with a reason; it is audited)", Map.of("missing", missing));
                audit.record("task.done.forced", "task", id, (String) t.get("projectId"), id, Map.of("missing", missing, "reason", reason));
            }
        }
        if ("CANCELLED".equals(to)) runs.active(id).ifPresent(r -> runs.requestCancel((String) r.get("id"), "TASK_CANCELLED", me.id()));
        if (me.isHuman()) audit.record("task.transition", "task", id, (String) t.get("projectId"), id,
                Map.of("from", t.get("status"), "to", to, "reason", String.valueOf(reason)));
        setStatus(t, to, reason);
        if (Set.of("DONE", "FAILED", "CANCELLED", "READY", "BACKLOG").contains(to)) {
            if (!"CANCELLED".equals(to))
                runs.endActive(id, "DONE".equals(to) ? "COMPLETED" : "FAILED".equals(to) ? "FAILED" : "RELEASED", "operator transition to " + to);
            releaseLease(id);
        }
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
                  blocker = CASE WHEN ? IN ('BLOCKED','WAITING_INPUT','WAITING_APPROVAL','FAILED') THEN coalesce(?, blocker) ELSE NULL END,
                  next_action = CASE WHEN ? IN ('DONE','CANCELLED') THEN NULL WHEN ? = 'REVIEW' THEN 'human review' ELSE next_action END
                WHERE id = ?""", to, to, to, to, to, reason, to, to, id);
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
                if (runs.active(id).isEmpty())   // lease taken before attempts existed (pre-V5 data)
                    runs.start(t, agentId, sessionId, in.str("model"), ((Number) lease.get().get("epoch")).intValue(), runs.policyFor(t));
                return claimResult(id, (String) lease.get().get("leaseToken"), false);
            }
            throw ApiException.conflict("ALREADY_CLAIMED", "Task is leased by another agent",
                    Map.of("holderAgentId", lease.get().get("holderAgentId"), "expiresAt", lease.get().get("expiresAt")));
        }
        String previousHolder = lease.map(l -> (String) l.get("holderAgentId")).orElse(null);
        // policy preflight (concurrency, attempts, model, budget reservation); an expired previous attempt is closed first
        PolicyService.Effective pol = runs.policyFor(t);
        String model = in.str("model");
        if (model == null && sessionId != null)
            model = db.scalar(String.class, "SELECT a.model FROM agent_session s JOIN agent_instance a ON a.id = s.agent_id WHERE s.id = ?", sessionId);
        runs.active(id).ifPresent(r -> runs.end((String) r.get("id"), "ABANDONED", "LEASE_EXPIRED_TAKEOVER"));
        runs.preflight(t, agentId, model, pol);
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
        Map<String, Object> run = runs.start(t, agentId, sessionId, model, epoch, pol);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentId);
        payload.put("runId", run.get("id"));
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
        runs.active(id).ifPresent(run -> {
            r.put("runId", run.get("id"));
            r.put("attempt", run.get("attemptNo"));
            r.put("controlLevel", run.get("controlLevel"));
            if (run.get("resumeContext") != null) r.put("resumeContext", run.get("resumeContext"));
        });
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

    void endActiveRun(String taskId, String status, String reason) { runs.endActive(taskId, status, reason); }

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
        if (runs.active(id).isEmpty()) {
            var l = db.one("SELECT * FROM task_lease WHERE task_id = ?", id);
            if (l.isPresent()) runs.start(t, (String) l.get().get("holderAgentId"), in.str("sessionId", (String) l.get().get("holderSessionId")), null,
                    ((Number) l.get().get("epoch")).intValue(), runs.policyFor(t));
        }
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

    /**
     * Agent completion is a claim, not a verdict: the checklist must be done, the attempt ends COMPLETED, and the task
     * moves to VERIFYING / REVIEW / DONE depending on which completion requirements are already verified.
     * A human reviewer calling this on a REVIEW/VERIFYING task records a REVIEW verdict instead.
     */
    @Transactional
    public Map<String, Object> complete(In in) {
        Principal me = Auth.requireWrite();
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        String status = (String) t.get("status");
        if ("REVIEW".equals(status) || "VERIFYING".equals(status)) {
            if (!me.isHuman() || !me.isReviewer())
                throw ApiException.forbidden("REVIEW_REQUIRES_HUMAN", "Task is in " + status + "; completion requires verification / a human reviewer");
            Map<String, Object> rv = new LinkedHashMap<>();
            rv.put("taskId", id); rv.put("kind", "REVIEW"); rv.put("status", "PASSED"); rv.put("summary", in.str("summary", "accepted"));
            verifications.record(In.of(db.mapper().valueToTree(rv)));
            return get(id);
        }
        checkLease(t, in.str("leaseToken"));
        if (!TaskStateMachine.allowed(status, "VERIFYING") && !TaskStateMachine.allowed(status, "DONE"))
            throw ApiException.conflict("INVALID_TRANSITION", status + " -> completion (start the task first)");
        requireChecklistComplete(id, me);
        List<String> changed = in.strings("changedFiles");
        db.update("""
                UPDATE task SET test_result = coalesce(?::jsonb, test_result),
                  changed_files = CASE WHEN ?::jsonb IS NULL THEN changed_files
                    ELSE (SELECT coalesce(jsonb_agg(DISTINCT x), '[]'::jsonb) FROM jsonb_array_elements(changed_files || ?::jsonb) x) END
                WHERE id = ?""", in.json("testResult") == null ? null : db.json(in.json("testResult")),
                changed.isEmpty() ? null : db.json(changed), changed.isEmpty() ? null : db.json(changed), id);
        runs.active(id).ifPresent(r -> {
            db.update("UPDATE task_run SET reported_summary = ?, head_commit = coalesce(?, head_commit) WHERE id = ?",
                    dev.acc.common.SecretMasker.mask(in.str("summary")), in.str("headCommit"), r.get("id"));
            runs.end((String) r.get("id"), "COMPLETED", "agent reported completion");
        });
        // an agent's own test claim is kept as REPORTED evidence; it does not satisfy an OBSERVED requirement
        if (in.json("testResult") != null) {
            var tr = in.json("testResult");
            boolean passed = tr.path("failed").asInt(0) == 0 && !tr.path("passed").isMissingNode();
            db.update("""
                    INSERT INTO verification(id, task_id, run_id, project_id, kind, status, provenance, source, summary, evidence, created_by)
                    VALUES (?,?,(SELECT id FROM task_run WHERE task_id = ? ORDER BY attempt_no DESC LIMIT 1),?, 'TEST', ?, 'REPORTED', 'agent', ?, ?::jsonb, ?)""",
                    Ids.next("ver"), id, id, t.get("projectId"), passed ? "PASSED" : "FAILED", "self-reported test result", db.json(tr), me.id());
        }
        releaseLease(id);
        List<String> missing = verifications.missing(lock(id), runs.policyFor(t));
        String to = missing.isEmpty() ? "DONE" : missing.equals(List.of("REVIEW")) ? "REVIEW" : "VERIFYING";
        if (!missing.isEmpty())
            db.update("UPDATE task SET next_action = ? WHERE id = ?", "REVIEW".equals(to) ? "human review" : "verify: " + String.join(", ", missing), id);
        setStatus(lock(id), to, in.str("summary"));
        return get(id);
    }

    @Transactional
    public Map<String, Object> fail(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        if (!TaskStateMachine.allowed((String) t.get("status"), "FAILED"))
            throw ApiException.conflict("INVALID_TRANSITION", t.get("status") + " -> FAILED");
        runs.endActive(id, "FAILED", in.req("reason"));
        setStatus(t, "FAILED", in.req("reason"));
        releaseLease(id);
        escalateIfNeeded(id);
        return get(id);
    }

    @Transactional
    public Map<String, Object> release(In in) {
        String id = resolveId(in.req("taskId"));
        Map<String, Object> t = lock(id);
        checkLease(t, in.str("leaseToken"));
        runs.endActive(id, "RELEASED", in.str("reason", "released"));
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
        requireHuman("HUMAN".equals(type) ? assignee : null, "assigneeId");
        runs.endActive(id, "ABANDONED", "REASSIGNED");
        releaseLease(id);
        audit.record("task.reassign", "task", id, (String) t.get("projectId"), id,
                Map.of("type", type, "assignee", String.valueOf(assignee), "reason", String.valueOf(in.str("reason"))));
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

    /** Repeated failed attempts stop automatic retries and hand the task to its accountable human. */
    @Transactional
    public void escalateIfNeeded(String taskId) {
        Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ?", taskId).orElseThrow();
        int threshold = runs.policyFor(t).intAt("limits.failuresBeforeEscalation", 2);
        List<Map<String, Object>> recent = db.list("SELECT status FROM task_run WHERE task_id = ? AND status <> 'RUNNING' ORDER BY attempt_no DESC LIMIT ?",
                taskId, threshold);
        boolean allFailed = recent.size() >= threshold && recent.stream().allMatch(r -> RunService.FAILED_LIKE.contains(r.get("status")));
        if (!allFailed || TaskStateMachine.TERMINAL.contains(t.get("status")) || "BLOCKED".equals(t.get("status"))) return;
        String owner = (String) t.get("ownerId");
        db.update("UPDATE task SET assignee_type = ?, assignee_id = ?, next_action = ? WHERE id = ?", owner == null ? "NONE" : "HUMAN", owner,
                "decide: " + threshold + " consecutive failed attempts", taskId);
        if (TaskStateMachine.allowed((String) t.get("status"), "BLOCKED"))
            setStatus(lock(taskId), "BLOCKED", "[ESCALATED] " + threshold + " consecutive failed attempts");
        db.update("INSERT INTO approval_request(id, project_id, task_id, kind, title, detail) VALUES (?,?,?, 'DECISION', ?, ?)",
                Ids.next("apr"), t.get("projectId"), taskId, "Repeated failures on " + t.get("key") + ": decide next step",
                "Automatic retries stopped after " + threshold + " failed attempts. Options: raise the attempt limit, change model/approach, or cancel.");
        events.record("task.escalated", (String) t.get("projectId"), null, null, taskId, Map.of("failedAttempts", threshold, "owner", String.valueOf(owner)));
    }

    private void requireOwnerOrOperator(Principal me, Map<String, Object> t, String what) {
        if (!me.isOperator() && !me.id().equals(t.get("ownerId")))
            throw ApiException.forbidden("FORBIDDEN", "Only an operator or the task owner can " + what);
    }

    /** Cancel the task: the running attempt gets a cancel request (delivered to the executor), the lease is fenced at once. */
    @Transactional
    public Map<String, Object> cancel(String idOrKey, String reason) {
        Principal me = Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        requireOwnerOrOperator(me, t, "cancel");
        if (TaskStateMachine.TERMINAL.contains(t.get("status"))) return get(id);
        runs.active(id).ifPresent(r -> runs.requestCancel((String) r.get("id"), "TASK_CANCELLED: " + reason, me.id()));
        audit.record("task.cancel", "task", id, (String) t.get("projectId"), id, Map.of("reason", String.valueOf(reason)));
        releaseLease(id);
        setStatus(t, "CANCELLED", reason);
        return get(id);
    }

    /** Stop the current attempt but keep the task (paused as BLOCKED, resumable). */
    @Transactional
    public Map<String, Object> stop(String idOrKey, String reason) {
        Principal me = Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        requireOwnerOrOperator(me, t, "stop work");
        var run = runs.active(id).orElseThrow(() -> ApiException.conflict("NO_ACTIVE_RUN", "No running attempt to stop"));
        runs.requestCancel((String) run.get("id"), "STOPPED: " + reason, me.id());
        audit.record("run.stop", "run", (String) run.get("id"), (String) t.get("projectId"), id, Map.of("reason", String.valueOf(reason)));
        releaseLease(id);
        if (TaskStateMachine.allowed((String) t.get("status"), "BLOCKED")) setStatus(t, "BLOCKED", "[STOPPED] " + reason);
        return get(id);
    }

    /** Resume a paused/cancelled task: the next claim becomes a new attempt with resume_of + a server-built resume context. */
    @Transactional
    public Map<String, Object> resume(String idOrKey, String note) {
        Principal me = Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        String st = (String) t.get("status");
        if (!"BLOCKED".equals(st) && !"CANCELLED".equals(st))
            throw ApiException.conflict("INVALID_TRANSITION", "Only BLOCKED or CANCELLED tasks can be resumed");
        if ("CANCELLED".equals(st) && !me.isOperator()) throw ApiException.forbidden("FORBIDDEN", "Only an operator can reopen a cancelled task");
        // stops / escalations / budget blocks are human decisions: agents cannot lift them
        if (!me.isHuman()) throw ApiException.forbidden("FORBIDDEN", "Only a human (owner or operator) can resume a blocked task");
        requireOwnerOrOperator(me, t, "resume");
        var active = runs.active(id);
        if (active.isPresent())
            throw ApiException.conflict("STOP_NOT_CONFIRMED", "The previous attempt has not confirmed that it stopped",
                    Map.of("runId", active.get().get("id"), "controlLevel", active.get().get("controlLevel")));
        audit.record("task.resume", "task", id, (String) t.get("projectId"), id, Map.of("note", String.valueOf(note)));
        // a stopped AI attempt does not keep ownership: any agent may continue from the resume context
        if ("AGENT".equals(t.get("assigneeType"))) db.update("UPDATE task SET assignee_type = 'NONE', assignee_id = NULL WHERE id = ?", id);
        if ("CANCELLED".equals(st)) setStatus(t, "BACKLOG", note);
        setStatus(lock(id), "READY", note == null ? "resumed" : note);
        return get(id);
    }

    /** Retry a failed task (counts against limits.maxAttempts). */
    @Transactional
    public Map<String, Object> retry(String idOrKey, String note) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        Map<String, Object> t = lock(id);
        if (!"FAILED".equals(t.get("status"))) throw ApiException.conflict("INVALID_TRANSITION", "Only FAILED tasks can be retried");
        audit.record("task.retry", "task", id, (String) t.get("projectId"), id, Map.of("note", String.valueOf(note)));
        setStatus(t, "READY", note == null ? "retry" : note);
        db.update("UPDATE task SET assignee_type = 'NONE', assignee_id = NULL WHERE id = ?", id);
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
