package dev.acc.service;

import com.fasterxml.jackson.databind.JsonNode;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Execution attempts. A task has many runs; a run is never rewritten into another attempt. Run start applies policy
 * (concurrency, attempts, model, budget reservation); run end settles the reservation. Cancellation is a request
 * recorded on the run and delivered to the executor (wrapper / Claude hook); it is acknowledged only when observed.
 */
@Service
public class RunService {
    private final Db db;
    private final EventStore events;
    private final PolicyService policy;
    private final BudgetService budgets;
    private final AuditService audit;
    private final TaskService tasks;

    public RunService(Db db, EventStore events, PolicyService policy, BudgetService budgets, AuditService audit, @Lazy TaskService tasks) {
        this.db = db;
        this.events = events;
        this.policy = policy;
        this.budgets = budgets;
        this.audit = audit;
        this.tasks = tasks;
    }

    static final Set<String> FAILED_LIKE = Set.of("FAILED", "ABANDONED");

    public Optional<Map<String, Object>> active(String taskId) {
        return db.one("SELECT * FROM task_run WHERE task_id = ? AND status = 'RUNNING'", taskId);
    }

    public Optional<Map<String, Object>> activeForSession(String sessionId) {
        if (sessionId == null) return Optional.empty();
        return db.one("SELECT * FROM task_run WHERE session_id = ? AND status = 'RUNNING' ORDER BY started_at DESC LIMIT 1", sessionId);
    }

    public PolicyService.Effective policyFor(Map<String, Object> task) {
        return policy.effective((String) task.get("projectId"), (JsonNode) task.get("policyOverrides"));
    }

    /** All pre-start checks. Throws a stable error code; nothing is written when a check fails. */
    public void preflight(Map<String, Object> task, String agentId, String model, PolicyService.Effective pol) {
        String taskId = (String) task.get("id"), projectId = (String) task.get("projectId");
        int maxConcurrent = pol.intAt("limits.maxConcurrentRuns", 5);
        Integer running = db.scalar(Integer.class, "SELECT count(*) FROM task_run WHERE project_id = ? AND status = 'RUNNING'", projectId);
        if (running != null && running >= maxConcurrent)
            throw ApiException.conflict("CONCURRENCY_LIMIT", "Project already has " + running + " running attempt(s) (limit " + maxConcurrent + ")",
                    Map.of("running", running, "limit", maxConcurrent));
        int maxAttempts = pol.intAt("limits.maxAttempts", 3);
        Integer failed = db.scalar(Integer.class, "SELECT count(*) FROM task_run WHERE task_id = ? AND status IN ('FAILED','ABANDONED','CANCELLED')", taskId);
        if (failed != null && failed >= maxAttempts)
            throw ApiException.conflict("RETRY_LIMIT", failed + " unsuccessful attempt(s) reached the limit of " + maxAttempts
                    + "; a human must raise the limit (task policy override) or reassign", Map.of("attempts", failed, "limit", maxAttempts));
        if (model != null) {
            List<String> recommended = allowedModels(pol, (String) task.get("risk"));
            if (!modelAllowed(pol, (String) task.get("risk"), model))
                throw ApiException.conflict("MODEL_NOT_ALLOWED", "Model " + model + " is not allowed for " + task.get("risk") + "-risk work",
                        Map.of("model", model, "allowed", recommended, "fallback", list(pol.at("models.fallback"))));
        }
        JsonNode reserve = pol.at("limits.runReserve");
        BigDecimal amt = reserve == null ? null : new BigDecimal(reserve.path("amount").asText("0"));
        String cur = reserve == null ? null : reserve.path("currency").asText("USD");
        budgets.checkReserve("PROJECT", projectId, pol.at("budget"), amt, cur);
        budgets.checkReserve("TASK", taskId, pol.at("taskBudget"), amt, cur);
    }

    static List<String> list(JsonNode n) {
        List<String> out = new ArrayList<>();
        if (n != null && n.isArray()) n.forEach(x -> out.add(x.asText()));
        return out;
    }

    List<String> allowedModels(PolicyService.Effective pol, String risk) {
        List<String> byRisk = list(pol.at("models.byRisk." + (risk == null ? "MEDIUM" : risk)));
        return byRisk.isEmpty() ? list(pol.at("models.allowed")) : byRisk;
    }

    boolean modelAllowed(PolicyService.Effective pol, String risk, String model) {
        List<String> patterns = allowedModels(pol, risk);
        if (patterns.isEmpty()) return true;
        for (String p : patterns) {
            String rx = Pattern.quote(p).replace("*", "\\E.*\\Q");
            if (model.matches(rx)) return true;
        }
        return false;
    }

