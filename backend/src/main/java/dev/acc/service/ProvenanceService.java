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

import java.util.*;

/**
 * Source / decision provenance and supply chain:
 *  - dependency changes (observed by `acc deps` from manifests, licenses verified from installed metadata when possible)
 *  - references with an explicit verification level (VERIFIED / AI_STATEMENT / UNVERIFIABLE) -- training sources of
 *    generated code are never claimed to be known
 *  - skills / plugins / MCP servers / hooks inventory with content hash, version and trust status. Changed content
 *    falls back to UNREVIEWED; nothing is ever auto-approved.
 */
@Service
public class ProvenanceService {
    private final Db db;
    private final EventStore events;
    private final AuditService audit;
    private final TaskService tasks;

    public ProvenanceService(Db db, EventStore events, AuditService audit, TaskService tasks) {
        this.db = db;
        this.events = events;
        this.audit = audit;
        this.tasks = tasks;
    }

    private Map<String, Object> taskCtx(In in) {
        String taskId = tasks.resolveId(in.req("taskId"));
        Map<String, Object> t = db.one("SELECT id, project_id FROM task WHERE id = ?", taskId).orElseThrow();
        Auth.checkProject((String) t.get("projectId"));
        String runId = in.has("runId") ? in.str("runId") : db.one("SELECT id FROM task_run WHERE task_id = ? ORDER BY attempt_no DESC LIMIT 1", taskId)
                .map(r -> (String) r.get("id")).orElse(null);
        Map<String, Object> m = new HashMap<>(t);
        m.put("runId", runId);
        return m;
    }

    @Transactional
    public Map<String, Object> recordDependencies(In in) {
        Auth.requireWrite();
        Map<String, Object> c = taskCtx(in);
        int n = 0;
        for (In d : in.list("changes")) {
            String change = d.oneOf("change", null, "ADDED", "UPDATED", "REMOVED");
            if (change == null) throw ApiException.bad("change is required");
            n += db.update("""
                    INSERT INTO dependency_change(id, project_id, task_id, run_id, ecosystem, name, old_version, new_version, change, license,
                      license_source, manifest, provenance, base_commit)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (run_id, ecosystem, name, change) DO NOTHING""",
                    Ids.next("dep"), c.get("projectId"), c.get("id"), c.get("runId"), d.req("ecosystem"), d.req("name"), d.str("oldVersion"),
                    d.str("newVersion"), change, d.str("license"), d.oneOf("licenseSource", "UNKNOWN", "VERIFIED_LOCAL", "DECLARED", "UNKNOWN"),
                    d.str("manifest"), in.oneOf("provenance", "REPORTED", "OBSERVED", "REPORTED"), in.str("baseCommit"));
        }
        if (n > 0) events.record("dependency.changed", (String) c.get("projectId"), null, in.str("sessionId"), (String) c.get("id"), Map.of("count", n));
        return Map.of("recorded", n);
    }

    @Transactional
    public Map<String, Object> recordSource(In in) {
        var me = Auth.requireWrite();
        Map<String, Object> c = taskCtx(in);
        String verification = in.oneOf("verification", me.isHuman() ? "VERIFIED" : "AI_STATEMENT", "VERIFIED", "AI_STATEMENT", "UNVERIFIABLE");
        // an agent cannot self-certify a source as VERIFIED
        if ("VERIFIED".equals(verification) && !me.isHuman()) verification = "AI_STATEMENT";
        String id = Ids.next("src");
        db.update("""
                INSERT INTO provenance_source(id, project_id, task_id, run_id, kind, ref, note, verification, license, created_by)
                VALUES (?,?,?,?,?,?,?,?,?,?)""", id, c.get("projectId"), c.get("id"), c.get("runId"),
                in.oneOf("kind", "OTHER", "REQUIREMENT", "OFFICIAL_DOC", "REPOSITORY", "ISSUE", "STANDARD", "EXTERNAL_CODE", "OTHER"),
                SecretMasker.mask(in.req("ref")), SecretMasker.mask(in.str("note")), verification, in.str("license"), me.id());
        return db.one("SELECT * FROM provenance_source WHERE id = ?", id).orElseThrow();
    }

