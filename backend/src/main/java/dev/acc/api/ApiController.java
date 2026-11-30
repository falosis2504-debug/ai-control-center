package dev.acc.api;

import com.fasterxml.jackson.databind.JsonNode;
import dev.acc.common.Db;
import dev.acc.common.In;
import dev.acc.event.EventBus;
import dev.acc.security.Auth;
import dev.acc.security.TokenService;
import dev.acc.service.*;
import dev.acc.tools.ToolDef;
import dev.acc.tools.ToolService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class ApiController {
    private final Db db;
    private final ProjectService projects;
    private final AgentService agents;
    private final TaskService tasks;
    private final ContextService context;
    private final ApprovalService approvals;
    private final ConflictService conflicts;
    private final UsageService usage;
    private final OverviewService overview;
    private final IngestService ingest;
    private final ToolService tools;
    private final TokenService tokens;
    private final SettingsService settings;
    private final EventBus bus;
    private final RunService runs;
    private final VerificationService verifications;
    private final PolicyService policies;
    private final PriceService prices;
    private final ProvenanceService provenance;
    private final SavedViewService views;
    private final AuditService audit;

    public ApiController(Db db, ProjectService projects, AgentService agents, TaskService tasks, ContextService context,
                         ApprovalService approvals, ConflictService conflicts, UsageService usage, OverviewService overview,
                         IngestService ingest, ToolService tools, TokenService tokens, SettingsService settings, EventBus bus,
                         RunService runs, VerificationService verifications, PolicyService policies, PriceService prices,
                         ProvenanceService provenance, SavedViewService views, AuditService audit) {
        this.runs = runs; this.verifications = verifications; this.policies = policies; this.prices = prices;
        this.provenance = provenance; this.views = views; this.audit = audit;
        this.db = db; this.projects = projects; this.agents = agents; this.tasks = tasks; this.context = context;
        this.approvals = approvals; this.conflicts = conflicts; this.usage = usage; this.overview = overview;
        this.ingest = ingest; this.tools = tools; this.tokens = tokens; this.settings = settings; this.bus = bus;
    }

    // ------------------------------------------------------------------ meta
    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "UP", "time", Instant.now(), "dbOk", db.scalar(Integer.class, "SELECT 1") == 1);
    }

    @GetMapping("/me")
    public Object me() { return Auth.current(); }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() { return bus.subscribe(Auth.current().projects()); }

    @GetMapping("/overview")
    public Object overview() { return overview.overview(); }

    @GetMapping("/search")
    public Object search(@RequestParam String q) { return q.isBlank() ? List.of() : overview.search(q.trim()); }

    @GetMapping("/events")
    public Object events(@RequestParam(required = false) Long after, @RequestParam(required = false) Long before,
                         @RequestParam(required = false) String projectId, @RequestParam(required = false) String taskId,
                         @RequestParam(required = false) String sessionId, @RequestParam(required = false) String type,
                         @RequestParam(defaultValue = "200") int limit) {
        return overview.events(after, before, projectId == null ? null : projects.resolveId(projectId), taskId, sessionId, type, Math.min(limit, 1000));
    }

    /** Standard event ingestion (adapters/hooks/collectors). */
    @PostMapping("/events")
    public Object ingest(@RequestBody JsonNode body) { Auth.requireWrite(); return ingest.ingest(body); }

    // ------------------------------------------------------------------ tools (agent API, mirrored by MCP)
    @GetMapping("/tools")
    public Object toolList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (ToolDef d : tools.list())
            out.add(Map.of("name", d.name(), "description", d.description(), "inputSchema", d.inputSchema(), "mutating", d.mutating()));
        return out;
    }

    @PostMapping("/tools/{name}")
    public ResponseEntity<Object> tool(@PathVariable String name, @RequestBody(required = false) JsonNode body) {
        ToolService.Result r = tools.call(name, body);
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).body(r.body());
    }

    // ------------------------------------------------------------------ projects
    @GetMapping("/projects")
    public Object projects() { return projects.list(); }

    @PostMapping("/projects")
    public Object createProject(@RequestBody JsonNode b) { return projects.create(In.of(b)); }

    @GetMapping("/projects/{id}")
    public Object project(@PathVariable String id) { return projects.get(id); }

    @PatchMapping("/projects/{id}")
    public Object updateProject(@PathVariable String id, @RequestBody JsonNode b) { return projects.update(id, In.of(b)); }

    @PostMapping("/projects/{id}/milestones")
    public Object milestone(@PathVariable String id, @RequestBody JsonNode b) { return projects.addMilestone(id, In.of(b)); }

    @GetMapping("/projects/{id}/members")
    public Object members(@PathVariable String id) { return projects.members(id); }

    @PostMapping("/projects/{id}/members")
    public Object addMember(@PathVariable String id, @RequestBody JsonNode b) {
        In in = In.of(b);
        Object r = projects.setMember(id, in.req("principalId"), in.str("role"), true);
        tokens.invalidateCache();
        return r;
    }

    @DeleteMapping("/projects/{id}/members/{principalId}")
    public Object removeMember(@PathVariable String id, @PathVariable String principalId) {
        Object r = projects.setMember(id, principalId, null, false);
        tokens.invalidateCache();
        return r;
    }

    @GetMapping("/projects/{id}/context-bundle")
    public Object bundle(@PathVariable String id, @RequestParam(required = false) String taskId,
                         @RequestParam(defaultValue = "12000") int budgetChars, @RequestParam(required = false) String since) {
        return context.bundle(projects.resolveId(id), taskId == null ? null : tasks.resolveId(taskId), budgetChars,
                since == null ? null : Instant.parse(since));
    }

    // ------------------------------------------------------------------ tasks
    @GetMapping("/tasks")
    public Object tasks(@RequestParam Map<String, String> f) { return tasks.list(f); }

    @PostMapping("/tasks")
    public Object createTask(@RequestBody JsonNode b) { return tasks.create(In.of(b)); }

    @GetMapping("/tasks/graph")
    public Object graph(@RequestParam(required = false) String projectId) {
        return tasks.dependencyGraph(projectId == null ? null : projects.resolveId(projectId));
    }

    @GetMapping("/tasks/{id}")
    public Object task(@PathVariable String id) { return tasks.get(id); }

    @PatchMapping("/tasks/{id}")
    public Object updateTask(@PathVariable String id, @RequestBody JsonNode b) { return tasks.update(id, In.of(b)); }

    @PostMapping("/tasks/{id}/transition")
    public Object transition(@PathVariable String id, @RequestBody JsonNode b) {
        In in = In.of(b);
        return tasks.transition(id, in.req("status"), in.str("reason"), in.str("leaseToken"), in.bool("force", false));
    }

    // ------------------------------------------------------------------ attempts & controls (only what the system can carry out)
    @PostMapping("/tasks/{id}/cancel")
    public Object cancelTask(@PathVariable String id, @RequestBody(required = false) JsonNode b) { return tasks.cancel(id, In.of(b).str("reason", "cancelled")); }

    @PostMapping("/tasks/{id}/stop")
    public Object stopTask(@PathVariable String id, @RequestBody(required = false) JsonNode b) { return tasks.stop(id, In.of(b).str("reason", "stopped")); }

    @PostMapping("/tasks/{id}/resume")
    public Object resumeTask(@PathVariable String id, @RequestBody(required = false) JsonNode b) { return tasks.resume(id, In.of(b).str("note")); }

    @PostMapping("/tasks/{id}/retry")
    public Object retryTask(@PathVariable String id, @RequestBody(required = false) JsonNode b) { return tasks.retry(id, In.of(b).str("note")); }

    @GetMapping("/tasks/{id}/resume-context")
    public Object resumeContext(@PathVariable String id) { return runs.resumeContext(tasks.resolveId(id)); }

    @GetMapping("/tasks/{id}/provenance")
    public Object taskProvenance(@PathVariable String id) {
        String tid = tasks.resolveId(id);
        tasks.get(tid);   // visibility check
        return provenance.forTask(tid);
    }

    @PostMapping("/verifications")
    public Object verify(@RequestBody JsonNode b) { return verifications.record(In.of(b)); }

    @GetMapping("/verifications/recent")
    public Object recentVerifications(@RequestParam(defaultValue = "20") int limit) { return verifications.recent(Math.min(limit, 200)); }

    // ------------------------------------------------------------------ policy / prices / budgets
    @GetMapping("/policies")
    public Object policyVersions(@RequestParam(required = false) String projectId) {
        return policies.versions(projectId == null ? null : projects.resolveId(projectId));
    }

    @GetMapping("/policies/effective")
    public Object effectivePolicy(@RequestParam(required = false) String projectId) {
        String pid = projectId == null ? null : projects.resolveId(projectId);
        if (pid != null) Auth.checkProject(pid);
        var e = policies.effective(pid, null);
        return Map.of("refs", e.refs(), "body", e.body());
    }

    @PostMapping("/policies")
    public Object publishPolicy(@RequestBody JsonNode b) {
        In in = In.of(b);
        return policies.publish(in.str("scope", "PROJECT"), in.has("projectId") ? projects.resolveId(in.str("projectId")) : null, in.json("body"), in.str("note"));
    }

    @GetMapping("/prices")
    public Object priceBook() { return prices.list(); }

    @PostMapping("/prices")
    public Object addPrice(@RequestBody JsonNode b) { return prices.add(In.of(b)); }

    @PostMapping("/usage/settlements")
    public Object settle(@RequestBody JsonNode b) { return usage.settle(In.of(b)); }

    @GetMapping("/projects/{id}/budget")
    public Object projectBudget(@PathVariable String id) {
        String pid = projects.resolveId(id);
        Auth.checkProject(pid);
        return runs.budgetsStatus("PROJECT", pid, policies.effective(pid, null).at("budget"));
    }

    // ------------------------------------------------------------------ supply chain
    @PostMapping("/extensions/{id}/trust")
    public Object trust(@PathVariable String id, @RequestBody JsonNode b) { return provenance.setTrust(id, In.of(b).req("status")); }

    @GetMapping("/extensions/{id}/history")
    public Object extensionHistory(@PathVariable String id) { return provenance.extensionHistory(id); }

    // ------------------------------------------------------------------ saved views / explicit availability
    @GetMapping("/views")
    public Object myViews(@RequestParam(required = false) String route) { return views.mine(route); }

    @PostMapping("/views")
    public Object saveView(@RequestBody JsonNode b) { return views.save(In.of(b)); }

    @DeleteMapping("/views/{id}")
    public Object deleteView(@PathVariable String id) { views.delete(id); return Map.of("deleted", id); }

    /** Availability is set by the person themselves; nothing is inferred from behaviour. */
    @PutMapping("/me/status")
    public Object setMyStatus(@RequestBody JsonNode b) {
        String st = In.of(b).oneOf("status", null, "UNSET", "AVAILABLE", "BUSY", "AWAY");
        if (st == null) throw new IllegalArgumentException("status required");
        db.update("UPDATE principal SET status = ?, status_updated_at = now() WHERE id = ?", st, Auth.current().id());
        return Map.of("status", st);
    }

    @PostMapping("/tasks/{id}/reassign")
    public Object reassign(@PathVariable String id, @RequestBody JsonNode b) { return tasks.reassign(id, In.of(b)); }

    @PostMapping("/tasks/{id}/checklist")
    public Object addChecklist(@PathVariable String id, @RequestBody JsonNode b) { return tasks.addChecklist(id, In.of(b)); }

    @PatchMapping("/checklist/{itemId}")
    public Object checklist(@PathVariable String itemId, @RequestBody JsonNode b) {
        In in = In.of(b);
        return tasks.setChecklistItem(itemId, in.bool("done", true), in.str("evidence"));
    }

    @PostMapping("/tasks/{id}/dependencies")
    public Object addDep(@PathVariable String id, @RequestBody JsonNode b) { return tasks.setDependency(id, In.of(b).req("dependsOn"), true); }

    @DeleteMapping("/tasks/{id}/dependencies/{dep}")
    public Object delDep(@PathVariable String id, @PathVariable String dep) { return tasks.setDependency(id, dep, false); }

    // ------------------------------------------------------------------ agents & sessions
    @GetMapping("/providers")
    public Object providers() {
        return db.list("""
                SELECT pr.*, (SELECT count(*) FROM agent_instance a WHERE a.provider_id = pr.id) AS agents,
                  (SELECT count(*) FROM agent_session s WHERE s.provider_id = pr.id AND s.status <> 'ENDED') AS active_sessions
                FROM ai_provider pr ORDER BY pr.integration_level, pr.id""");
    }

    @PutMapping("/providers/{id}")
    public Object upsertProvider(@PathVariable String id, @RequestBody JsonNode b) {
        Auth.requireOperator();
        In in = In.of(b);
        db.update("""
                INSERT INTO ai_provider(id, name, vendor, integration_level, capabilities, verified, verification_note)
                VALUES (?,?,?,?,?::jsonb,?,?) ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, vendor = EXCLUDED.vendor,
                  integration_level = EXCLUDED.integration_level, capabilities = EXCLUDED.capabilities, verified = EXCLUDED.verified,
                  verification_note = EXCLUDED.verification_note, updated_at = now()""",
                id, in.req("name"), in.str("vendor"), in.oneOf("integrationLevel", "MANUAL", "NATIVE", "WRAPPER", "LOG", "MANUAL", "UNSUPPORTED"),
                db.json(in.json("capabilities") == null ? Map.of() : in.json("capabilities")), in.bool("verified", false), in.str("verificationNote"));
        return db.one("SELECT * FROM ai_provider WHERE id = ?", id).orElseThrow();
    }

    @GetMapping("/agents")
    public Object agents() { return agents.listAgents(); }

    @GetMapping("/sessions")
    public Object sessions(@RequestParam(required = false) String projectId, @RequestParam(required = false) String agentId,
                           @RequestParam(defaultValue = "false") boolean active, @RequestParam(defaultValue = "300") int limit,
                           @RequestParam(defaultValue = "0") int offset) {
        return agents.listSessions(projectId == null ? null : projects.resolveId(projectId), agentId, active, Math.clamp(limit, 1, 1000), Math.max(offset, 0));
    }

    @PostMapping("/sessions/{id}/stop")
    public Object stopProcess(@PathVariable String id, @RequestBody JsonNode body) {
        return agents.requestProcessStop(id, In.of(body).req("processIdentity"));
    }

    @GetMapping("/sessions/{id}")
    public Object session(@PathVariable String id) { return agents.getSession(id); }

    // ------------------------------------------------------------------ shared workspace
    @GetMapping("/contexts")
    public Object contexts(@RequestParam(required = false) String projectId, @RequestParam(required = false) String taskId,
                           @RequestParam(required = false) String scope, @RequestParam(required = false) String kind,
                           @RequestParam(required = false) String q) {
        return context.list(projectId == null ? null : projects.resolveId(projectId), taskId == null ? null : tasks.resolveId(taskId),
                scope, kind, q, null, false);
    }

    @GetMapping("/contexts/{id}")
    public Object contextItem(@PathVariable String id) { return context.get(id); }

    @GetMapping("/contexts/{id}/versions/{v}")
    public Object contextVersion(@PathVariable String id, @PathVariable int v) { return context.version(id, v); }

    @PostMapping("/contexts")
    public Object upsertContext(@RequestBody JsonNode b) { return context.upsert(In.of(b)); }

    @GetMapping("/decisions")
    public Object decisions(@RequestParam(required = false) String projectId) {
        return context.decisions(projectId == null ? null : projects.resolveId(projectId));
    }

    @PostMapping("/decisions")
    public Object decision(@RequestBody JsonNode b) { return context.publishDecision(In.of(b)); }

    @PostMapping("/decisions/{id}/status")
    public Object decisionStatus(@PathVariable String id, @RequestBody JsonNode b) {
        return context.setDecisionStatus(id, In.of(b).oneOf("status", null, "PROPOSED", "ACCEPTED", "REJECTED", "SUPERSEDED"));
    }

    @GetMapping("/handoffs")
    public Object handoffs(@RequestParam(required = false) String projectId, @RequestParam(required = false) String status) {
        return context.handoffs(projectId == null ? null : projects.resolveId(projectId), status);
    }

    @GetMapping("/handoffs/{id}")
    public Object handoff(@PathVariable String id) { return context.getHandoff(id); }

    @GetMapping("/artifacts")
    public Object artifacts(@RequestParam(required = false) String projectId) {
        return context.artifacts(projectId == null ? null : projects.resolveId(projectId));
    }

    // ------------------------------------------------------------------ human in the loop
    @GetMapping("/approvals")
    public Object approvals(@RequestParam(required = false) String status, @RequestParam(required = false) String projectId) {
        return approvals.list(status, projectId == null ? null : projects.resolveId(projectId));
    }

    @GetMapping("/approvals/{id}")
    public Object approval(@PathVariable String id) { return approvals.get(id); }

    @PostMapping("/approvals/{id}/resolve")
    public Object resolve(@PathVariable String id, @RequestBody JsonNode b) { return approvals.resolve(id, In.of(b)); }

    @PostMapping("/approvals/{id}/cancel")
    public Object cancel(@PathVariable String id) { return approvals.cancel(id); }

    @GetMapping("/my-actions")
    public Object myActions() {
        var me = Auth.current();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("approvals", approvals.list("PENDING", null));
        out.put("myTasks", tasks.list(Map.of("assigneeType", "HUMAN", "assigneeId", me.id(), "remaining", "true")));
        out.put("humanTasks", tasks.list(Map.of("assigneeType", "HUMAN", "remaining", "true")));
        out.put("review", tasks.list(Map.of("status", "REVIEW")));
        out.put("verifying", tasks.list(Map.of("status", "VERIFYING")));
        out.put("blocked", tasks.list(Map.of("status", "BLOCKED,FAILED,WAITING_INPUT")));
        out.put("orphaned", tasks.list(Map.of("status", "ASSIGNED,RUNNING")).stream().filter(t -> Boolean.TRUE.equals(t.get("orphaned"))).toList());
        out.put("conflicts", conflicts.list(null, "OPEN"));
        return out;
    }

    // ------------------------------------------------------------------ conflicts & files
    @GetMapping("/conflicts")
    public Object conflicts(@RequestParam(required = false) String projectId, @RequestParam(required = false) String status) {
        return conflicts.list(projectId == null ? null : projects.resolveId(projectId), status);
    }

    @PostMapping("/conflicts/{id}/resolve")
    public Object resolveConflict(@PathVariable String id, @RequestBody(required = false) JsonNode b) {
        return conflicts.resolve(id, In.of(b).oneOf("status", "RESOLVED", "RESOLVED", "IGNORED"));
    }

    @GetMapping("/reservations")
    public Object reservations(@RequestParam(required = false) String projectId) {
        return conflicts.activeReservations(projectId == null ? null : projects.resolveId(projectId));
    }

    // ------------------------------------------------------------------ observability
    @GetMapping("/logs")
    public Object logs(@RequestParam(required = false) String sessionId, @RequestParam(required = false) String level,
                       @RequestParam(defaultValue = "300") int limit) {
        return db.list("""
                SELECT l.*, s.provider_id, a.name AS agent_name, p.key AS project_key FROM execution_log l
                LEFT JOIN agent_session s ON s.id = l.session_id LEFT JOIN agent_instance a ON a.id = s.agent_id
                LEFT JOIN project p ON p.id = s.project_id
                WHERE (?::text IS NULL OR l.session_id = ?) AND (?::text IS NULL OR l.level = ?) AND """ + Auth.scope("s.project_id") + """
                ORDER BY l.id DESC LIMIT ?""",
                sessionId, sessionId, level, level, Math.min(limit, 2000));
    }

    @GetMapping("/usage")
    public Object usage(@RequestParam(required = false) String projectId, @RequestParam(defaultValue = "30") int days) {
        return usage.summary(projectId == null ? null : projects.resolveId(projectId), days);
    }

    @GetMapping("/skills")
    public Object skills() { return usage.skills(); }

    @PostMapping("/skills")
    public Object registerSkill(@RequestBody JsonNode b) { return usage.registerSkill(In.of(b)); }

    @GetMapping("/skill-executions")
    public Object skillExecutions(@RequestParam(required = false) String projectId) {
        return usage.skillExecutions(projectId == null ? null : projects.resolveId(projectId));
    }

    // ------------------------------------------------------------------ admin
    @GetMapping("/settings")
    public Object settings() { return settings.all(); }

    @PutMapping("/settings/{key}")
    public Object setting(@PathVariable String key, @RequestBody JsonNode b) {
        Auth.requireOperator();
        String v = In.of(b).req("value");
        settings.put(key, v);
        audit.record("setting.update", "setting", key, null, null, Map.of("value", v));
        return settings.all();
    }

    @GetMapping("/tokens")
    public Object tokens() { Auth.requireOperator(); return tokens.list(); }

    @PostMapping("/tokens")
    public Object issue(@RequestBody JsonNode b) {
        Auth.requireOperator();
        In in = In.of(b);
        String scope = in.has("projectId") ? projects.resolveId(in.str("projectId")) : null;
        Map<String, Object> t = tokens.issue(in.str("kind", "AGENT"), in.req("name"), in.str("role", "AGENT"), scope, in.str("label"));
        audit.record("token.issue", "token", (String) t.get("tokenId"), scope, null, Map.of("name", in.str("name"), "role", in.str("role", "AGENT")));
        return t;
    }

    @DeleteMapping("/tokens/{id}")
    public Object revoke(@PathVariable String id) {
        Auth.requireOperator();
        tokens.revoke(id);
        audit.record("token.revoke", "token", id, null, null, Map.of());
        return Map.of("revoked", id);
    }

    @GetMapping("/audit")
    public Object audit(@RequestParam(required = false) String projectId, @RequestParam(required = false) String taskId) {
        Auth.requireOperator();
        return db.list("""
                SELECT a.*, p.name AS principal_name, t.key AS task_key FROM audit_log a LEFT JOIN principal p ON p.id = a.principal_id
                LEFT JOIN task t ON t.id = a.task_id
                WHERE (?::text IS NULL OR a.project_id = ?) AND (?::text IS NULL OR a.task_id = ?) ORDER BY a.id DESC LIMIT 500""",
                projectId == null ? null : projects.resolveId(projectId), projectId == null ? null : projects.resolveId(projectId),
                taskId == null ? null : tasks.resolveId(taskId), taskId == null ? null : tasks.resolveId(taskId));
    }

    @GetMapping("/humans")
    public Object humans() {
        // explicit, user-set availability + assigned/review load (no inferred activity)
        return db.list("""
                SELECT p.id, p.name, p.role, p.status, p.status_updated_at,
                  (SELECT count(*) FROM task t WHERE t.assignee_type = 'HUMAN' AND t.assignee_id = p.id AND t.status NOT IN ('DONE','CANCELLED') AND """
                + Auth.scope("t.project_id") + """
                ) AS assigned_open,
                  (SELECT count(*) FROM task t WHERE t.reviewer_id = p.id AND t.status = 'REVIEW' AND """ + Auth.scope("t.project_id") + """
                ) AS review_queue
                FROM principal p WHERE p.kind = 'HUMAN' ORDER BY p.name""");
    }

}