    /** Creates attempt n+1. Links to the previous attempt (retry_of for failures, resume_of otherwise). */
    @Transactional
    public Map<String, Object> start(Map<String, Object> task, String agentId, String sessionId, String model, int leaseEpoch, PolicyService.Effective pol) {
        String taskId = (String) task.get("id");
        var prev = db.one("SELECT * FROM task_run WHERE task_id = ? ORDER BY attempt_no DESC LIMIT 1", taskId);
        if (prev.isPresent() && "RUNNING".equals(prev.get().get("status")))
            end((String) prev.get().get("id"), "ABANDONED", "LEASE_EXPIRED_TAKEOVER");
        int attempt = prev.map(p -> ((Number) p.get("attemptNo")).intValue() + 1).orElse(1);
        // retry_of: the previous attempt failed or was abandoned; resume_of: it was stopped, handed off, released or completed
        String retryOf = prev.filter(p -> FAILED_LIKE.contains(p.get("status"))).map(p -> (String) p.get("id")).orElse(null);
        String resumeOf = prev.filter(p -> retryOf == null).map(p -> (String) p.get("id")).orElse(null);
        Map<String, Object> s = sessionId == null ? Map.of() : db.one("SELECT * FROM agent_session WHERE id = ?", sessionId).orElse(Map.of());
        String provider = s.isEmpty() ? db.scalar(String.class, "SELECT provider_id FROM agent_instance WHERE id = ?", agentId) : (String) s.get("providerId");
        String level = String.valueOf(s.get("integrationLevel"));
        String channel = "WRAPPER".equals(level) ? "WRAPPER" : ("NATIVE".equals(level) && "claude-code".equals(provider)) ? "CLAUDE_HOOK" : "NONE";
        JsonNode reserve = pol.at("limits.runReserve");
        String id = Ids.next("run");
        Map<String, Object> resume = (prev.isPresent()) ? resumeContext(taskId) : null;
        db.update("""
                INSERT INTO task_run(id, task_id, project_id, attempt_no, agent_id, session_id, provider_id, model, control_level, control_channel,
                  lease_epoch, retry_of, resume_of, repo, branch, worktree, policy_refs, effective_policy, reserve_amount, reserve_currency, resume_context,
                  principal_id)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?::jsonb,?)""",
                id, taskId, task.get("projectId"), attempt, agentId, sessionId, provider,
                model != null ? model : db.scalar(String.class, "SELECT model FROM agent_instance WHERE id = ?", agentId),
                "NONE".equals(channel) ? "OBSERVE_ONLY" : "CONTROLLED", channel, leaseEpoch, retryOf, resumeOf,
                s.get("gitRepo"), s.get("gitBranch"), s.get("gitWorktree"), db.json(pol.refs()), db.json(pol.body()),
                reserve == null ? null : new BigDecimal(reserve.path("amount").asText("0")), reserve == null ? null : reserve.path("currency").asText("USD"),
                resume == null ? null : db.json(resume), Auth.current().id());
        events.record("run.started", (String) task.get("projectId"), agentId, sessionId, taskId,
                Map.of("runId", id, "attempt", attempt, "controlLevel", "NONE".equals(channel) ? "OBSERVE_ONLY" : "CONTROLLED", "channel", channel,
                        "retryOf", String.valueOf(retryOf), "resumeOf", String.valueOf(resumeOf)));
        return db.one("SELECT * FROM task_run WHERE id = ?", id).orElseThrow();
    }

    /** Ends a run exactly once (later calls are no-ops). Reservation is released by status change. */
    @Transactional
    public void end(String runId, String status, String reason) {
        var r = db.one("UPDATE task_run SET status = ?, end_reason = ?, ended_at = now() WHERE id = ? AND status = 'RUNNING' RETURNING *", status, reason, runId);
        r.ifPresent(run -> events.record("run.ended", (String) run.get("projectId"), (String) run.get("agentId"), (String) run.get("sessionId"),
                (String) run.get("taskId"), Map.of("runId", runId, "status", status, "reason", String.valueOf(reason))));
    }

    public void endActive(String taskId, String status, String reason) {
        active(taskId).ifPresent(r -> end((String) r.get("id"), status, reason));
    }

