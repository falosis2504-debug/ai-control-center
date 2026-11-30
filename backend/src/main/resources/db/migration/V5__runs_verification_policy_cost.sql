-- Phase 2: execution attempts, verification gate, versioned policy, price book, budgets, provenance, saved views.
-- Additive only: existing rows keep working (new columns nullable or defaulted); legacy price.* settings are migrated.

-- ---------------------------------------------------------------- task: accountability, risk, verifying state
ALTER TABLE task DROP CONSTRAINT IF EXISTS task_status_check;
ALTER TABLE task ADD CONSTRAINT task_status_check CHECK (status IN
  ('BACKLOG','READY','ASSIGNED','RUNNING','BLOCKED','WAITING_APPROVAL','WAITING_INPUT','VERIFYING','REVIEW','DONE','FAILED','CANCELLED'));
ALTER TABLE task ADD COLUMN owner_id text REFERENCES principal(id);        -- accountable human
ALTER TABLE task ADD COLUMN reviewer_id text REFERENCES principal(id);     -- human who accepts the result
ALTER TABLE task ADD COLUMN risk text NOT NULL DEFAULT 'MEDIUM' CHECK (risk IN ('LOW','MEDIUM','HIGH'));
ALTER TABLE task ADD COLUMN policy_overrides jsonb NOT NULL DEFAULT '{}'::jsonb;
CREATE INDEX idx_task_reviewer ON task(reviewer_id) WHERE reviewer_id IS NOT NULL;

-- ---------------------------------------------------------------- versioned policy (global + project), snapshotted per run
CREATE TABLE policy_version (
    id          text PRIMARY KEY,
    scope       text NOT NULL CHECK (scope IN ('GLOBAL','PROJECT')),
    project_id  text REFERENCES project(id) ON DELETE CASCADE,
    version     int  NOT NULL,
    body        jsonb NOT NULL,
    note        text,
    created_by  text NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CHECK ((scope = 'GLOBAL') = (project_id IS NULL))
);
CREATE UNIQUE INDEX uk_policy_version ON policy_version(scope, coalesce(project_id, ''), version);

INSERT INTO policy_version(id, scope, project_id, version, body, note, created_by) VALUES
('pol_global_v1', 'GLOBAL', NULL, 1, '{
  "limits": {"maxConcurrentRuns": 5, "maxAttempts": 3, "maxRunSeconds": 14400, "maxToolCalls": 2000,
             "failuresBeforeEscalation": 2, "runReserve": {"amount": 1.0, "currency": "USD"}},
  "completion": {"default": [], "FEATURE": ["TEST"], "BUGFIX": ["TEST"], "REFACTOR": ["TEST"],
                 "DOCS": ["ARTIFACT"], "SECURITY": ["TEST", "SECURITY_SCAN"], "acceptReported": false},
  "models": {"allowed": ["*"], "byRisk": {"HIGH": [], "MEDIUM": [], "LOW": []}, "fallback": []},
  "review": {"maxQueuePerReviewer": 5},
  "commandRules": [
    {"id": "rm-root", "pattern": "rm\\s+-[a-z]*r[a-z]*f?\\s+(/|~)(\\s|$)", "action": "DENY", "reason": "recursive delete of / or ~"},
    {"id": "force-push", "pattern": "git\\s+push\\s+.*(--force|-f)(\\s|$)", "action": "ASK", "reason": "force push rewrites shared history"},
    {"id": "infra-apply", "pattern": "(terraform|pulumi|tofu)\\s+(apply|destroy)", "action": "ASK", "reason": "infrastructure change"},
    {"id": "kube-prod", "pattern": "kubectl\\s+.*(delete|apply|scale).*(prod|production)", "action": "ASK", "reason": "production cluster change"},
    {"id": "drop-db", "pattern": "(?i)drop\\s+(database|table|schema)", "action": "ASK", "reason": "destructive SQL"},
    {"id": "secret-send", "pattern": "(curl|wget|http)\\b[^\\n]*\\$\\{?[A-Z0-9_]*(TOKEN|SECRET|KEY|PASSWORD)", "action": "ASK", "reason": "possible credential transmission"}
  ]
}', 'initial defaults', 'system');

