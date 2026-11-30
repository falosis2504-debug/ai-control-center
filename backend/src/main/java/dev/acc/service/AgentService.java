package dev.acc.service;

import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.common.SecretMasker;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Agent instances, hosts and sessions. Separates provider (what) / agent instance (who) / session (one run). */
@Service
public class AgentService {
    private final Db db;
    private final EventStore events;
    private final ProjectService projects;
    private final SettingsService settings;
    private final RunService runs;
    private final AuditService audit;

    public AgentService(Db db, EventStore events, ProjectService projects, SettingsService settings,
                        @org.springframework.context.annotation.Lazy RunService runs, AuditService audit) {
        this.audit = audit;
        this.runs = runs;
        this.db = db;
        this.events = events;
        this.projects = projects;
        this.settings = settings;
    }

    public static final String SESSION_SELECT = """
            SELECT s.*, a.name AS agent_name, a.model, a.kind AS agent_kind, pr.name AS provider_name,
                   p.key AS project_key, p.name AS project_name, h.hostname,
                   extract(epoch FROM (now() - coalesce(s.last_heartbeat_at, s.last_activity_at)))::int AS seconds_since_signal,
                   (SELECT json_agg(json_build_object('taskId', t.id, 'key', t.key, 'title', t.title, 'status', t.status,
                                                      'role', ts.role, 'active', ts.unlinked_at IS NULL) ORDER BY ts.linked_at DESC)
                      FROM task_session ts JOIN task t ON t.id = ts.task_id WHERE ts.session_id = s.id) AS tasks
            FROM agent_session s
            JOIN agent_instance a ON a.id = s.agent_id
            JOIN ai_provider pr ON pr.id = s.provider_id
            LEFT JOIN project p ON p.id = s.project_id
            LEFT JOIN host_instance h ON h.id = s.host_id
            """;

    // ------------------------------------------------------------------ agents
    @Transactional
    public Map<String, Object> registerAgent(In in) {
        Auth.requireWrite();
        String provider = in.req("provider");
        if (db.one("SELECT 1 FROM ai_provider WHERE id = ?", provider).isEmpty())
            throw ApiException.bad("Unknown provider '" + provider + "'. Register it under Settings > Providers first.");
        String hostId = upsertHost(in.obj("host"));
        String name = in.str("name", provider + "@" + (hostId == null ? "unknown" : in.obj("host").str("hostname", "host")));
        var existing = db.one("SELECT id FROM agent_instance WHERE provider_id = ? AND coalesce(host_id,'') = coalesce(?, '') AND name = ?",
                provider, hostId, name);
        String id;
        boolean created = existing.isEmpty();
        if (created) {
            id = Ids.next("agt");
            db.update("""
                    INSERT INTO agent_instance(id, provider_id, name, model, role, host_id, kind, tools, skills, last_heartbeat_at)
                    VALUES (?,?,?,?,?,?,?,?::jsonb,?::jsonb, now())""",
                    id, provider, name, in.str("model"), in.str("role"), hostId, in.str("kind", "AI"),
                    db.json(in.json("tools") == null ? List.of() : in.json("tools")),
                    db.json(in.json("skills") == null ? List.of() : in.json("skills")));
        } else {
            id = (String) existing.get().get("id");
            db.update("""
                    UPDATE agent_instance SET model = coalesce(?, model), role = coalesce(?, role),
                      tools = coalesce(?::jsonb, tools), skills = coalesce(?::jsonb, skills), last_heartbeat_at = now(), updated_at = now()
                    WHERE id = ?""", in.str("model"), in.str("role"),
                    in.json("tools") == null ? null : db.json(in.json("tools")),
                    in.json("skills") == null ? null : db.json(in.json("skills")), id);
        }
        events.record(created ? "agent.registered" : "agent.connected", null, id, null, null,
                Map.of("provider", provider, "name", name, "model", String.valueOf(in.str("model"))));
        return Map.of("agentId", id, "created", created, "hostId", hostId == null ? "" : hostId);
    }

    private String upsertHost(In h) {
        String hostname = h.str("hostname");
        if (hostname == null) return null;
        String user = h.str("user", "");
        return db.one("""
                INSERT INTO host_instance(id, hostname, os, user_name, collector_version) VALUES (?,?,?,?,?)
                ON CONFLICT (hostname, user_name) DO UPDATE SET last_seen_at = now(),
                  os = coalesce(EXCLUDED.os, host_instance.os),
                  collector_version = coalesce(EXCLUDED.collector_version, host_instance.collector_version)
                RETURNING id""", Ids.next("hst"), hostname, h.str("os"), user, h.str("collectorVersion"))
                .map(r -> (String) r.get("id")).orElseThrow();
    }

