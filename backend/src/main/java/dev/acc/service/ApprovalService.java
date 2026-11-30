package dev.acc.service;

import dev.acc.common.*;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import dev.acc.security.Principal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Human-in-the-loop requests. Agents may create and cancel their own requests and poll them; only HUMAN operators
 * can resolve. Waiting tasks resume to their previous status on approval, go BLOCKED on rejection.
 */
@Service
public class ApprovalService {
    private static final List<String> KINDS = List.of("APPROVAL", "DECISION", "INPUT", "API_KEY", "PERMISSION", "REQUIREMENT",
            "CODE_REVIEW", "DEPLOY", "PAUSE_RESUME");
    private final Db db;
    private final EventStore events;
    private final ProjectService projects;
    private final TaskService tasks;
    private final AuditService audit;

    public ApprovalService(Db db, EventStore events, ProjectService projects, TaskService tasks, AuditService audit) {
        this.audit = audit;
        this.db = db;
        this.events = events;
        this.projects = projects;
        this.tasks = tasks;
    }

    @Transactional
    public Map<String, Object> request(In in) {
        Principal me = Auth.requireWrite();
        String taskId = in.has("taskId") ? tasks.resolveId(in.str("taskId")) : null;
        String projectId = projects.resolveFrom(in).orElseGet(() -> taskId == null ? null : db.scalar(String.class, "SELECT project_id FROM task WHERE id = ?", taskId));
        if (projectId == null) throw ApiException.bad("projectId or taskId is required");
        Auth.checkProject(projectId);
        String kind = in.str("kind", "APPROVAL").toUpperCase();
        if (!KINDS.contains(kind)) throw ApiException.bad("kind must be one of " + KINDS);
        String id = Ids.next("apr");
        db.update("""
                INSERT INTO approval_request(id, project_id, task_id, session_id, agent_id, kind, title, detail, options)
                VALUES (?,?,?,?,?,?,?,?,?::jsonb)""", id, projectId, taskId, in.str("sessionId"), in.str("agentId"), kind,
                SecretMasker.mask(in.req("title")), SecretMasker.mask(in.str("detail")), db.json(in.strings("options")));
        if (taskId != null) {
            Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ? FOR UPDATE", taskId).orElseThrow();
            String st = (String) t.get("status");
            String wait = "INPUT".equals(kind) ? "WAITING_INPUT" : "WAITING_APPROVAL";
            if (!st.startsWith("WAITING_") && TaskStateMachine.allowed(st, wait)) {
                db.update("UPDATE task SET status_before_wait = ? WHERE id = ?", st, taskId);
                tasks.systemSetStatus(taskId, wait, "approval " + id + ": " + in.req("title"));
            }
        }
        events.record("approval.requested", projectId, in.str("agentId"), in.str("sessionId"), taskId,
                Map.of("approvalId", id, "kind", kind, "title", in.str("title"), "requestedBy", me.id()));
        return get(id);
    }

