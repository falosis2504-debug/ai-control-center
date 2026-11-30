package dev.acc.service;

import dev.acc.common.*;
import dev.acc.event.EventStore;
import dev.acc.security.Auth;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** Token usage (deduplicated by sourceRef), cost (only from configured prices), skill registry and executions. */
@Service
public class UsageService {
    private final Db db;
    private final EventStore events;
    private final SettingsService settings;
    private final PriceService prices;
    private final RunService runs;
    private final AuditService audit;

    public UsageService(Db db, EventStore events, SettingsService settings, PriceService prices,
                        @org.springframework.context.annotation.Lazy RunService runs, AuditService audit) {
        this.prices = prices;
        this.runs = runs;
        this.audit = audit;
        this.db = db;
        this.events = events;
        this.settings = settings;
    }

    /**
     * Usage records, deduplicated by sourceRef (retries / replays never double count). Attributed to project, task,
     * run (the session's running attempt), agent and reporting principal. Cost: producer-reported amount (REPORTED),
     * else the price book version effective at the usage time (PROVISIONAL), else UNPRICED with a null amount.
     */
    @Transactional
    public Map<String, Object> recordTokens(In in) {
        Auth.requireWrite();
        int inserted = 0, duplicates = 0;
        Set<String> touchedProjects = new LinkedHashSet<>(), touchedTasks = new LinkedHashSet<>();
        List<In> rows = in.has("records") ? in.list("records") : List.of(in);
        for (In r : rows) {
            String model = r.str("model");
            long it = r.lng("inputTokens") == null ? 0 : r.lng("inputTokens");
            long ot = r.lng("outputTokens") == null ? 0 : r.lng("outputTokens");
            long cr = r.lng("cacheReadTokens") == null ? 0 : r.lng("cacheReadTokens");
            long cw = r.lng("cacheWriteTokens") == null ? 0 : r.lng("cacheWriteTokens");
            if (it < 0 || ot < 0 || cr < 0 || cw < 0) throw ApiException.bad("token counts must be >= 0");
            String sessionId = r.str("sessionId", in.str("sessionId"));
            Map<String, Object> s = sessionId == null ? Map.of() : db.one("SELECT project_id, agent_id, provider_id FROM agent_session WHERE id = ?", sessionId).orElse(Map.of());
            String projectId = r.str("projectId", (String) s.get("projectId"));
            Auth.checkProject(projectId);
            Map<String, Object> run = runs.activeForSession(sessionId).orElse(Map.of());
            String taskId = r.has("taskId") ? resolveTask(r.str("taskId")) : (String) run.get("taskId");
            String provider = r.str("provider", (String) s.get("providerId"));
            java.time.Instant at = r.has("recordedAt") ? java.time.Instant.parse(r.str("recordedAt")) : java.time.Instant.now();
            BigDecimal amount = null; String currency = null, priceId = null, status = "UNPRICED";
            if (r.has("costAmount") || r.has("costUsd")) {
                amount = new BigDecimal(r.str("costAmount", r.str("costUsd")));
                if (amount.signum() < 0) throw ApiException.bad("costAmount must be >= 0");
                currency = r.str("currency", "USD").toUpperCase();
                status = "REPORTED";
            } else {
                var priced = prices.price(provider, model, at, it, ot, cr, cw);
                if (priced.isPresent()) { amount = priced.get().amount(); currency = priced.get().currency(); priceId = priced.get().priceId(); status = "PROVISIONAL"; }
            }
            int n = db.update("""
                    INSERT INTO token_usage(project_id, session_id, agent_id, task_id, run_id, principal_id, provider_id, model, usage_kind,
                      input_tokens, output_tokens, cache_read_tokens, cache_write_tokens, cost_amount, currency, price_id, cost_status,
                      cost_usd, provenance, source_ref, recorded_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (source_ref) DO NOTHING""",
                    projectId, sessionId, r.str("agentId", (String) s.get("agentId")), taskId, run.get("id"), Auth.current().id(), provider, model,
                    r.oneOf("usageKind", "AI", "AI", "COMPUTE"), it, ot, cr, cw, amount, currency, priceId, status,
                    "USD".equals(currency) ? amount : null, r.oneOf("provenance", "REPORTED", "OBSERVED", "REPORTED", "INFERRED"), r.str("sourceRef"),
                    java.sql.Timestamp.from(at));
            if (n > 0) {
                inserted++;
                if (projectId != null) touchedProjects.add(projectId);
                if (taskId != null) touchedTasks.add(projectId + "|" + taskId);
            } else duplicates++;
        }
        for (String pid : touchedProjects) runs.enforceBudget(pid, null);
        for (String pt : touchedTasks) { String[] x = pt.split("\\|"); runs.enforceBudget(x[0], x[1]); }
        return Map.of("inserted", inserted, "duplicates", duplicates);
    }

