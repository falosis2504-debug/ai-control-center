package dev.acc.tools;

import com.fasterxml.jackson.databind.JsonNode;
import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.In;
import dev.acc.security.Auth;
import dev.acc.service.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

/**
 * Provider-neutral agent tool surface. REST (/api/v1/tools/{name}) and the MCP server (acc mcp) both use these
 * definitions, so every provider gets identical semantics, validation and error codes.
 */
@Service
public class ToolService {
    private final Map<String, ToolDef> tools = new LinkedHashMap<>();
    private final Db db;
    private final TransactionTemplate tx;

    public ToolService(Db db, TransactionTemplate tx, ProjectService projects, AgentService agents, TaskService tasks,
                       ContextService context, ApprovalService approvals, ConflictService conflicts, UsageService usage,
                       RunService runs, VerificationService verifications, ProvenanceService provenance) {
        this.db = db;
        this.tx = tx;

        // --- identity
        add(ToolDef.of("register_agent", "Register (or re-attach) this AI agent instance. Returns agentId. Idempotent per provider+host+name.", true,
                agents::registerAgent,
                "provider:string! Provider id: claude-code | codex | gemini-cli | gravity | generic", "name:string Stable agent name",
                "model:string", "role:string e.g. backend, reviewer", "host:object {hostname, os, user}", "tools:string[]", "skills:string[]"));
        add(ToolDef.of("register_session", "Start or resume a session and map it to a project (projectId|projectKey|cwd) and optionally a task.", true,
                agents::registerSession,
                "agentId:string Agent id (or pass provider/name to auto-register)", "provider:string", "providerSessionId:string Provider's own session id",
                "projectId:string", "projectKey:string", "cwd:string Working directory; mapped to a project by repo path", "taskId:string",
                "parentSessionId:string", "pid:integer", "tmuxSession:string", "tmuxPane:string", "gitRepo:string", "gitBranch:string",
                "gitWorktree:string", "integrationLevel:string NATIVE|WRAPPER|LOG|MANUAL|PROCESS"));
        add(ToolDef.of("send_heartbeat", "Liveness signal; also renews leases held by this session. Call every ~30s while working.", false,
                agents::heartbeat, "sessionId:string!", "processAlive:boolean", "processIdentity:string", "currentStep:string", "timestamp:string ISO-8601"));
        add(ToolDef.of("close_session", "End a session. Leases held by it expire (tasks become reclaimable, not failed).", true,
                agents::close, "sessionId:string!", "reason:string CLOSED|COMPLETED|PROCESS_EXITED|...", "exitCode:integer", "timestamp:string"));
        add(ToolDef.of("report_activity", "Session activity from hooks/wrappers (status + optional execution log line).", false,
                agents::activity, "sessionId:string!", "status:string ACTIVE|IDLE|WAITING_USER", "currentStep:string", "message:string",
                "category:string", "level:string", "data:object", "taskId:string", "timestamp:string"));

        // --- context
        add(ToolDef.of("get_project_context", "Budgeted context bundle for a project or task (pinned rules + decisions + relevant shared context; rest as references). Use 'since' for deltas.", false,
                in -> {
                    String taskId = in.has("taskId") ? tasks.resolveId(in.str("taskId")) : null;
                    String projectId = taskId != null ? null : projects.resolveFrom(in).orElseThrow(() -> ApiException.bad("projectId/projectKey/cwd or taskId required"));
                    return context.bundle(projectId, taskId, in.integer("budgetChars", 12000), in.has("since") ? Instant.parse(in.str("since")) : null);
                }, "projectId:string", "projectKey:string", "cwd:string", "taskId:string", "budgetChars:integer default 12000",
                "since:string ISO-8601: only entries changed since (pinned always included)"));
        add(ToolDef.of("read_shared_context", "Read one shared context entry (full body, optional version) or search entries.", false,
                in -> in.has("contextId") ? (in.has("version") ? context.version(in.str("contextId"), in.integer("version")) : context.get(in.str("contextId")))
                        : context.list(projects.resolveFrom(in).orElse(null), in.has("taskId") ? tasks.resolveId(in.str("taskId")) : null,
                        in.str("scope"), in.str("kind"), in.str("q"), in.has("since") ? Instant.parse(in.str("since")) : null, false),
                "contextId:string", "version:integer", "projectId:string", "projectKey:string", "taskId:string", "scope:string", "kind:string",
                "q:string", "since:string"));
        add(ToolDef.of("update_shared_context", "Create or update a shared context entry (optimistic: pass baseVersion when updating). Agent-authored entries are marked untrusted for other agents.", true,
                context::upsert, "scope:string! GLOBAL|PROJECT|TASK|SESSION", "projectId:string", "projectKey:string", "taskId:string", "sessionId:string",
                "slug:string Stable key; defaults to slugified title", "kind:string GOAL|REQUIREMENT|CONVENTION|PLAN|API_SPEC|SCHEMA|INTERFACE|ERROR|SOLUTION|FEEDBACK|REQUEST|NOTE",
                "title:string!", "body:string!", "tags:string[]", "baseVersion:integer Required when the entry exists", "changeNote:string", "agentId:string"));
        add(ToolDef.of("publish_decision", "Record a decision (ADR). Agents create PROPOSED decisions unless status=ACCEPTED within their task scope.", true,
                context::publishDecision, "projectId:string", "projectKey:string", "taskId:string", "title:string!", "decision:string!", "context:string",
                "consequences:string", "status:string PROPOSED|ACCEPTED", "supersedes:string decision id", "agentId:string", "sessionId:string"));
        add(ToolDef.of("publish_artifact", "Register an output (file, commit, PR, URL, report, test result).", true,
                context::publishArtifact, "taskId:string", "projectId:string", "kind:string FILE|COMMIT|PR|URL|REPORT|TEST_RESULT", "name:string!",
                "uri:string", "sha:string", "summary:string", "agentId:string", "sessionId:string"));

        // --- tasks
        add(ToolDef.of("get_project_tasks", "List tasks of a project (filters: status csv, remaining=true).", false,
                in -> tasks.list(filters(in, projects)), "projectId:string", "projectKey:string", "cwd:string", "status:string", "remaining:boolean", "limit:integer"));
        add(ToolDef.of("list_remaining_tasks", "Open (not DONE/CANCELLED) tasks of a project with progress and blockers.", false,
                in -> { Map<String, String> f = filters(in, projects); f.put("remaining", "true"); return tasks.list(f); },
                "projectId:string", "projectKey:string", "cwd:string"));
        add(ToolDef.of("get_available_tasks", "Tasks this agent can claim now (dependencies done, no foreign lease).", false,
                in -> tasks.available(projects.resolveFrom(in).orElseThrow(() -> ApiException.bad("projectId/projectKey/cwd required")),
                        in.str("agentId"), in.integer("limit", 20)), "projectId:string", "projectKey:string", "cwd:string", "agentId:string", "limit:integer"));
        add(ToolDef.of("get_task", "Full task detail incl. checklist, dependencies, sessions, approvals, handoffs.", false,
                in -> tasks.get(in.req("taskId")), "taskId:string! id or key (e.g. ACC-12)"));
        add(ToolDef.of("create_task", "Create a task. Possible duplicates are reported as warnings + conflict.", true,
                tasks::create, "projectId:string", "projectKey:string", "title:string!", "description:string", "type:string", "priority:string P0..P3",
                "status:string BACKLOG|READY", "checklist:string[] Evidence-based progress items", "dependsOn:string[] task ids/keys",
                "acceptanceCriteria:string", "expectedOutput:string", "requiresReview:boolean", "plannedFiles:string[]", "assigneeType:string NONE|AGENT|HUMAN",
                "assigneeId:string", "milestoneId:string", "sessionId:string"));
        add(ToolDef.of("claim_task", "Claim a task -> new execution attempt + fencing leaseToken. Policy preflight: concurrency, attempt limit, model for task risk, budget reservation. Returns resumeContext for retries/resumes.", true,
                tasks::claim, "taskId:string!", "agentId:string!", "sessionId:string", "ttlSeconds:integer", "model:string model that will do the work"));
        add(ToolDef.of("start_task", "Move a claimed task to RUNNING.", true, tasks::start, "taskId:string!", "leaseToken:string!", "sessionId:string"));
        add(ToolDef.of("update_task_progress", "Mark checklist items done (by id or exact title) with evidence, add items, report step/next action/changed files.", true,
                tasks::progress, "taskId:string!", "leaseToken:string!", "checklistDone:string[]", "evidence:string", "addChecklist:string[]",
                "reportedProgress:integer 0-100, shown as self-reported", "currentStep:string", "nextAction:string", "changedFiles:string[]", "note:string",
                "agentId:string", "sessionId:string"));
        add(ToolDef.of("report_blocker", "Report a blocker. kind=INPUT -> WAITING_INPUT, otherwise BLOCKED.", true,
                tasks::reportBlocker, "taskId:string!", "leaseToken:string!", "reason:string!", "kind:string DEPENDENCY|EXTERNAL|INPUT|TECHNICAL"));
        add(ToolDef.of("complete_task", "Report completion. Checklist must be done; the task goes to VERIFYING until required checks are verified (OBSERVED), then REVIEW (human) or DONE.", true,
                tasks::complete, "taskId:string!", "leaseToken:string!", "summary:string", "testResult:object self-reported (kept as REPORTED)", "changedFiles:string[]", "headCommit:string"));
        add(ToolDef.of("fail_task", "Mark a task FAILED with a reason (releases the lease).", true, tasks::fail, "taskId:string!", "leaseToken:string!", "reason:string!"));
        add(ToolDef.of("release_task", "Give a task back (READY, unassigned) without failing it.", true, tasks::release, "taskId:string!", "leaseToken:string!", "reason:string"));

        // --- human in the loop
        add(ToolDef.of("request_human_approval", "Ask a human for approval/decision/input/credential. The task waits; only a human can resolve.", true,
                approvals::request, "taskId:string", "projectId:string", "kind:string APPROVAL|DECISION|INPUT|API_KEY|PERMISSION|REQUIREMENT|CODE_REVIEW|DEPLOY|PAUSE_RESUME",
                "title:string!", "detail:string", "options:string[]", "agentId:string", "sessionId:string"));
        add(ToolDef.of("get_approval", "Poll an approval request (status PENDING|APPROVED|REJECTED|CANCELLED, resolution, option).", false,
                in -> approvals.get(in.req("approvalId")), "approvalId:string!"));

        // --- handoff
        add(ToolDef.of("create_handoff", "Create a structured handoff package and release the task for another agent.", true,
                context::createHandoff, "taskId:string!", "leaseToken:string!", "toAgentId:string", "goal:string", "completed:string[]", "remaining:string[]",
                "decisions:string[]", "changedFiles:string[]", "gitRef:string commit/branch", "testResults:object", "failedApproaches:string[]",
                "openIssues:string[]", "nextSteps:string[]", "references:string[]", "requiredSkills:string[]", "agentId:string", "sessionId:string"));
        add(ToolDef.of("accept_handoff", "Accept a handoff: returns the package and a new lease on the task.", true,
                context::acceptHandoff, "handoffId:string!", "agentId:string!", "sessionId:string"));

        // --- conflicts / files
        add(ToolDef.of("reserve_files", "Cooperative file reservation (all-or-nothing). Fails with RESERVATION_CONFLICT if another agent holds an overlapping path.", true,
                in -> conflicts.reserve(projectOf(in, projects, tasks), in), "projectId:string", "projectKey:string", "taskId:string", "agentId:string!",
                "sessionId:string", "paths:string[]! repo-relative paths or globs", "ttlSeconds:integer default 3600"));
        add(ToolDef.of("release_files", "Release reservations (by ids, paths, or all held by agent in project).", true,
                in -> conflicts.release(projectOf(in, projects, tasks), in), "projectId:string", "projectKey:string", "agentId:string!",
                "reservationIds:string[]", "paths:string[]", "sessionId:string"));
        add(ToolDef.of("check_files", "Read-only check whether paths are reserved or recently edited by another active session.", false,
                in -> conflicts.check(projectOf(in, projects, tasks), in.str("agentId"), in.strings("paths")),
                "projectId:string", "projectKey:string", "cwd:string", "agentId:string", "paths:string[]!"));
        add(ToolDef.of("record_file_activity", "Observed file edit (from hooks). Detects overlap/reservation violations.", false,
                in -> {
                    var s = agents.requireSession(in.req("sessionId"));
                    String pid = (String) s.get("projectId");
                    List<Object> results = new ArrayList<>();
                    for (String p : in.strings("paths")) results.add(conflicts.touch(pid, (String) s.get("id"), (String) s.get("agentId"), p));
                    return Map.of("results", results);
                }, "sessionId:string!", "paths:string[]!"));

        // --- skills / usage
        add(ToolDef.of("record_skill_execution", "Record that a skill was loaded/applied, why, and the result.", false,
                usage::recordSkill, "skillName:string!", "sessionId:string", "taskId:string", "projectId:string", "phase:string", "reason:string",
                "status:string LOADED|SUCCEEDED|FAILED", "result:string", "provenance:string OBSERVED|REPORTED", "agentId:string"));
        addPhase2(tasks, runs, verifications, provenance);
        add(ToolDef.of("report_token_usage", "Report token usage (deduplicated by sourceRef). Attributed to the session's running attempt. Cost: reported amount, else versioned price book, else UNPRICED (null, never 0).", false,
                usage::recordTokens, "sessionId:string", "records:object[] [{model,inputTokens,outputTokens,cacheReadTokens,cacheWriteTokens,sourceRef,provenance}]",
                "model:string", "inputTokens:integer", "outputTokens:integer", "cacheReadTokens:integer", "cacheWriteTokens:integer", "sourceRef:string",
                "provenance:string", "costAmount:string provider-reported amount", "currency:string", "usageKind:string AI|COMPUTE", "taskId:string", "recordedAt:string"));
    }

