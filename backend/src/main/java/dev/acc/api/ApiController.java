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

    public ApiController(Db db, ProjectService projects, AgentService agents, TaskService tasks, ContextService context,
                         ApprovalService approvals, ConflictService conflicts, UsageService usage, OverviewService overview,
                         IngestService ingest, ToolService tools, TokenService tokens, SettingsService settings, EventBus bus) {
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
        return tasks.transition(id, in.req("status"), in.str("reason"), in.str("leaseToken"));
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
                           @RequestParam(defaultValue = "false") boolean active, @RequestParam(defaultValue = "300") int limit) {
        return agents.listSessions(projectId == null ? null : projects.resolveId(projectId), agentId, active, Math.min(limit, 1000));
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
        db.update("INSERT INTO audit_log(principal_id, action, target_type, target_id, detail) VALUES (?, 'setting.update', 'setting', ?, ?::jsonb)",
                Auth.current().id(), key, db.json(Map.of("value", v)));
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
        db.update("INSERT INTO audit_log(principal_id, action, target_type, target_id, detail) VALUES (?, 'token.issue', 'token', ?, ?::jsonb)",
                Auth.current().id(), t.get("tokenId"), db.json(Map.of("name", in.str("name"), "role", in.str("role", "AGENT"))));
        return t;
    }

    @DeleteMapping("/tokens/{id}")
    public Object revoke(@PathVariable String id) {
        Auth.requireOperator();
        tokens.revoke(id);
        db.update("INSERT INTO audit_log(principal_id, action, target_type, target_id) VALUES (?, 'token.revoke', 'token', ?)", Auth.current().id(), id);
        return Map.of("revoked", id);
    }

    @GetMapping("/audit")
    public Object audit() {
        Auth.requireOperator();
        return db.list("SELECT * FROM audit_log ORDER BY id DESC LIMIT 300");
    }

    @GetMapping("/humans")
    public Object humans() { return db.list("SELECT id, name, role FROM principal WHERE kind = 'HUMAN' ORDER BY name"); }

}
