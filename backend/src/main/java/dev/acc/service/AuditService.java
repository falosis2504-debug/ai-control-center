package dev.acc.service;

import dev.acc.common.Db;
import dev.acc.common.SecretMasker;
import dev.acc.security.Auth;
import dev.acc.security.Principal;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Who (principal + role), when, in which project/task, did what. Detail is masked; no prompts or secrets. */
@Service
public class AuditService {
    private final Db db;

    public AuditService(Db db) { this.db = db; }

    public void record(String action, String targetType, String targetId, String projectId, String taskId, Map<String, ?> detail) {
        Principal p = Auth.current();
        db.update("""
                INSERT INTO audit_log(principal_id, role, action, target_type, target_id, project_id, task_id, detail)
                VALUES (?,?,?,?,?,?,?,?::jsonb)""", p.id(), p.role(), action, targetType, targetId, projectId, taskId,
                detail == null ? null : SecretMasker.mask(db.json(detail)));
    }
}