    // ------------------------------------------------------------------ cancellation (request -> delivery -> acknowledgement)
    @Transactional
    public Map<String, Object> requestCancel(String runId, String reason, String by) {
        int n = db.update("UPDATE task_run SET cancel_requested_at = now(), cancel_reason = ?, cancel_requested_by = ? WHERE id = ? AND status = 'RUNNING' AND cancel_requested_at IS NULL",
                reason, by, runId);
        Map<String, Object> run = db.one("SELECT * FROM task_run WHERE id = ?", runId).orElseThrow();
        if (n > 0) events.record("run.cancel.requested", (String) run.get("projectId"), (String) run.get("agentId"), (String) run.get("sessionId"),
                (String) run.get("taskId"), Map.of("runId", runId, "reason", String.valueOf(reason), "deliverable", "CONTROLLED".equals(run.get("controlLevel"))));
        return run;
    }

    /** Called when the executor confirms it stopped (wrapper killed the process, hook returned continue:false, session ended). */
    @Transactional
    public void acknowledgeCancel(String runId, String source) {
        db.one("SELECT project_id FROM task_run WHERE id = ?", runId).ifPresent(x -> Auth.checkProject((String) x.get("projectId")));
        var r = db.one("""
                UPDATE task_run SET status = 'CANCELLED', cancel_acknowledged_at = now(), cancel_ack_source = ?, ended_at = now(),
                  end_reason = coalesce(cancel_reason, 'CANCELLED') WHERE id = ? AND status = 'RUNNING' AND cancel_requested_at IS NOT NULL RETURNING *""", source, runId);
        r.ifPresent(run -> {
            events.append(new EventStore.Envelope(Ids.next("evt"), "run.cancel.acknowledged", EventStore.SCHEMA_VERSION, (String) run.get("projectId"),
                    (String) run.get("agentId"), (String) run.get("sessionId"), (String) run.get("taskId"), Instant.now(), source, "OBSERVED",
                    Map.of("runId", runId, "source", source)));
            tasks.releaseLease((String) run.get("taskId"));
            // policy-initiated stops (budget / tool cap / time limit) leave the task visibly blocked for a human decision;
            // user-initiated cancel/stop already moved the task to CANCELLED/BLOCKED
            String st = db.scalar(String.class, "SELECT status FROM task WHERE id = ?", run.get("taskId"));
            if (("RUNNING".equals(st) || "ASSIGNED".equals(st)) && TaskStateMachine.allowed(st, "BLOCKED"))
                tasks.systemSetStatus((String) run.get("taskId"), "BLOCKED", "[STOPPED] " + run.get("cancelReason"));
        });
    }

    /** Control payload polled by executors (wrapper heartbeat, Claude PreToolUse hook). */
    public Map<String, Object> control(String sessionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        var run = activeForSession(sessionId);
        Map<String, Object> s = db.one("SELECT project_id FROM agent_session WHERE id = ?", sessionId)
                .orElseThrow(() -> ApiException.notFound("Session", sessionId));
        Auth.checkProject((String) s.get("projectId"));
        PolicyService.Effective pol = policy.effective((String) s.get("projectId"), null);
        out.put("commandRules", pol.at("commandRules"));
        out.put("policyRefs", pol.refs());
        if (run.isEmpty()) { out.put("run", null); out.put("cancel", false); return out; }
        Map<String, Object> r = run.get();
        PolicyService.Effective rp = policy.effective((String) r.get("projectId"),
                db.one("SELECT policy_overrides FROM task WHERE id = ?", r.get("taskId")).map(x -> (JsonNode) x.get("policyOverrides")).orElse(null));
        out.put("commandRules", rp.at("commandRules"));
        out.put("run", Map.of("id", r.get("id"), "taskId", r.get("taskId"), "attempt", r.get("attemptNo"), "controlLevel", r.get("controlLevel")));
        out.put("cancel", r.get("cancelRequestedAt") != null);
        out.put("reason", r.get("cancelReason"));
        int maxTools = rp.intAt("limits.maxToolCalls", 2000);
        out.put("toolCallsLeft", Math.max(0, maxTools - ((Number) r.get("toolCalls")).intValue()));
        return out;
    }

    /** Counts observed tool calls; requests cancellation when the per-run cap is reached. */
    @Transactional
    public void countToolCall(String sessionId) {
        activeForSession(sessionId).ifPresent(r -> {
            int calls = db.scalar(Integer.class, "UPDATE task_run SET tool_calls = tool_calls + 1 WHERE id = ? RETURNING tool_calls", r.get("id"));
            int max = policyFor(db.one("SELECT * FROM task WHERE id = ?", r.get("taskId")).orElseThrow()).intAt("limits.maxToolCalls", 2000);
            if (calls >= max) requestCancel((String) r.get("id"), "TOOL_CALL_LIMIT (" + max + ")", "policy");
        });
    }

