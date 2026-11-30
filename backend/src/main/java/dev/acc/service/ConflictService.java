package dev.acc.service;

import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.*;

/**
 * Cooperative conflict prevention between participating agents:
 *  - file reservations (advisory locks with TTL; cannot stop tools outside the system)
 *  - observed file activity from hooks -> FILE_OVERLAP / RESERVATION_VIOLATION conflicts
 */
@Service
public class ConflictService {
    private static final int OVERLAP_WINDOW_MINUTES = 60;
    private final Db db;
    private final EventStore events;

    public ConflictService(Db db, EventStore events) {
        this.db = db;
        this.events = events;
    }

    /** Opens a conflict (idempotent while OPEN) and emits conflict.detected once. */
    public Map<String, Object> open(String projectId, String kind, String subject, Map<String, Object> detail) {
        var existing = db.one("SELECT * FROM conflict WHERE project_id = ? AND kind = ? AND subject = ? AND status = 'OPEN'", projectId, kind, subject);
        if (existing.isPresent()) {
            db.update("UPDATE conflict SET detail = ?::jsonb WHERE id = ?", db.json(detail), existing.get().get("id"));
            return existing.get();
        }
        String id = Ids.next("cfl");
        db.update("INSERT INTO conflict(id, project_id, kind, subject, detail) VALUES (?,?,?,?,?::jsonb)", id, projectId, kind, subject, db.json(detail));
        Map<String, Object> payload = new LinkedHashMap<>(detail);
        payload.put("conflictId", id);
        payload.put("kind", kind);
        payload.put("subject", subject);
        events.record("conflict.detected", projectId, null, (String) detail.get("sessionId"),
                kind.equals("DUPLICATE_TASK") ? subject : null, payload);
        return db.one("SELECT * FROM conflict WHERE id = ?", id).orElseThrow();
    }

    public List<Map<String, Object>> list(String projectId, String status) {
        return db.list("""
                SELECT c.*, p.key AS project_key FROM conflict c JOIN project p ON p.id = c.project_id
                WHERE (?::text IS NULL OR c.project_id = ?) AND (?::text IS NULL OR c.status = ?) AND """ + Auth.scope("c.project_id") + """
                  AND (?::text IS NOT NULL OR """ + Auth.active("c.project_id") + ")" + """
                ORDER BY c.created_at DESC LIMIT 300""", projectId, projectId, status, status, projectId);
    }

    @Transactional
    public Map<String, Object> resolve(String id, String status) {
        var me = Auth.requireWrite();
        var c = db.require("Conflict", "SELECT * FROM conflict WHERE id = ?", id);
        Auth.checkProject((String) c.get("projectId"));
        db.update("UPDATE conflict SET status = ?, resolved_at = now(), resolved_by = ? WHERE id = ?", status, me.id(), id);
        events.record("conflict.resolved", (String) c.get("projectId"), null, null, null, Map.of("conflictId", id, "status", status));
        return db.one("SELECT * FROM conflict WHERE id = ?", id).orElseThrow();
    }