    public List<Map<String, Object>> listAgents() {
        // every aggregate is restricted to the caller's visible projects
        String ss = Auth.scope("s.project_id"), ts = Auth.scope("t.project_id"), us = Auth.scope("u.project_id");
        String visible = Auth.unrestricted() ? "TRUE"
                : "EXISTS (SELECT 1 FROM agent_session vs WHERE vs.agent_id = a.id AND " + Auth.scope("vs.project_id") + ")";
        return db.list(
                "SELECT a.*, pr.name AS provider_name, pr.integration_level, h.hostname," +
                " (SELECT count(*) FROM agent_session s WHERE s.agent_id = a.id AND s.status <> 'ENDED' AND " + ss + ") AS active_sessions," +
                " (SELECT count(*) FROM agent_session s WHERE s.agent_id = a.id AND " + ss + ") AS total_sessions," +
                " (SELECT max(coalesce(s.last_heartbeat_at, s.last_activity_at)) FROM agent_session s WHERE s.agent_id = a.id AND " + ss + ") AS last_signal_at," +
                " (SELECT json_agg(json_build_object('id', t.id, 'key', t.key, 'title', t.title, 'status', t.status)) FROM task t" +
                "    WHERE t.assignee_type = 'AGENT' AND t.assignee_id = a.id AND t.status NOT IN ('DONE','CANCELLED','FAILED') AND " + ts + ") AS current_tasks," +
                " (SELECT coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens),0) FROM token_usage u WHERE u.agent_id = a.id AND " + us + ") AS tokens_total," +
                " (SELECT sum(cost_usd) FROM token_usage u WHERE u.agent_id = a.id AND " + us + ") AS cost_usd" +
                " FROM agent_instance a JOIN ai_provider pr ON pr.id = a.provider_id LEFT JOIN host_instance h ON h.id = a.host_id" +
                " WHERE " + visible + " ORDER BY active_sessions DESC, a.updated_at DESC");
    }

    public String requireAgent(String agentId) {
        if (agentId == null) throw ApiException.bad("'agentId' is required");
        db.require("Agent", "SELECT id FROM agent_instance WHERE id = ?", agentId);
        return agentId;
    }