    @Transactional
    public Map<String, Object> resolve(String id, In in) {
        Principal me = Auth.current();
        if (!"HUMAN".equals(me.kind()) || !me.isOperator())
            throw ApiException.forbidden("SELF_APPROVAL_FORBIDDEN", "Only a human operator can resolve approval requests");
        Map<String, Object> a = db.one("SELECT * FROM approval_request WHERE id = ? FOR UPDATE", id).orElseThrow(() -> ApiException.notFound("Approval", id));
        Auth.checkProject((String) a.get("projectId"));
        String decision = in.oneOf("decision", null, "APPROVED", "REJECTED");
        if (decision == null) throw ApiException.bad("'decision' is required (APPROVED|REJECTED)");
        if (!"PENDING".equals(a.get("status"))) {
            if (decision.equals(a.get("status"))) return get(id);   // idempotent replay
            throw ApiException.conflict("ALREADY_RESOLVED", "Approval is already " + a.get("status"));
        }
        db.update("UPDATE approval_request SET status = ?, resolution = ?, resolved_option = ?, resolved_by = ?, resolved_at = now() WHERE id = ?",
                decision, SecretMasker.mask(in.str("note")), in.str("option"), me.id(), id);
        String taskId = (String) a.get("taskId");
        if (taskId != null) {
            Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ? FOR UPDATE", taskId).orElseThrow();
            Integer stillPending = db.scalar(Integer.class, "SELECT count(*) FROM approval_request WHERE task_id = ? AND status = 'PENDING'", taskId);
            String st = (String) t.get("status");
            if (st.startsWith("WAITING_") && (stillPending == null || stillPending == 0)) {
                String back = "APPROVED".equals(decision) ? Objects.toString(t.get("statusBeforeWait"), "RUNNING") : "BLOCKED";
                if (!TaskStateMachine.allowed(st, back)) back = "APPROVED".equals(decision) ? "RUNNING" : "BLOCKED";
                tasks.systemSetStatus(taskId, back, "APPROVED".equals(decision) ? null : "[REJECTED] " + a.get("title") + optional(in.str("note")));
            }
        }
        events.record("approval.resolved", (String) a.get("projectId"), (String) a.get("agentId"), (String) a.get("sessionId"), taskId,
                Map.of("approvalId", id, "decision", decision, "option", String.valueOf(in.str("option")), "resolvedBy", me.id()));
        audit.record("approval." + decision.toLowerCase(), "approval", id, (String) a.get("projectId"), taskId,
                Map.of("kind", a.get("kind"), "title", a.get("title"), "option", String.valueOf(in.str("option"))));
        return get(id);
    }

    @Transactional
    public Map<String, Object> cancel(String id) {
        Principal me = Auth.requireWrite();
        Map<String, Object> a = db.require("Approval", "SELECT * FROM approval_request WHERE id = ?", id);
        Auth.checkProject((String) a.get("projectId"));
        if (!"PENDING".equals(a.get("status"))) return get(id);
        db.update("UPDATE approval_request SET status = 'CANCELLED', resolved_by = ?, resolved_at = now() WHERE id = ?", me.id(), id);
        events.record("approval.resolved", (String) a.get("projectId"), (String) a.get("agentId"), null, (String) a.get("taskId"),
                Map.of("approvalId", id, "decision", "CANCELLED"));
        return get(id);
    }

    private static String optional(String note) { return note == null ? "" : " - " + note; }

    public Map<String, Object> get(String id) {
        Map<String, Object> a = db.one("""
                SELECT a.*, t.key AS task_key, t.title AS task_title, t.status AS task_status, p.key AS project_key, ag.name AS agent_name
                FROM approval_request a JOIN project p ON p.id = a.project_id LEFT JOIN task t ON t.id = a.task_id
                LEFT JOIN agent_instance ag ON ag.id = a.agent_id WHERE a.id = ?""", id).orElseThrow(() -> ApiException.notFound("Approval", id));
        Auth.checkProject((String) a.get("projectId"));
        return a;
    }

    public List<Map<String, Object>> list(String status, String projectId) {
        return db.list("""
                SELECT a.*, t.key AS task_key, t.title AS task_title, t.status AS task_status, p.key AS project_key, ag.name AS agent_name
                FROM approval_request a JOIN project p ON p.id = a.project_id LEFT JOIN task t ON t.id = a.task_id
                LEFT JOIN agent_instance ag ON ag.id = a.agent_id
                WHERE (?::text IS NULL OR a.status = ?) AND (?::text IS NULL OR a.project_id = ?) AND """ + Auth.scope("a.project_id") + """
                  AND (?::text IS NOT NULL OR """ + Auth.active("a.project_id") + ")" + """
                ORDER BY (a.status = 'PENDING') DESC, a.created_at DESC LIMIT 300""", status, status, projectId, projectId, projectId);
    }
}