    // ------------------------------------------------------------------ reservations
    @Transactional
    public Map<String, Object> reserve(String projectId, In in) {
        Auth.requireWrite();
        Auth.checkProject(projectId);
        String agentId = in.req("agentId");
        List<String> paths = in.strings("paths").stream().map(p -> normalize(projectId, p)).toList();
        if (paths.isEmpty()) throw ApiException.bad("'paths' is required");
        int ttl = in.integer("ttlSeconds", 3600);
        List<Map<String, Object>> active = activeReservations(projectId);
        List<Map<String, Object>> clashes = new ArrayList<>();
        for (String p : paths)
            for (var r : active)
                if (!agentId.equals(r.get("holderAgentId")) && overlaps(p, (String) r.get("pathPattern")))
                    clashes.add(Map.of("path", p, "reservedPattern", r.get("pathPattern"), "holderAgentId", r.get("holderAgentId"),
                            "taskId", String.valueOf(r.get("taskId")), "expiresAt", r.get("expiresAt")));
        if (!clashes.isEmpty())
            throw ApiException.conflict("RESERVATION_CONFLICT", "Some paths are reserved by another agent", Map.of("conflicts", clashes));
        List<String> ids = new ArrayList<>();
        for (String p : paths) {
            String id = Ids.next("rsv");
            db.update("""
                    INSERT INTO file_reservation(id, project_id, path_pattern, holder_agent_id, holder_session_id, task_id, expires_at)
                    VALUES (?,?,?,?,?,?, now() + make_interval(secs => ?))""",
                    id, projectId, p, agentId, in.str("sessionId"), in.str("taskId"), ttl);
            ids.add(id);
        }
        events.record("file.reserved", projectId, agentId, in.str("sessionId"), in.str("taskId"), Map.of("paths", paths, "ttlSeconds", ttl));
        return Map.of("reservationIds", ids, "paths", paths);
    }

    @Transactional
    public Map<String, Object> release(String projectId, In in) {
        Auth.requireWrite();
        Auth.checkProject(projectId);
        String agentId = in.req("agentId");
        List<String> ids = in.strings("reservationIds");
        int n;
        if (!ids.isEmpty()) {
            n = db.jdbc().sql("UPDATE file_reservation SET released_at = now() WHERE id IN (:ids) AND holder_agent_id = :a AND released_at IS NULL")
                    .param("ids", ids).param("a", agentId).update();
        } else {
            List<String> paths = in.strings("paths").stream().map(p -> normalize(projectId, p)).toList();
            n = paths.isEmpty() ? db.update("UPDATE file_reservation SET released_at = now() WHERE project_id = ? AND holder_agent_id = ? AND released_at IS NULL", projectId, agentId)
                    : db.jdbc().sql("UPDATE file_reservation SET released_at = now() WHERE project_id = :p AND holder_agent_id = :a AND path_pattern IN (:paths) AND released_at IS NULL")
                    .param("p", projectId).param("a", agentId).param("paths", paths).update();
        }
        if (n > 0) events.record("file.released", projectId, agentId, in.str("sessionId"), null, Map.of("released", n));
        return Map.of("released", n);
    }

    public List<Map<String, Object>> activeReservations(String projectId) {
        return db.list("""
                SELECT r.*, a.name AS holder_name, t.key AS task_key FROM file_reservation r
                JOIN agent_instance a ON a.id = r.holder_agent_id LEFT JOIN task t ON t.id = r.task_id
                WHERE (?::text IS NULL OR r.project_id = ?) AND r.released_at IS NULL AND r.expires_at > now() AND """ + Auth.scope("r.project_id") + """
                ORDER BY r.created_at DESC""", projectId, projectId);
    }

    /** Read-only pre-check (used by PreToolUse hooks before an edit). */
    public Map<String, Object> check(String projectId, String agentId, List<String> rawPaths) {
        Auth.checkProject(projectId);
        List<Map<String, Object>> found = new ArrayList<>();
        for (String raw : rawPaths) {
            String p = normalize(projectId, raw);
            for (var r : activeReservations(projectId))
                if (!Objects.equals(agentId, r.get("holderAgentId")) && overlaps(p, (String) r.get("pathPattern")))
                    found.add(Map.of("path", p, "kind", "RESERVED", "holder", r.get("holderName"), "task", String.valueOf(r.get("taskKey"))));
            for (var o : recentOtherEditors(projectId, p, null, agentId))
                found.add(Map.of("path", p, "kind", "RECENTLY_EDITED", "sessionId", o.get("sessionId"), "agent", o.get("agentName")));
        }
        return Map.of("ok", found.isEmpty(), "conflicts", found);
    }