    /** Scheduled: wall-clock limit per run. */
    @Transactional
    public int sweepLimits() {
        int n = 0;
        for (Map<String, Object> r : db.list("SELECT r.*, t.policy_overrides FROM task_run r JOIN task t ON t.id = r.task_id WHERE r.status = 'RUNNING' AND r.cancel_requested_at IS NULL")) {
            int max = policy.effective((String) r.get("projectId"), (JsonNode) r.get("policyOverrides")).intAt("limits.maxRunSeconds", 14400);
            if (((Instant) r.get("startedAt")).isBefore(Instant.now().minusSeconds(max))) {
                requestCancel((String) r.get("id"), "RUN_TIME_LIMIT (" + max + "s)", "policy");
                n++;
            }
        }
        return n;
    }

    /** After usage is recorded: a hard budget breach requests cancellation of running attempts in that scope. */
    @Transactional
    public void enforceBudget(String projectId, String taskId) {
        if (projectId == null) return;
        PolicyService.Effective pp = policy.effective(projectId, null);
        Map<String, Object> ps = budgets.status("PROJECT", projectId, pp.at("budget"));
        budgets.warnOnce(projectId, null, "PROJECT", ps);
        if ("EXCEEDED".equals(ps.get("state")) && Boolean.TRUE.equals(ps.get("hard")))
            for (var r : db.list("SELECT id FROM task_run WHERE project_id = ? AND status = 'RUNNING'", projectId))
                requestCancel((String) r.get("id"), "PROJECT_BUDGET_EXCEEDED", "policy");
        if (taskId != null) {
            var t = db.one("SELECT * FROM task WHERE id = ?", taskId);
            if (t.isEmpty()) return;
            PolicyService.Effective tp = policy.effective(projectId, (JsonNode) t.get().get("policyOverrides"));
            Map<String, Object> ts = budgets.status("TASK", taskId, tp.at("taskBudget"));
            budgets.warnOnce(projectId, taskId, "TASK", ts);
            if ("EXCEEDED".equals(ts.get("state")) && Boolean.TRUE.equals(ts.get("hard")))
                active(taskId).ifPresent(r -> requestCancel((String) r.get("id"), "TASK_BUDGET_EXCEEDED", "policy"));
        }
    }

    // ------------------------------------------------------------------ resume context (server-built, must-include fields)
    /**
     * Everything needed to continue safely, built from records (not from a model summary), so completion criteria,
     * permission limits and decisions cannot be summarised away.
     */
    public Map<String, Object> resumeContext(String taskId) {
        Map<String, Object> t = db.one("SELECT * FROM task WHERE id = ?", taskId).orElseThrow(() -> ApiException.notFound("Task", taskId));
        Auth.checkProject((String) t.get("projectId"));
        PolicyService.Effective pol = policyFor(t);
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("task", Map.of("id", t.get("id"), "key", t.get("key"), "title", t.get("title"), "type", t.get("type"), "risk", t.get("risk"),
                "status", t.get("status"), "description", String.valueOf(t.get("description"))));
        c.put("acceptanceCriteria", t.get("acceptanceCriteria"));
        List<String> req = new ArrayList<>(list(pol.at("completion." + t.get("type"))));
        if (req.isEmpty()) req.addAll(list(pol.at("completion.default")));
        if (Boolean.TRUE.equals(t.get("requiresReview")) && !req.contains("REVIEW")) req.add("REVIEW");
        c.put("completionRequirements", req);
        var checklist = db.list("SELECT title, done, evidence FROM task_checklist WHERE task_id = ? ORDER BY sort_order", taskId);
        c.put("done", checklist.stream().filter(x -> Boolean.TRUE.equals(x.get("done"))).map(x -> x.get("title")).toList());
        c.put("remaining", checklist.stream().filter(x -> !Boolean.TRUE.equals(x.get("done"))).map(x -> x.get("title")).toList());
        c.put("decisions", db.list("SELECT number, title, status, decision FROM decision_record WHERE project_id = ? AND (task_id = ? OR (task_id IS NULL AND status = 'ACCEPTED')) ORDER BY number",
                t.get("projectId"), taskId));
        List<Object> cautions = new ArrayList<>();
        if (t.get("blocker") != null) cautions.add("blocker: " + t.get("blocker"));
        for (var h : db.list("SELECT package FROM handoff WHERE task_id = ? ORDER BY created_at DESC LIMIT 3", taskId)) {
            JsonNode p = (JsonNode) h.get("package");
            p.path("failedApproaches").forEach(x -> cautions.add("failed approach: " + x.asText()));
            p.path("openIssues").forEach(x -> cautions.add("open issue: " + x.asText()));
        }
        for (var v : db.list("SELECT kind, summary FROM verification WHERE task_id = ? AND status IN ('FAILED','ERROR') ORDER BY created_at DESC LIMIT 3", taskId))
            cautions.add("failed " + v.get("kind") + ": " + v.get("summary"));
        c.put("cautions", cautions);
        c.put("changedFiles", t.get("changedFiles"));
        c.put("attempts", db.list("""
                SELECT attempt_no, status, end_reason, provider_id, model, base_commit, head_commit, branch, reported_summary, started_at, ended_at
                FROM task_run WHERE task_id = ? ORDER BY attempt_no""", taskId));
        c.put("lastVerifications", db.list("SELECT kind, status, provenance, summary, commit, created_at FROM verification WHERE task_id = ? ORDER BY created_at DESC LIMIT 5", taskId));
        c.put("budget", Map.of("project", budgets.status("PROJECT", (String) t.get("projectId"), pol.at("budget")),
                "task", budgets.status("TASK", taskId, pol.at("taskBudget"))));
        c.put("permissions", Map.of("projectScope", (Object) t.get("projectId"), "commandRules", Objects.requireNonNullElse(pol.at("commandRules"), db.mapper().createArrayNode()),
                "limits", Objects.requireNonNullElse(pol.at("limits"), db.mapper().createObjectNode()), "policyRefs", pol.refs()));
        c.put("notice", "Built from recorded facts. Completion requirements and permissions above are binding; do not drop them when summarising.");
        return c;
    }

