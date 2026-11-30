package dev.acc.service;

import com.fasterxml.jackson.databind.JsonNode;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.common.SecretMasker;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import dev.acc.security.Principal;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Verification results and the completion gate. A task reaches DONE only when every requirement of its type
 * (policy.completion) has a PASSED result -- OBSERVED unless the policy accepts reports -- and, if review is
 * required, a human REVIEW verdict. An agent saying "done" moves the task to VERIFYING, never straight to DONE.
 */
@Service
public class VerificationService {
    static final Set<String> KINDS = Set.of("TEST", "BUILD", "LINT", "SECURITY_SCAN", "ARTIFACT", "REVIEW");
    private final Db db;
    private final EventStore events;
    private final RunService runs;
    private final AuditService audit;
    private final TaskService tasks;

    public VerificationService(Db db, EventStore events, RunService runs, AuditService audit, @Lazy TaskService tasks) {
        this.db = db;
        this.events = events;
        this.runs = runs;
        this.audit = audit;
        this.tasks = tasks;
    }

    public List<String> requirements(Map<String, Object> task, PolicyService.Effective pol) {
        List<String> req = new ArrayList<>(RunService.list(pol.at("completion." + task.get("type"))));
        if (req.isEmpty()) req.addAll(RunService.list(pol.at("completion.default")));
        if (Boolean.TRUE.equals(task.get("requiresReview")) && !req.contains("REVIEW")) req.add("REVIEW");
        return req;
    }