    /** Observed edit (PostToolUse). Records activity and opens conflicts. Never blocks. */
    @Transactional
    public Map<String, Object> touch(String projectId, String sessionId, String agentId, String rawPath) {
        if (projectId == null || rawPath == null) return Map.of("recorded", false);
        String path = normalize(projectId, rawPath);
        db.update("""
                INSERT INTO file_activity(project_id, session_id, path) VALUES (?,?,?)
                ON CONFLICT (session_id, path) DO UPDATE SET touch_count = file_activity.touch_count + 1, last_touched_at = now()""",
                projectId, sessionId, path);
        List<Map<String, Object>> opened = new ArrayList<>();
        for (var r : activeReservations(projectId))
            if (!Objects.equals(agentId, r.get("holderAgentId")) && overlaps(path, (String) r.get("pathPattern")))
                opened.add(open(projectId, "RESERVATION_VIOLATION", path, Map.of("path", path, "sessionId", sessionId,
                        "editorAgentId", String.valueOf(agentId), "holderAgentId", r.get("holderAgentId"), "reservation", r.get("pathPattern"))));
        var others = recentOtherEditors(projectId, path, sessionId, null);
        if (!others.isEmpty()) {
            List<Object> sessions = new ArrayList<>(others.stream().map(o -> o.get("sessionId")).toList());
            sessions.add(sessionId);
            opened.add(open(projectId, "FILE_OVERLAP", path, Map.of("path", path, "sessionId", sessionId, "sessions", sessions)));
        }
        return Map.of("recorded", true, "path", path, "conflicts", opened.size());
    }

    /** Other live sessions that edited the path recently. Two sessions of the SAME agent also conflict. */
    private List<Map<String, Object>> recentOtherEditors(String projectId, String path, String excludeSession, String excludeAgent) {
        return db.list("""
                SELECT f.session_id, a.name AS agent_name FROM file_activity f
                JOIN agent_session s ON s.id = f.session_id JOIN agent_instance a ON a.id = s.agent_id
                WHERE f.project_id = ? AND f.path = ? AND s.status <> 'ENDED'
                  AND f.session_id IS DISTINCT FROM ? AND s.agent_id IS DISTINCT FROM ?
                  AND f.last_touched_at > now() - make_interval(mins => ?)""", projectId, path, excludeSession, excludeAgent, OVERLAP_WINDOW_MINUTES);
    }

    /** Absolute paths inside the project's repo are made repo-relative so different checkouts compare equal. */
    String normalize(String projectId, String p) {
        String path = p.replace('\\', '/');
        String repo = projectId == null ? null : db.scalar(String.class, "SELECT repo_path FROM project WHERE id = ?", projectId);
        if (repo != null && path.startsWith("/")) {
            String r = Path.of(repo).normalize().toString();
            if (path.startsWith(r + "/")) path = path.substring(r.length() + 1);
        }
        while (path.startsWith("./")) path = path.substring(2);
        return path;
    }

    static boolean hasGlob(String p) { return p.contains("*") || p.contains("?") || p.contains("["); }

    /** Conservative overlap test between two path patterns (may over-report, never under-report literal clashes). */
    static boolean overlaps(String a, String b) {
        if (a.equals(b)) return true;
        boolean ga = hasGlob(a), gb = hasGlob(b);
        if (!ga && !gb) return a.startsWith(b.endsWith("/") ? b : b + "/") || b.startsWith(a.endsWith("/") ? a : a + "/");
        if (ga && !gb) return matches(a, b);
        if (!ga) return matches(b, a);
        String la = literalPrefix(a), lb = literalPrefix(b);
        return la.startsWith(lb) || lb.startsWith(la);
    }

    private static boolean matches(String glob, String path) {
        return FileSystems.getDefault().getPathMatcher("glob:" + glob).matches(Path.of(path));
    }

    private static String literalPrefix(String p) {
        int i = 0;
        while (i < p.length() && "*?[".indexOf(p.charAt(i)) < 0) i++;
        return p.substring(0, i);
    }
}