    /** Settled amount from a provider invoice / export, entered by an operator. Shown next to provisional estimates. */
    @Transactional
    public Map<String, Object> settle(In in) {
        var me = Auth.requireOperator();
        String id = Ids.next("stl");
        String projectId = in.str("projectId");
        db.update("""
                INSERT INTO usage_settlement(id, project_id, provider_id, period_start, period_end, amount, currency, source, note, created_by)
                VALUES (?,?,?,?::date,?::date,?::numeric,?,?,?,?)""", id, projectId, in.req("provider"), in.req("periodStart"), in.req("periodEnd"),
                in.req("amount"), in.str("currency", "USD").toUpperCase(), in.req("source"), in.str("note"), me.id());
        audit.record("usage.settle", "settlement", id, projectId, null, Map.of("provider", in.str("provider"), "amount", in.str("amount")));
        return db.one("SELECT * FROM usage_settlement WHERE id = ?", id).orElseThrow();
    }

    public Map<String, Object> summary(String projectId, int days) {
        Map<String, Object> out = new LinkedHashMap<>();
        String where = " WHERE recorded_at > now() - make_interval(days => ?) AND (?::text IS NULL OR u.project_id = ?) AND " + Auth.scope("u.project_id");
        out.put("totals", db.one("""
                SELECT coalesce(sum(input_tokens),0) AS input_tokens, coalesce(sum(output_tokens),0) AS output_tokens,
                  coalesce(sum(cache_read_tokens),0) AS cache_read_tokens, coalesce(sum(cache_write_tokens),0) AS cache_write_tokens,
                  sum(cost_usd) AS cost_usd, count(*) FILTER (WHERE cost_usd IS NULL) AS unpriced_records, count(*) AS records
                FROM token_usage u""" + where, days, projectId, projectId).orElseThrow());
        out.put("byDay", db.list("""
                SELECT date_trunc('day', recorded_at)::date AS day, coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens),0) AS tokens,
                  sum(cost_usd) AS cost_usd FROM token_usage u""" + where + " GROUP BY 1 ORDER BY 1", days, projectId, projectId));
        out.put("byModel", db.list("""
                SELECT coalesce(provider_id,'?') AS provider_id, coalesce(model,'?') AS model, sum(input_tokens) AS input_tokens, sum(output_tokens) AS output_tokens,
                  sum(cache_read_tokens) AS cache_read_tokens, sum(cache_write_tokens) AS cache_write_tokens, sum(cost_usd) AS cost_usd,
                  min(provenance) AS provenance FROM token_usage u""" + where + " GROUP BY 1, 2 ORDER BY 4 DESC NULLS LAST", days, projectId, projectId));
        out.put("byProject", db.list("""
                SELECT p.key AS project_key, coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens),0) AS tokens, sum(cost_usd) AS cost_usd
                FROM token_usage u LEFT JOIN project p ON p.id = u.project_id""" + where + " GROUP BY 1 ORDER BY 2 DESC", days, projectId, projectId));
        out.put("byCostStatus", db.list("SELECT usage_kind, cost_status, currency, count(*) AS records, sum(cost_amount) AS amount," +
                " coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens), 0) AS tokens FROM token_usage u" + where +
                " GROUP BY 1, 2, 3 ORDER BY 1, 2", days, projectId, projectId));
        out.put("byOwner", db.list("SELECT coalesce(o.name, '(no owner)') AS owner, u.currency, sum(u.cost_amount) AS amount," +
                " coalesce(sum(u.input_tokens + u.output_tokens + u.cache_read_tokens + u.cache_write_tokens), 0) AS tokens" +
                " FROM token_usage u LEFT JOIN task t ON t.id = u.task_id LEFT JOIN principal o ON o.id = t.owner_id" + where +
                " GROUP BY 1, 2 ORDER BY 4 DESC", days, projectId, projectId));
        out.put("byTask", db.list("SELECT t.key AS task_key, t.title, u.currency, sum(u.cost_amount) AS amount, count(DISTINCT u.run_id) AS runs," +
                " coalesce(sum(u.input_tokens + u.output_tokens + u.cache_read_tokens + u.cache_write_tokens), 0) AS tokens" +
                " FROM token_usage u JOIN task t ON t.id = u.task_id" + where + " GROUP BY 1, 2, 3 ORDER BY 6 DESC LIMIT 20", days, projectId, projectId));
        out.put("settlements", db.list("SELECT * FROM usage_settlement WHERE (?::text IS NULL OR project_id = ?) AND (project_id IS NULL OR " + Auth.scope("project_id")
                + ") ORDER BY period_end DESC LIMIT 50", projectId, projectId));
        out.put("bySession", db.list("""
                SELECT u.session_id, a.name AS agent_name, coalesce(sum(input_tokens + output_tokens + cache_read_tokens + cache_write_tokens),0) AS tokens, sum(cost_usd) AS cost_usd
                FROM token_usage u LEFT JOIN agent_instance a ON a.id = u.agent_id""" + where + " GROUP BY 1, 2 ORDER BY 3 DESC LIMIT 20", days, projectId, projectId));
        return out;
    }