    // ------------------------------------------------------------------ sessions
    @Transactional
    public Map<String, Object> registerSession(In in) {
        Auth.requireWrite();
        String agentId = in.str("agentId");
        if (agentId == null) agentId = (String) registerAgent(in).get("agentId");
        Map<String, Object> agent = db.require("Agent", "SELECT * FROM agent_instance WHERE id = ?", agentId);
        String provider = (String) agent.get("providerId");
        String projectId = projects.resolveFrom(in).orElse(null);
        if (projectId == null && Auth.current().projectScope() != null) projectId = Auth.current().projectScope();
        Auth.checkProject(projectId);
        String psid = in.str("providerSessionId");
        Instant at = ts(in);

        if (psid != null) {
            var existing = db.one("SELECT id, status, project_id FROM agent_session WHERE provider_id = ? AND provider_session_id = ?", provider, psid);
            if (existing.isPresent()) {
                Auth.checkProject((String) existing.get().get("projectId"));
                String sid = (String) existing.get().get("id");
                boolean resumed = "ENDED".equals(existing.get().get("status"));
                db.update("""
                        UPDATE agent_session SET stop_requested_at = CASE WHEN status = 'ENDED' THEN NULL ELSE stop_requested_at END,
                          status = 'ACTIVE', liveness = 'OK', ended_at = NULL, end_reason = NULL, exit_code = NULL,
                          project_id = coalesce(project_id, ?), pid = coalesce(?, pid), cwd = coalesce(?, cwd),
                          tmux_session = coalesce(?, tmux_session), tmux_pane = coalesce(?, tmux_pane),
                          git_branch = coalesce(?, git_branch), last_activity_at = greatest(last_activity_at, ?),
                          last_heartbeat_at = greatest(coalesce(last_heartbeat_at, ?), ?), process_alive = true
                        WHERE id = ?""", projectId, in.integer("pid"), in.str("cwd"), in.str("tmuxSession"), in.str("tmuxPane"),
                        in.str("gitBranch"), Timestamp.from(at), Timestamp.from(at), Timestamp.from(at), sid);
                if (resumed) events.record("session.started", projectId, agentId, sid, null, Map.of("resumed", true, "providerSessionId", psid));
                linkTask(in.str("taskId"), sid);
                return Map.of("sessionId", sid, "agentId", agentId, "projectId", String.valueOf(projectId), "created", false, "resumed", resumed);
            }
        }
        String sid = Ids.next("ses");
        db.update("""
                INSERT INTO agent_session(id, provider_id, provider_session_id, agent_id, project_id, parent_session_id, host_id, pid,
                  tmux_session, tmux_pane, cwd, git_repo, git_branch, git_worktree, integration_level, current_step,
                  started_at, last_activity_at, last_heartbeat_at, process_alive)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                sid, provider, psid, agentId, projectId, in.str("parentSessionId"), agent.get("hostId"), in.integer("pid"),
                in.str("tmuxSession"), in.str("tmuxPane"), in.str("cwd"), in.str("gitRepo"), in.str("gitBranch"), in.str("gitWorktree"),
                in.oneOf("integrationLevel", "MANUAL", "NATIVE", "WRAPPER", "LOG", "MANUAL", "PROCESS"), in.str("currentStep"),
                Timestamp.from(at), Timestamp.from(at), Timestamp.from(at), in.has("pid") ? Boolean.TRUE : null);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("provider", provider);
        payload.put("providerSessionId", psid);
        payload.put("cwd", in.str("cwd"));
        payload.put("integrationLevel", in.str("integrationLevel", "MANUAL"));
        payload.put("projectResolved", projectId != null);
        events.record("session.started", projectId, agentId, sid, null, payload);
        linkTask(in.str("taskId"), sid);
        projects.touch(projectId);
        return Map.of("sessionId", sid, "agentId", agentId, "projectId", String.valueOf(projectId), "created", true, "resumed", false);
    }

    public void linkTask(String taskId, String sessionId) {
        if (taskId == null || sessionId == null) return;
        db.update("""
                INSERT INTO task_session(task_id, session_id, role) VALUES (?, ?, 'OWNER')
                ON CONFLICT (task_id, session_id) DO UPDATE SET unlinked_at = NULL""", taskId, sessionId);
    }

    public Map<String, Object> requireSession(String sessionId) {
        if (sessionId == null) throw ApiException.bad("'sessionId' is required");
        Map<String, Object> s = db.require("Session", "SELECT * FROM agent_session WHERE id = ?", sessionId);
        Auth.checkProject((String) s.get("projectId"));
        return s;
    }

    /** Heartbeat: monotonic (older beats never move time backwards), renews this session's leases. Not logged as an event. */
    @Transactional
    public Map<String, Object> heartbeat(In in) {
        String sid = in.req("sessionId");
        Map<String, Object> s = requireSession(sid);
        if ("ENDED".equals(s.get("status"))) return Map.of("sessionId", sid, "ended", true);
        Instant at = ts(in);
        Boolean alive = in.bool("processAlive");
        String before = (String) s.get("liveness");
        db.update("""
                UPDATE agent_session SET last_heartbeat_at = greatest(coalesce(last_heartbeat_at, ?), ?),
                  process_alive = coalesce(?, process_alive), current_step = coalesce(?, current_step), liveness = 'OK'
                WHERE id = ?""", Timestamp.from(at), Timestamp.from(at), alive, in.str("currentStep"), sid);
        db.update("UPDATE agent_instance SET last_heartbeat_at = now() WHERE id = ?", s.get("agentId"));
        int ttl = settings.leaseTtlSeconds();
        int renewed = db.update("""
                UPDATE task_lease SET renewed_at = now(), expires_at = now() + make_interval(secs => ?), expired_notified = false
                WHERE holder_session_id = ? AND expires_at > now()""", ttl, sid);
        if (before != null && !"OK".equals(before))
            events.record("agent.connected", (String) s.get("projectId"), (String) s.get("agentId"), sid, null,
                    Map.of("recoveredFrom", before));
        // the control payload rides on the heartbeat so wrappers learn about cancel/limits within one interval
        String identity = in.str("processIdentity");
        String stopProcess = "";
        if (identity != null) {
            if (!identity.matches("[0-9a-f]{64}")) throw ApiException.bad("잘못된 프로세스 식별값입니다.");
            // Bind a pending request to one OS process lifetime and expire it if the collector was offline.
            boolean stop = db.scalar(Boolean.class, """
                    UPDATE agent_session SET process_seen_at = now(), process_identity = ?,
                      stop_requested_at = CASE WHEN process_identity = ? AND stop_requested_at > now() - interval '2 minutes'
                                               THEN stop_requested_at ELSE NULL END
                    WHERE id = ? RETURNING stop_requested_at IS NOT NULL""", identity, identity, sid);
            if (stop) stopProcess = identity;
        }
        return Map.of("sessionId", sid, "ended", false, "leasesRenewed", renewed, "stopProcess", stopProcess,
                "intervalSeconds", settings.intValue("heartbeat.interval.seconds", 30), "control", runs.control(sid));
    }

    @Transactional
    public Map<String, Object> requestProcessStop(String sid, String identity) {
        if (!Auth.requireOperator().isHuman()) throw ApiException.forbidden("FORBIDDEN", "운영자 권한이 필요합니다.");
        var session = requireSession(sid);
        int changed = db.update("""
                UPDATE agent_session SET stop_requested_at = now()
                WHERE id = ? AND status <> 'ENDED' AND process_identity = ?
                  AND process_seen_at > now() - interval '2 minutes'
                  AND (stop_requested_at IS NULL OR stop_requested_at <= now() - interval '2 minutes')""", sid, identity);
        if (changed == 0) throw ApiException.bad("세션이 변경되었거나 종료 요청이 대기 중입니다. 세션 상태를 다시 확인하세요.");
        String project = (String) session.get("projectId");
        audit.record("session.stop.requested", "session", sid, project, null, Map.of());
        events.record("session.stop.requested", project, (String) session.get("agentId"), sid, null, Map.of());
        return Map.of("requested", true);
    }

    /** Hook / wrapper activity: status changes + execution log entry. Late (out-of-order) activity after end is ignored. */
    @Transactional
    public Map<String, Object> activity(In in) {
        String sid = in.req("sessionId");
        Map<String, Object> s = requireSession(sid);
        Instant at = ts(in);
        if ("ENDED".equals(s.get("status"))) return Map.of("ignored", true, "reason", "SESSION_ENDED");
        String status = in.oneOf("status", null, "ACTIVE", "IDLE", "WAITING_USER");
        String step = in.str("currentStep");
        db.update("""
                UPDATE agent_session SET last_activity_at = greatest(last_activity_at, ?), liveness = 'OK',
                  status = CASE WHEN ? >= last_activity_at THEN coalesce(?, status) ELSE status END,
                  current_step = CASE WHEN ? >= last_activity_at THEN coalesce(?, current_step) ELSE current_step END
                WHERE id = ?""", Timestamp.from(at), Timestamp.from(at), status, Timestamp.from(at), step, sid);
        if ("TOOL".equals(in.str("category"))) runs.countToolCall(sid);
        String message = in.str("message");
        if (message != null) {
            db.update("INSERT INTO execution_log(session_id, task_id, level, category, message, data, created_at) VALUES (?,?,?,?,?,?::jsonb,?)",
                    sid, in.str("taskId"), in.str("level", "INFO"), in.str("category", "TOOL"),
                    SecretMasker.mask(message.length() > 2000 ? message.substring(0, 2000) : message),
                    in.json("data") == null ? null : SecretMasker.mask(db.json(in.json("data"))), Timestamp.from(at));
        }
        if (status != null && !status.equals(s.get("status")))
            events.record("session.status.changed", (String) s.get("projectId"), (String) s.get("agentId"), sid, null,
                    Map.of("from", s.get("status"), "to", status, "step", String.valueOf(step)));
        return Map.of("sessionId", sid, "ignored", false);
    }

    @Transactional
    public Map<String, Object> close(In in) {
        String sid = in.req("sessionId");
        Map<String, Object> s = requireSession(sid);
        if ("ENDED".equals(s.get("status"))) return Map.of("sessionId", sid, "alreadyEnded", true);
        Instant at = ts(in);
        String reason = in.str("reason", "CLOSED");
        boolean observedExit = "PROCESS_EXITED".equals(reason);
        db.update("""
                UPDATE agent_session SET status = 'ENDED', ended_at = ?, end_reason = ?, exit_code = ?,
                  process_alive = CASE WHEN ? THEN false ELSE process_alive END,
                  liveness = CASE WHEN ? THEN 'PROCESS_EXITED' ELSE liveness END
                WHERE id = ?""", Timestamp.from(at), reason, in.integer("exitCode"), observedExit, observedExit, sid);
        db.update("UPDATE task_session SET unlinked_at = now() WHERE session_id = ? AND unlinked_at IS NULL", sid);
        // Leases held by an ended session expire now: the task becomes reclaimable (orphaned), never auto-failed.
        List<Map<String, Object>> orphaned = db.list("""
                UPDATE task_lease SET expires_at = now() WHERE holder_session_id = ? AND expires_at > now() RETURNING task_id""", sid);
        db.update("UPDATE file_reservation SET released_at = now() WHERE holder_session_id = ? AND released_at IS NULL", sid);
        // attempts of this session end now: a pending cancel is confirmed by the session ending (observed),
        // otherwise the attempt is ABANDONED (work stops being performed; the task is NOT failed)
        for (Map<String, Object> r : db.list("SELECT id, task_id, cancel_requested_at FROM task_run WHERE session_id = ? AND status = 'RUNNING'", sid)) {
            if (r.get("cancelRequestedAt") != null) runs.acknowledgeCancel((String) r.get("id"), "session-ended:" + reason);
            else runs.end((String) r.get("id"), "ABANDONED", "SESSION_ENDED:" + reason);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reason", reason);
        payload.put("exitCode", in.integer("exitCode"));
        payload.put("orphanedTasks", orphaned.stream().map(r -> r.get("taskId")).toList());
        events.append(new EventStore.Envelope(dev.acc.common.Ids.next("evt"), "session.ended", EventStore.SCHEMA_VERSION,
                (String) s.get("projectId"), (String) s.get("agentId"), sid, null, Instant.now(), "control-plane",
                observedExit ? "OBSERVED" : "REPORTED", payload));
        return Map.of("sessionId", sid, "alreadyEnded", false, "orphanedTasks", payload.get("orphanedTasks"));
    }

    public List<Map<String, Object>> listSessions(String projectId, String agentId, boolean activeOnly, int limit) {
        return listSessions(projectId, agentId, activeOnly, limit, 0);
    }

    public List<Map<String, Object>> listSessions(String projectId, String agentId, boolean activeOnly, int limit, int offset) {
        StringBuilder sql = new StringBuilder(SESSION_SELECT).append(" WHERE ").append(Auth.scope("s.project_id"));
        Map<String, Object> p = new LinkedHashMap<>();
        if (projectId != null) { sql.append(" AND s.project_id = :pid"); p.put("pid", projectId); }
        if (agentId != null) { sql.append(" AND s.agent_id = :aid"); p.put("aid", agentId); }
        if (activeOnly) sql.append(" AND s.status <> 'ENDED'");
        sql.append(" ORDER BY (s.status = 'ENDED'), s.started_at DESC, s.id LIMIT :lim OFFSET :offset");
        p.put("lim", limit);
        p.put("offset", offset);
        return db.listNamed(sql.toString(), p);
    }

    public Map<String, Object> getSession(String id) {
        Map<String, Object> s = db.one(SESSION_SELECT + " WHERE s.id = ?", id).orElseThrow(() -> ApiException.notFound("Session", id));
        Auth.checkProject((String) s.get("projectId"));
        s.put("logs", db.list("SELECT * FROM execution_log WHERE session_id = ? ORDER BY id DESC LIMIT 200", id));
        s.put("skills", db.list("SELECT * FROM skill_execution WHERE session_id = ? ORDER BY created_at DESC", id));
        s.put("files", db.list("SELECT * FROM file_activity WHERE session_id = ? ORDER BY last_touched_at DESC LIMIT 100", id));
        s.put("children", db.list("SELECT id, provider_id, status, started_at FROM agent_session WHERE parent_session_id = ?", id));
        s.put("tokens", db.one("""
                SELECT coalesce(sum(input_tokens),0) AS input_tokens, coalesce(sum(output_tokens),0) AS output_tokens,
                       coalesce(sum(cache_read_tokens),0) AS cache_read_tokens, coalesce(sum(cache_write_tokens),0) AS cache_write_tokens,
                       sum(cost_usd) AS cost_usd FROM token_usage WHERE session_id = ?""", id).orElse(Map.of()));
        return s;
    }

    static Instant ts(In in) {
        String t = in.str("timestamp");
        if (t == null) return Instant.now();
        try {
            Instant i = Instant.parse(t);
            // clamp producer clocks that run ahead so they cannot pin state in the future
            return i.isAfter(Instant.now().plusSeconds(5)) ? Instant.now() : i;
        } catch (Exception e) {
            throw ApiException.bad("timestamp must be ISO-8601");
        }
    }
}