    public Map<String, Object> forTask(String taskId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dependencies", db.list("SELECT * FROM dependency_change WHERE task_id = ? ORDER BY created_at DESC", taskId));
        out.put("sources", db.list("SELECT * FROM provenance_source WHERE task_id = ? ORDER BY created_at DESC", taskId));
        return out;
    }

    // ------------------------------------------------------------------ extensions (skills / plugins / MCP servers / hooks)
    /** Inventory report from a workstation (`acc scan-extensions`). Hash changes reset trust to UNREVIEWED. */
    @Transactional
    public Map<String, Object> reportExtensions(In in) {
        Auth.requireWrite();
        int discovered = 0, changed = 0;
        for (In e : in.list("items")) {
            String kind = e.oneOf("kind", "SKILL", "SKILL", "PLUGIN", "MCP_SERVER", "HOOK");
            String name = e.req("name");
            String scope = e.str("providerScope", "*");
            String hash = e.str("contentHash");
            var cur = db.one("SELECT * FROM skill_registry WHERE name = ? AND provider_scope = ?", name, scope);
            if (cur.isEmpty()) {
                String id = Ids.next("skl");
                db.update("""
                        INSERT INTO skill_registry(id, name, provider_scope, description, location, source, kind, version, content_hash, permissions, last_seen_at)
                        VALUES (?,?,?,?,?,?,?,?,?,?::jsonb, now())""", id, name, scope, e.str("description"), e.str("location"), e.str("source"),
                        kind, e.str("version"), hash, db.json(e.strings("permissions")));
                db.update("INSERT INTO extension_history(registry_id, content_hash, version, change) VALUES (?,?,?, 'DISCOVERED')", id, hash, e.str("version"));
                discovered++;
            } else {
                String id = (String) cur.get().get("id");
                boolean hashChanged = hash != null && !hash.equals(cur.get().get("contentHash"));
                db.update("""
                        UPDATE skill_registry SET last_seen_at = now(), kind = ?, version = coalesce(?, version), location = coalesce(?, location),
                          description = coalesce(?, description), permissions = ?::jsonb, content_hash = coalesce(?, content_hash),
                          trust_status = CASE WHEN ? THEN 'UNREVIEWED' ELSE trust_status END WHERE id = ?""",
                        kind, e.str("version"), e.str("location"), e.str("description"), db.json(e.strings("permissions")), hash, hashChanged, id);
                if (hashChanged) {
                    db.update("INSERT INTO extension_history(registry_id, content_hash, version, change, detail) VALUES (?,?,?, 'CHANGED', ?::jsonb)",
                            id, hash, e.str("version"), db.json(Map.of("previousHash", String.valueOf(cur.get().get("contentHash")), "previousTrust", cur.get().get("trustStatus"))));
                    changed++;
                }
            }
        }
        if (discovered + changed > 0) events.record("extension.inventory", null, null, in.str("sessionId"), null, Map.of("discovered", discovered, "changed", changed));
        return Map.of("discovered", discovered, "changed", changed);
    }

    @Transactional
    public Map<String, Object> setTrust(String id, String status) {
        var me = Auth.requireOperator();
        if (!List.of("UNREVIEWED", "APPROVED", "BLOCKED").contains(status)) throw ApiException.bad("invalid trust status");
        Map<String, Object> cur = db.require("Extension", "SELECT * FROM skill_registry WHERE id = ?", id);
        db.update("UPDATE skill_registry SET trust_status = ?, reviewed_by = ?, reviewed_at = now() WHERE id = ?", status, me.id(), id);
        db.update("INSERT INTO extension_history(registry_id, content_hash, version, change, detail) VALUES (?,?,?, 'TRUST_CHANGED', ?::jsonb)",
                id, cur.get("contentHash"), cur.get("version"), db.json(Map.of("from", cur.get("trustStatus"), "to", status)));
        audit.record("extension.trust", "extension", id, null, null, Map.of("name", cur.get("name"), "from", cur.get("trustStatus"), "to", status));
        return db.one("SELECT * FROM skill_registry WHERE id = ?", id).orElseThrow();
    }

    public List<Map<String, Object>> extensionHistory(String id) {
        return db.list("SELECT * FROM extension_history WHERE registry_id = ? ORDER BY id DESC", id);
    }
}
