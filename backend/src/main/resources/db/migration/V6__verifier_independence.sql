-- Security review (phase 2): verification independence.
-- Who executed each attempt, and whether a verification came from that same principal (self-verification).
ALTER TABLE task_run ADD COLUMN principal_id text;
ALTER TABLE verification ADD COLUMN self_verified boolean NOT NULL DEFAULT false;
-- Global policy v2: self-verification by the executing agent does not satisfy completion requirements unless a
-- project explicitly allows it (completion.allowSelfVerification = true). Use a CI/collector token or a human.
INSERT INTO policy_version(id, scope, project_id, version, body, note, created_by)
SELECT 'pol_global_v2', 'GLOBAL', NULL, 2,
       jsonb_set(body, '{completion,allowSelfVerification}', 'false'::jsonb),
       'security review: verifications by the executing agent do not count by default', 'system'
FROM policy_version WHERE id = 'pol_global_v1';