    // ------------------------------------------------------------------ skills
    @Transactional
    public Map<String, Object> registerSkill(In in) {
        Auth.requireWrite();
        String id = db.one("""
                INSERT INTO skill_registry(id, name, provider_scope, description, location, source) VALUES (?,?,?,?,?,?)
                ON CONFLICT (name, provider_scope) DO UPDATE SET description = coalesce(EXCLUDED.description, skill_registry.description),
                  location = coalesce(EXCLUDED.location, skill_registry.location), source = coalesce(EXCLUDED.source, skill_registry.source)
                RETURNING id""", Ids.next("skl"), in.req("name"), in.str("providerScope", "*"), in.str("description"), in.str("location"), in.str("source"))
                .map(r -> (String) r.get("id")).orElseThrow();
        return db.one("SELECT * FROM skill_registry WHERE id = ?", id).orElseThrow();
    }

    @Transactional
    public Map<String, Object> recordSkill(In in) {
        Auth.requireWrite();
        String sessionId = in.str("sessionId");
        String projectId = in.str("projectId");
        if (projectId == null && sessionId != null) projectId = db.scalar(String.class, "SELECT project_id FROM agent_session WHERE id = ?", sessionId);
        if (!Auth.unrestricted()) Auth.checkProject(projectId);
        String taskId = resolveTask(in.str("taskId"));
        if (projectId == null && taskId != null) projectId = db.scalar(String.class, "SELECT project_id FROM task WHERE id = ?", taskId);
        String id = Ids.next("skx");
        db.update("""
                INSERT INTO skill_execution(id, skill_name, session_id, task_id, project_id, phase, reason, status, result, provenance)
                VALUES (?,?,?,?,?,?,?,?,?,?)""", id, in.req("skillName"), sessionId, taskId, projectId, in.str("phase"),
                SecretMasker.mask(in.str("reason")), in.oneOf("status", "LOADED", "LOADED", "SUCCEEDED", "FAILED"),
                SecretMasker.mask(in.str("result")), in.oneOf("provenance", "REPORTED", "OBSERVED", "REPORTED"));
        events.append(new EventStore.Envelope(Ids.next("evt"), "skill.loaded", EventStore.SCHEMA_VERSION, projectId, in.str("agentId"),
                sessionId, taskId, java.time.Instant.now(), "control-plane", in.str("provenance", "REPORTED"),
                Map.of("skill", in.str("skillName"), "status", in.str("status", "LOADED"))));
        return db.one("SELECT * FROM skill_execution WHERE id = ?", id).orElseThrow();
    }

    /** Accepts task id or key (ACC-12), like every other tool. */
    private String resolveTask(String idOrKey) {
        if (idOrKey == null) return null;
        String id = db.scalar(String.class, "SELECT id FROM task WHERE id = ? OR key = upper(?)", idOrKey, idOrKey);
        if (id == null) throw dev.acc.common.ApiException.notFound("Task", idOrKey);
        return id;
    }

    public List<Map<String, Object>> skills() {
        return db.list("""
                SELECT r.*, (SELECT count(*) FROM skill_execution e WHERE e.skill_name = r.name) AS executions,
                  (SELECT max(created_at) FROM skill_execution e WHERE e.skill_name = r.name) AS last_used_at
                FROM skill_registry r ORDER BY r.name""");
    }

    public List<Map<String, Object>> skillExecutions(String projectId) {
        return db.list("""
                SELECT e.*, t.key AS task_key FROM skill_execution e LEFT JOIN task t ON t.id = e.task_id
                WHERE (?::text IS NULL OR e.project_id = ?) AND """ + Auth.scope("e.project_id") + """
                ORDER BY e.created_at DESC LIMIT 300""", projectId, projectId);
    }
}