    /** Requirements not yet satisfied by the latest result of each kind. */
    public List<String> missing(Map<String, Object> task, PolicyService.Effective pol) {
        boolean acceptReported = pol.at("completion.acceptReported") != null && pol.at("completion.acceptReported").asBoolean();
        boolean allowSelf = pol.at("completion.allowSelfVerification") == null || pol.at("completion.allowSelfVerification").asBoolean();
        List<String> out = new ArrayList<>();
        for (String kind : requirements(task, pol)) {
            var latest = db.one("SELECT status, provenance FROM verification WHERE task_id = ? AND kind = ? AND (? OR NOT self_verified) ORDER BY created_at DESC LIMIT 1",
                    task.get("id"), kind, allowSelf);
            boolean ok = latest.isPresent() && "PASSED".equals(latest.get().get("status"))
                    && ("OBSERVED".equals(latest.get().get("provenance")) || acceptReported);
            if (!ok) out.add(kind);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> record(In in) {
        Principal me = Auth.requireWrite();
        String taskId = tasks.resolveId(in.req("taskId"));
        Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ? FOR UPDATE", taskId).orElseThrow();
        Auth.checkProject((String) t.get("projectId"));
        String kind = in.req("kind").toUpperCase();
        if (!KINDS.contains(kind)) throw ApiException.bad("kind must be one of " + KINDS);
        String status = in.oneOf("status", null, "PASSED", "FAILED", "ERROR", "SKIPPED");
        if (status == null) throw ApiException.bad("'status' is required");
        // REVIEW verdicts come only from humans (assigned reviewer, any reviewer, or operator)
        if ("REVIEW".equals(kind)) {
            Auth.requireReviewer();
            if (t.get("reviewerId") != null && !me.id().equals(t.get("reviewerId")) && !me.isOperator())
                throw ApiException.forbidden("NOT_REVIEWER", "Task has an assigned reviewer");
        }
        // OBSERVED only for results produced by an executing tool (acc verify / CI) or a human review; agents' own claims are REPORTED
        String provenance = "REVIEW".equals(kind) ? "OBSERVED" : in.oneOf("provenance", "REPORTED", "OBSERVED", "REPORTED");
        if ("OBSERVED".equals(provenance) && !"REVIEW".equals(kind) && in.str("source", "agent").equals("agent"))
            provenance = "REPORTED";
        String ref = in.str("sourceRef");
        if (ref != null) {
            var dup = db.one("SELECT id FROM verification WHERE source_ref = ?", ref);
            if (dup.isPresent()) return get((String) dup.get().get("id"));
        }
        String runId = in.has("runId") ? in.str("runId") : db.one("SELECT id FROM task_run WHERE task_id = ? ORDER BY attempt_no DESC LIMIT 1", taskId)
                .map(r -> (String) r.get("id")).orElse(null);
        // self-verification: an agent principal verifying a task it executed (cannot be told apart from a forged result)
        boolean self = !me.isHuman() && Boolean.TRUE.equals(db.scalar(Boolean.class,
                "SELECT EXISTS(SELECT 1 FROM task_run WHERE task_id = ? AND principal_id = ?)", taskId, me.id()));
        String id = Ids.next("ver");
        db.update("""
                INSERT INTO verification(id, task_id, run_id, project_id, kind, status, provenance, source, command, exit_code, duration_ms, commit,
                  summary, evidence, created_by, source_ref, self_verified) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?)""",
                id, taskId, runId, t.get("projectId"), kind, status, provenance, in.str("source", "REVIEW".equals(kind) ? "human-review" : "agent"),
                SecretMasker.mask(in.str("command")), in.integer("exitCode"), in.lng("durationMs"), in.str("commit"),
                SecretMasker.mask(in.str("summary")), SecretMasker.mask(db.json(in.json("evidence") == null ? Map.of() : in.json("evidence"))), me.id(), ref, self);
        events.append(new EventStore.Envelope(Ids.next("evt"), "verification.recorded", EventStore.SCHEMA_VERSION, (String) t.get("projectId"),
                in.str("agentId"), in.str("sessionId"), taskId, java.time.Instant.now(), in.str("source", "agent"), provenance,
                Map.of("verificationId", id, "kind", kind, "status", status)));
        if ("REVIEW".equals(kind)) audit.record("review." + status.toLowerCase(), "task", taskId, (String) t.get("projectId"), taskId,
                Map.of("summary", String.valueOf(in.str("summary"))));
        applyGate(taskId);
        return get(id);
    }

    /** Moves VERIFYING / REVIEW tasks forward or back based on results. */
    void applyGate(String taskId) {
        Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ?", taskId).orElseThrow();
        String st = (String) t.get("status");
        if (!"VERIFYING".equals(st) && !"REVIEW".equals(st)) return;
        PolicyService.Effective pol = runs.policyFor(t);
        List<String> miss = missing(t, pol);
        var latest = db.one("SELECT kind, status, summary FROM verification WHERE task_id = ? ORDER BY created_at DESC LIMIT 1", taskId).orElse(Map.of());
        if (("FAILED".equals(latest.get("status")) || "ERROR".equals(latest.get("status")))) {
            // failed check -> rework (a new attempt), with the failure as the next action
            db.update("UPDATE task SET next_action = ? WHERE id = ?", "fix failing " + latest.get("kind") + ": " + latest.get("summary"), taskId);
            tasks.systemSetStatus(taskId, "READY", "[VERIFICATION] " + latest.get("kind") + " failed");
            return;
        }
        if (miss.isEmpty()) tasks.systemSetStatus(taskId, "DONE", "all completion requirements verified");
        else if (miss.equals(List.of("REVIEW")) && "VERIFYING".equals(st)) tasks.systemSetStatus(taskId, "REVIEW", "awaiting human review");
        else db.update("UPDATE task SET next_action = ? WHERE id = ?", "verify: " + String.join(", ", miss), taskId);
    }

    public Map<String, Object> get(String id) {
        Map<String, Object> v = db.require("Verification", "SELECT * FROM verification WHERE id = ?", id);
        Auth.checkProject((String) v.get("projectId"));
        return v;
    }

    public List<Map<String, Object>> forTask(String taskId) {
        return db.list("""
                SELECT v.*, p.name AS created_by_name FROM verification v LEFT JOIN principal p ON p.id = v.created_by
                WHERE v.task_id = ? ORDER BY v.created_at DESC""", taskId);
    }

    public List<Map<String, Object>> recent(int limit) {
        return db.list("""
                SELECT v.id, v.kind, v.status, v.provenance, v.summary, v.created_at, t.key AS task_key, t.id AS task_id, pr.key AS project_key
                FROM verification v JOIN task t ON t.id = v.task_id JOIN project pr ON pr.id = v.project_id
                WHERE """ + Auth.scope("v.project_id") + " ORDER BY v.created_at DESC LIMIT ?", limit);
    }

}
