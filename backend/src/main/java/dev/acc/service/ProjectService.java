package dev.acc.service;

import dev.acc.common.ApiException;
import dev.acc.common.Db;
import dev.acc.common.Ids;
import dev.acc.common.In;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ProjectService {
    private static final String STATS = """
            SELECT p.*,
              (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status <> 'CANCELLED') AS task_total,
              (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status = 'DONE') AS task_done,
              (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status NOT IN ('DONE','CANCELLED')) AS task_remaining,
              (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status = 'RUNNING') AS task_running,
              (SELECT count(*) FROM task t WHERE t.project_id = p.id AND t.status IN ('BLOCKED','FAILED')) AS task_blocked,
              (SELECT count(*) FROM approval_request a WHERE a.project_id = p.id AND a.status = 'PENDING') AS approvals_pending,
              (SELECT count(*) FROM agent_session s WHERE s.project_id = p.id AND s.status <> 'ENDED') AS sessions_active,
              (SELECT count(DISTINCT s.agent_id) FROM agent_session s WHERE s.project_id = p.id AND s.status <> 'ENDED') AS agents_active,
              (SELECT count(*) FROM conflict c WHERE c.project_id = p.id AND c.status = 'OPEN') AS conflicts_open,
              (SELECT coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens), 0)
                 FROM token_usage u WHERE u.project_id = p.id) AS tokens_total,
              (SELECT sum(cost_usd) FROM token_usage u WHERE u.project_id = p.id) AS cost_usd
            FROM project p""";

    private final Db db;
    private final EventStore events;

    public ProjectService(Db db, EventStore events) {
        this.db = db;
        this.events = events;
    }

    public List<Map<String, Object>> list() {
        return db.list(STATS + " ORDER BY p.status, p.updated_at DESC");
    }

    public Map<String, Object> get(String idOrKey) {
        String id = resolveId(idOrKey);
        Map<String, Object> p = db.one(STATS + " WHERE p.id = ?", id).orElseThrow();
        p.put("milestones", db.list("""
                SELECT m.*, (SELECT count(*) FROM task t WHERE t.milestone_id = m.id AND t.status <> 'CANCELLED') AS task_total,
                       (SELECT count(*) FROM task t WHERE t.milestone_id = m.id AND t.status = 'DONE') AS task_done
                FROM project_milestone m WHERE m.project_id = ? ORDER BY m.sort_order, m.due_date NULLS LAST""", id));
        return p;
    }

    public String resolveId(String idOrKey) {
        if (idOrKey == null || idOrKey.isBlank()) throw ApiException.bad("project is required");
        return db.one("SELECT id FROM project WHERE id = ? OR key = upper(?)", idOrKey, idOrKey)
                .map(r -> (String) r.get("id"))
                .orElseThrow(() -> ApiException.notFound("Project", idOrKey));
    }

    /** Resolves projectId | projectKey | cwd (longest matching repo_path) from a tool input. */
    public Optional<String> resolveFrom(In in) {
        if (in.has("projectId")) return Optional.of(resolveId(in.str("projectId")));
        if (in.has("projectKey")) return Optional.of(resolveId(in.str("projectKey")));
        if (in.has("cwd")) return byCwd(in.str("cwd"));
        return Optional.empty();
    }

    public Optional<String> byCwd(String cwd) {
        if (cwd == null) return Optional.empty();
        String norm = Path.of(cwd).normalize().toString();
        return db.list("SELECT id, repo_path FROM project WHERE repo_path IS NOT NULL AND status <> 'ARCHIVED'").stream()
                .filter(r -> {
                    String rp = Path.of((String) r.get("repoPath")).normalize().toString();
                    return norm.equals(rp) || norm.startsWith(rp.endsWith("/") ? rp : rp + "/");
                })
                .max((a, b) -> ((String) a.get("repoPath")).length() - ((String) b.get("repoPath")).length())
                .map(r -> (String) r.get("id"));
    }

    @Transactional
    public Map<String, Object> create(In in) {
        Auth.requireWrite();
        String key = in.req("key").toUpperCase();
        if (!key.matches("[A-Z][A-Z0-9]{1,9}")) throw ApiException.bad("key must be 2-10 chars, A-Z0-9, starting with a letter");
        if (db.one("SELECT 1 FROM project WHERE key = ?", key).isPresent())
            throw ApiException.conflict("DUPLICATE_KEY", "Project key already exists: " + key);
        String id = Ids.next("prj");
        db.update("""
                INSERT INTO project(id, key, name, goal, description, phase, repo_url, repo_path, environment)
                VALUES (?,?,?,?,?,?,?,?,?::jsonb)""",
                id, key, in.req("name"), in.str("goal"), in.str("description"), in.str("phase"),
                in.str("repoUrl"), in.str("repoPath"), db.json(in.json("environment") == null ? Map.of() : in.json("environment")));
        events.record("project.created", id, null, null, null, Map.of("key", key, "name", in.str("name")));
        return get(id);
    }

    @Transactional
    public Map<String, Object> update(String idOrKey, In in) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        Auth.checkProject(id);
        Integer expected = in.integer("version");
        if (expected == null) throw ApiException.bad("'version' is required for updates (optimistic locking)");
        int n = db.update("""
                UPDATE project SET name = coalesce(?, name), goal = coalesce(?, goal), description = coalesce(?, description),
                       phase = coalesce(?, phase), status = coalesce(?, status), repo_url = coalesce(?, repo_url),
                       repo_path = coalesce(?, repo_path), version = version + 1, updated_at = now()
                WHERE id = ? AND version = ?""",
                in.str("name"), in.str("goal"), in.str("description"), in.str("phase"),
                in.oneOf("status", null, "ACTIVE", "PAUSED", "ARCHIVED"), in.str("repoUrl"), in.str("repoPath"), id, expected);
        if (n == 0) throw ApiException.conflict("VERSION_CONFLICT", "Project was modified by someone else; reload and retry");
        events.record("project.updated", id, null, null, null, in.node());
        return get(id);
    }

    @Transactional
    public Map<String, Object> addMilestone(String idOrKey, In in) {
        Auth.requireWrite();
        String id = resolveId(idOrKey);
        String mid = Ids.next("mst");
        db.update("INSERT INTO project_milestone(id, project_id, name, due_date, sort_order) VALUES (?,?,?,?::date,?)",
                mid, id, in.req("name"), in.str("dueDate"), in.integer("sortOrder", 0));
        events.record("milestone.created", id, null, null, null, Map.of("milestoneId", mid, "name", in.str("name")));
        return db.one("SELECT * FROM project_milestone WHERE id = ?", mid).orElseThrow();
    }

    public void touch(String projectId) {
        if (projectId != null) db.update("UPDATE project SET updated_at = now() WHERE id = ?", projectId);
    }
}
