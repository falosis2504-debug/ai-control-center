-- Reviewer role (human who verifies/accepts work without full operator rights) + membership uniqueness for scoping.
ALTER TABLE principal DROP CONSTRAINT IF EXISTS principal_role_check;
ALTER TABLE principal ADD CONSTRAINT principal_role_check CHECK (role IN ('OPERATOR','REVIEWER','VIEWER','AGENT'));
-- explicit, user-set availability only (no inferred activity tracking)
ALTER TABLE principal ADD COLUMN status text NOT NULL DEFAULT 'UNSET' CHECK (status IN ('UNSET','AVAILABLE','BUSY','AWAY'));
ALTER TABLE principal ADD COLUMN status_updated_at timestamptz;
-- audit: who / which role / which project & task
ALTER TABLE audit_log ADD COLUMN role text;
ALTER TABLE audit_log ADD COLUMN project_id text;
ALTER TABLE audit_log ADD COLUMN task_id text;
CREATE INDEX idx_audit_project ON audit_log(project_id, id);