    private void add(ToolDef d) { tools.put(d.name(), d); }

    private void addPhase2(TaskService tasks, RunService runs, VerificationService verifications, ProvenanceService provenance) {
        // --- execution control (polled by wrappers / hooks; the executor enforces, the server records)
        add(ToolDef.of("get_run_control", "Control signal for the session's running attempt: cancel requested?, reason, tool calls left, command rules (policy).", false,
                in -> runs.control(in.req("sessionId")), "sessionId:string!"));
        add(ToolDef.of("acknowledge_control", "Executor confirms it stopped after a cancel request (wrapper killed the process / hook stopped the agent).", true,
                in -> {
                    String runId = in.has("runId") ? in.str("runId") : runs.activeForSession(in.req("sessionId")).map(r -> (String) r.get("id"))
                            .orElseThrow(() -> ApiException.conflict("NO_ACTIVE_RUN", "no running attempt for this session"));
                    runs.acknowledgeCancel(runId, in.str("source", "executor"));
                    return Map.of("runId", runId, "acknowledged", true);
                }, "sessionId:string", "runId:string", "source:string WRAPPER|CLAUDE_HOOK|..."));
        add(ToolDef.of("get_resume_context", "Server-built resume context for a task: goal, completion requirements, done/remaining, decisions, cautions, attempts, last verifications, budget, permissions.", false,
                in -> runs.resumeContext(tasks.resolveId(in.req("taskId"))), "taskId:string!"));
        add(ToolDef.of("record_git", "Record repository facts for the running attempt (base commit at start, head commit after changes).", true,
                runs::recordGit, "sessionId:string", "runId:string", "repo:string", "branch:string", "worktree:string", "baseCommit:string", "headCommit:string"));
        // --- verification
        add(ToolDef.of("record_verification", "Record a check result. OBSERVED only from an executing tool (acc verify / CI); agent claims are REPORTED. REVIEW verdicts require a human reviewer.", true,
                verifications::record, "taskId:string!", "kind:string! TEST|BUILD|LINT|SECURITY_SCAN|ARTIFACT|REVIEW", "status:string! PASSED|FAILED|ERROR|SKIPPED",
                "provenance:string OBSERVED|REPORTED", "source:string acc-verify|ci|agent", "command:string", "exitCode:integer", "durationMs:integer",
                "commit:string", "summary:string", "evidence:object", "sourceRef:string dedup key", "runId:string", "sessionId:string"));
        // --- provenance / supply chain
        add(ToolDef.of("record_dependencies", "Record dependency changes (from acc deps: manifest diff vs base commit; license from installed metadata when available).", true,
                provenance::recordDependencies, "taskId:string!", "changes:object[]! [{ecosystem,name,oldVersion,newVersion,change,license,licenseSource,manifest}]",
                "baseCommit:string", "provenance:string OBSERVED|REPORTED", "runId:string", "sessionId:string"));
        add(ToolDef.of("record_source", "Record a reference used for the work. Agents can only state AI_STATEMENT or UNVERIFIABLE; VERIFIED needs a human.", true,
                provenance::recordSource, "taskId:string!", "kind:string REQUIREMENT|OFFICIAL_DOC|REPOSITORY|ISSUE|STANDARD|EXTERNAL_CODE|OTHER", "ref:string!",
                "note:string", "verification:string VERIFIED|AI_STATEMENT|UNVERIFIABLE", "license:string", "runId:string"));
        add(ToolDef.of("report_extensions", "Inventory of skills / plugins / MCP servers / hooks on a workstation (content hash, version, permissions). Changed hashes reset trust to UNREVIEWED.", true,
                provenance::reportExtensions, "items:object[]! [{kind,name,providerScope,version,contentHash,location,source,permissions,description}]", "sessionId:string"));
    }