-- ---------------------------------------------------------------- execution attempts
CREATE TABLE task_run (
    id                     text PRIMARY KEY,
    task_id                text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    project_id             text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    attempt_no             int  NOT NULL,
    status                 text NOT NULL DEFAULT 'RUNNING' CHECK (status IN
                             ('RUNNING','COMPLETED','FAILED','CANCELLED','ABANDONED','HANDED_OFF','RELEASED')),
    agent_id               text REFERENCES agent_instance(id),
    session_id             text REFERENCES agent_session(id) ON DELETE SET NULL,
    provider_id            text,
    model                  text,
    -- CONTROLLED: stop/budget can be enforced (wrapper kills the process / Claude hook returns continue:false)
    -- OBSERVE_ONLY: we can record and request, but cannot enforce
    control_level          text NOT NULL DEFAULT 'OBSERVE_ONLY' CHECK (control_level IN ('CONTROLLED','OBSERVE_ONLY')),
    control_channel        text NOT NULL DEFAULT 'NONE',      -- WRAPPER | CLAUDE_HOOK | NONE
    lease_epoch            int,
    retry_of               text REFERENCES task_run(id),
    resume_of              text REFERENCES task_run(id),
    repo                   text,
    branch                 text,
    worktree               text,
    base_commit            text,
    head_commit            text,
    policy_refs            jsonb NOT NULL DEFAULT '{}'::jsonb,   -- {"global": 1, "project": 3}
    effective_policy       jsonb NOT NULL DEFAULT '{}'::jsonb,   -- snapshot at start
    skills                 jsonb NOT NULL DEFAULT '[]'::jsonb,
    prompt_ref             text,
    reserve_amount         numeric(12,6),
    reserve_currency       text,
    tool_calls             int  NOT NULL DEFAULT 0,
    policy_flags           jsonb NOT NULL DEFAULT '[]'::jsonb,   -- violations recorded for observe-only runs
    cancel_requested_at    timestamptz,
    cancel_reason          text,
    cancel_requested_by    text,
    cancel_acknowledged_at timestamptz,
    cancel_ack_source      text,
    reported_summary       text,                                  -- agent's own completion summary (self-report)
    resume_context         jsonb,
    started_at             timestamptz NOT NULL DEFAULT now(),
    ended_at               timestamptz,
    end_reason             text,
    UNIQUE (task_id, attempt_no)
);
CREATE UNIQUE INDEX uk_run_active ON task_run(task_id) WHERE status = 'RUNNING';
CREATE INDEX idx_run_project_status ON task_run(project_id, status);
CREATE INDEX idx_run_session ON task_run(session_id) WHERE status = 'RUNNING';