    public Map<String, Object> budgetsStatus(String scope, String id, JsonNode budget) { return budgets.status(scope, id, budget); }

    public List<Map<String, Object>> runsForTask(String taskId) {
        return db.list("""
                SELECT r.*, a.name AS agent_name,
                  (SELECT coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens), 0) FROM token_usage u WHERE u.run_id = r.id) AS tokens,
                  (SELECT json_agg(json_build_object('currency', currency, 'amount', amt)) FROM
                     (SELECT currency, sum(cost_amount) AS amt FROM token_usage u WHERE u.run_id = r.id AND cost_amount IS NOT NULL GROUP BY currency) x) AS costs,
                  (SELECT count(*) FROM token_usage u WHERE u.run_id = r.id AND cost_status = 'UNPRICED') AS unpriced_records
                FROM task_run r LEFT JOIN agent_instance a ON a.id = r.agent_id WHERE r.task_id = ? ORDER BY r.attempt_no DESC""", taskId);
    }

    /** Executor reports git facts (observed by the local agent). */
    @Transactional
    public Map<String, Object> recordGit(In in) {
        // the executor often learns the head commit after the agent already reported completion: fall back to the
        // session's most recent attempt (git facts never move base_commit once set)
        String runId = in.has("runId") ? in.str("runId") : activeForSession(in.str("sessionId")).map(r -> (String) r.get("id"))
                .or(() -> in.has("sessionId") ? db.one("SELECT id FROM task_run WHERE session_id = ? ORDER BY started_at DESC LIMIT 1", in.str("sessionId"))
                        .map(r -> (String) r.get("id")) : java.util.Optional.empty())
                .orElse(null);
        if (runId == null) throw ApiException.bad("no attempt for this session (pass runId)");
        Map<String, Object> r = db.require("Run", "SELECT * FROM task_run WHERE id = ?", runId);
        Auth.checkProject((String) r.get("projectId"));
        for (String f : new String[]{"baseCommit", "headCommit"})
            if (in.has(f) && !in.str(f).matches("[0-9a-f]{7,64}")) throw ApiException.bad(f + " must be a hex commit id");
        db.update("""
                UPDATE task_run SET repo = coalesce(?, repo), branch = coalesce(?, branch), worktree = coalesce(?, worktree),
                  base_commit = coalesce(base_commit, ?), head_commit = coalesce(?, head_commit) WHERE id = ?""",
                in.str("repo"), in.str("branch"), in.str("worktree"), in.str("baseCommit"), in.str("headCommit"), runId);
        events.record("run.git", (String) r.get("projectId"), null, (String) r.get("sessionId"), (String) r.get("taskId"),
                Map.of("runId", runId, "baseCommit", String.valueOf(in.str("baseCommit")), "headCommit", String.valueOf(in.str("headCommit"))));
        return db.one("SELECT * FROM task_run WHERE id = ?", runId).orElseThrow();
    }
}