    static Map<String, String> filters(In in, ProjectService projects) {
        Map<String, String> f = new HashMap<>();
        projects.resolveFrom(in).ifPresent(p -> f.put("projectId", p));
        if (in.has("status")) f.put("status", in.str("status"));
        if (in.bool("remaining", false)) f.put("remaining", "true");
        if (in.has("limit")) f.put("limit", in.str("limit"));
        if (!f.containsKey("projectId")) throw ApiException.bad("projectId/projectKey/cwd required");
        return f;
    }

    static String projectOf(In in, ProjectService projects, TaskService tasks) {
        return projects.resolveFrom(in).orElseGet(() -> {
            if (!in.has("taskId")) throw ApiException.bad("projectId/projectKey/cwd or taskId required");
            return (String) tasks.get(in.str("taskId")).get("projectId");
        });
    }

    public Collection<ToolDef> list() { return tools.values(); }

    public boolean exists(String name) { return tools.containsKey(name); }

    /** Executes a tool in one transaction; replays the stored response for a repeated idempotencyKey. */
    public record Result(Object body, boolean replayed) {}

    public Result call(String name, JsonNode input) {
        ToolDef def = tools.get(name);
        if (def == null) throw new ApiException(org.springframework.http.HttpStatus.NOT_FOUND, "UNKNOWN_TOOL", "Unknown tool: " + name);
        In in = In.of(input);
        String key = def.mutating() ? in.str("idempotencyKey") : null;
        String principal = Auth.current().id();
        if (key != null) {
            var prev = db.one("SELECT response FROM idempotency_record WHERE principal_id = ? AND idem_key = ?", principal, key);
            if (prev.isPresent()) return new Result(prev.get().get("response"), true);
        }
        return new Result(tx.execute(st -> {
            Object result = def.handler().apply(in);
            if (key != null)
                db.update("INSERT INTO idempotency_record(idem_key, principal_id, tool, response) VALUES (?,?,?,?::jsonb) ON CONFLICT DO NOTHING",
                        key, principal, name, db.json(result));
            return result;
        }), false);
    }
}