-- ---------------------------------------------------------------- verification results (observed vs reported)
CREATE TABLE verification (
    id           text PRIMARY KEY,
    task_id      text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    run_id       text REFERENCES task_run(id) ON DELETE SET NULL,
    project_id   text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    kind         text NOT NULL CHECK (kind IN ('TEST','BUILD','LINT','SECURITY_SCAN','ARTIFACT','REVIEW')),
    status       text NOT NULL CHECK (status IN ('PASSED','FAILED','ERROR','SKIPPED')),
    provenance   text NOT NULL CHECK (provenance IN ('OBSERVED','REPORTED')),
    source       text NOT NULL,                     -- acc-verify | ci | human-review | agent
    command      text,
    exit_code    int,
    duration_ms  bigint,
    commit       text,
    summary      text,
    evidence     jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_by   text NOT NULL,
    source_ref   text UNIQUE,                       -- dedup of retried submissions
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_verification_task ON verification(task_id, created_at);

-- ---------------------------------------------------------------- price book + cost semantics
CREATE TABLE price_book (
    id               text PRIMARY KEY,
    provider_id      text,
    model            text NOT NULL,                 -- exact or prefix pattern ending with *
    currency         text NOT NULL DEFAULT 'USD',
    input_per_mtok   numeric(14,6) NOT NULL,
    output_per_mtok  numeric(14,6) NOT NULL,
    cache_read_per_mtok  numeric(14,6),
    cache_write_per_mtok numeric(14,6),
    effective_from   timestamptz NOT NULL,
    version          text NOT NULL,
    source           text,
    created_by       text NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_price_lookup ON price_book(model, effective_from DESC);

-- migrate legacy settings price.<model>.(input|output|cache_read|cache_write)
INSERT INTO price_book(id, model, currency, input_per_mtok, output_per_mtok, cache_read_per_mtok, cache_write_per_mtok,
                       effective_from, version, source, created_by)
SELECT 'prc_mig_' || md5(m.model), m.model, 'USD',
       (SELECT value::numeric FROM app_setting WHERE key = 'price.' || m.model || '.input'),
       (SELECT value::numeric FROM app_setting WHERE key = 'price.' || m.model || '.output'),
       (SELECT value::numeric FROM app_setting WHERE key = 'price.' || m.model || '.cache_read'),
       (SELECT value::numeric FROM app_setting WHERE key = 'price.' || m.model || '.cache_write'),
       '2000-01-01', 'migrated-settings', 'app_setting', 'system'
FROM (SELECT DISTINCT substring(key from '^price\.(.+)\.(input|output|cache_read|cache_write)$') AS model
      FROM app_setting WHERE key LIKE 'price.%') m
WHERE m.model IS NOT NULL
  AND EXISTS (SELECT 1 FROM app_setting WHERE key = 'price.' || m.model || '.input')
  AND EXISTS (SELECT 1 FROM app_setting WHERE key = 'price.' || m.model || '.output');

ALTER TABLE token_usage ADD COLUMN run_id text REFERENCES task_run(id) ON DELETE SET NULL;
ALTER TABLE token_usage ADD COLUMN principal_id text;          -- who reported it (agent token / collector)
ALTER TABLE token_usage ADD COLUMN usage_kind text NOT NULL DEFAULT 'AI' CHECK (usage_kind IN ('AI','COMPUTE'));
ALTER TABLE token_usage ADD COLUMN cost_amount numeric(12,6);
ALTER TABLE token_usage ADD COLUMN currency text;
ALTER TABLE token_usage ADD COLUMN price_id text REFERENCES price_book(id);
-- UNPRICED: no price known (never shown as 0) | PROVISIONAL: computed from price book | REPORTED: amount given by producer
ALTER TABLE token_usage ADD COLUMN cost_status text NOT NULL DEFAULT 'UNPRICED' CHECK (cost_status IN ('UNPRICED','PROVISIONAL','REPORTED'));
UPDATE token_usage SET cost_amount = cost_usd, currency = 'USD', cost_status = 'PROVISIONAL' WHERE cost_usd IS NOT NULL;
CREATE INDEX idx_token_run ON token_usage(run_id);

-- provider invoices / exports entered by an operator: settled amounts next to provisional estimates
CREATE TABLE usage_settlement (
    id            text PRIMARY KEY,
    project_id    text REFERENCES project(id) ON DELETE CASCADE,
    provider_id   text NOT NULL,
    period_start  date NOT NULL,
    period_end    date NOT NULL,
    amount        numeric(14,6) NOT NULL,
    currency      text NOT NULL,
    source        text NOT NULL,
    note          text,
    created_by    text NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- provenance & supply chain
CREATE TABLE dependency_change (
    id              text PRIMARY KEY,
    project_id      text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    task_id         text REFERENCES task(id) ON DELETE SET NULL,
    run_id          text REFERENCES task_run(id) ON DELETE SET NULL,
    ecosystem       text NOT NULL,                  -- npm | pypi | maven | go | other
    name            text NOT NULL,
    old_version     text,
    new_version     text,
    change          text NOT NULL CHECK (change IN ('ADDED','UPDATED','REMOVED')),
    license         text,
    license_source  text NOT NULL DEFAULT 'UNKNOWN' CHECK (license_source IN ('VERIFIED_LOCAL','DECLARED','UNKNOWN')),
    manifest        text,
    provenance      text NOT NULL DEFAULT 'OBSERVED',
    base_commit     text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (run_id, ecosystem, name, change)
);

CREATE TABLE provenance_source (
    id            text PRIMARY KEY,
    project_id    text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    task_id       text REFERENCES task(id) ON DELETE CASCADE,
    run_id        text REFERENCES task_run(id) ON DELETE SET NULL,
    kind          text NOT NULL CHECK (kind IN ('REQUIREMENT','OFFICIAL_DOC','REPOSITORY','ISSUE','STANDARD','EXTERNAL_CODE','OTHER')),
    ref           text NOT NULL,
    note          text,
    -- VERIFIED: checked by a person/tool | AI_STATEMENT: the agent's own claim | UNVERIFIABLE: cannot be established
    verification  text NOT NULL CHECK (verification IN ('VERIFIED','AI_STATEMENT','UNVERIFIABLE')),
    license       text,
    created_by    text NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE skill_registry ADD COLUMN kind text NOT NULL DEFAULT 'SKILL' CHECK (kind IN ('SKILL','PLUGIN','MCP_SERVER','HOOK'));
ALTER TABLE skill_registry ADD COLUMN version text;
ALTER TABLE skill_registry ADD COLUMN content_hash text;
ALTER TABLE skill_registry ADD COLUMN permissions jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE skill_registry ADD COLUMN trust_status text NOT NULL DEFAULT 'UNREVIEWED' CHECK (trust_status IN ('UNREVIEWED','APPROVED','BLOCKED'));
ALTER TABLE skill_registry ADD COLUMN reviewed_by text;
ALTER TABLE skill_registry ADD COLUMN reviewed_at timestamptz;
ALTER TABLE skill_registry ADD COLUMN last_seen_at timestamptz;
ALTER TABLE skill_registry ADD COLUMN host_id text;
CREATE TABLE extension_history (
    id            bigserial PRIMARY KEY,
    registry_id   text NOT NULL REFERENCES skill_registry(id) ON DELETE CASCADE,
    content_hash  text,
    version       text,
    change        text NOT NULL,          -- DISCOVERED | CHANGED | TRUST_CHANGED
    detail        jsonb,
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- saved views (per user default board)
CREATE TABLE saved_view (
    id            text PRIMARY KEY,
    principal_id  text NOT NULL REFERENCES principal(id) ON DELETE CASCADE,
    name          text NOT NULL,
    route         text NOT NULL,
    query         jsonb NOT NULL DEFAULT '{}'::jsonb,
    is_default    boolean NOT NULL DEFAULT false,
    created_at    timestamptz NOT NULL DEFAULT now(),
    UNIQUE (principal_id, name)
);
CREATE UNIQUE INDEX uk_saved_view_default ON saved_view(principal_id, route) WHERE is_default;
