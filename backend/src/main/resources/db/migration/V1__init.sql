-- AI Control Center - initial schema
-- Conventions: text ids with type prefix (prj_, tsk_, agt_, ses_ ...), timestamptz everywhere,
-- current-state tables + append-only `event` log written in the same transaction.

-- ---------------------------------------------------------------- identity & auth
CREATE TABLE principal (
    id          text PRIMARY KEY,
    kind        text NOT NULL CHECK (kind IN ('HUMAN','AGENT','COLLECTOR')),
    name        text NOT NULL,
    role        text NOT NULL CHECK (role IN ('OPERATOR','VIEWER','AGENT')),
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE api_token (
    id             text PRIMARY KEY,
    principal_id   text NOT NULL REFERENCES principal(id) ON DELETE CASCADE,
    token_hash     text NOT NULL UNIQUE,          -- sha256 hex; plaintext never stored
    token_prefix   text NOT NULL,                 -- first 8 chars for display
    label          text,
    project_scope  text,                          -- null = all projects
    created_at     timestamptz NOT NULL DEFAULT now(),
    last_used_at   timestamptz,
    revoked_at     timestamptz
);

-- ---------------------------------------------------------------- projects
CREATE TABLE project (
    id           text PRIMARY KEY,
    key          text NOT NULL UNIQUE,            -- short key used for task keys (ACC-12)
    name         text NOT NULL,
    goal         text,
    description  text,
    phase        text,
    status       text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','PAUSED','ARCHIVED')),
    repo_url     text,
    repo_path    text,                            -- local path; used to map sessions by cwd
    environment  jsonb NOT NULL DEFAULT '{}'::jsonb,
    task_seq     int  NOT NULL DEFAULT 0,
    version      int  NOT NULL DEFAULT 0,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE project_member (
    project_id    text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    principal_id  text NOT NULL REFERENCES principal(id) ON DELETE CASCADE,
    role          text NOT NULL DEFAULT 'MEMBER',
    PRIMARY KEY (project_id, principal_id)
);

CREATE TABLE project_milestone (
    id          text PRIMARY KEY,
    project_id  text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    name        text NOT NULL,
    due_date    date,
    status      text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','DONE','CANCELLED')),
    sort_order  int  NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- providers / agents / sessions
CREATE TABLE ai_provider (
    id                 text PRIMARY KEY,          -- 'claude-code', 'codex', 'gemini-cli', ...
    name               text NOT NULL,
    vendor             text,
    integration_level  text NOT NULL CHECK (integration_level IN ('NATIVE','WRAPPER','LOG','MANUAL','UNSUPPORTED')),
    capabilities       jsonb NOT NULL DEFAULT '{}'::jsonb,
    verified           boolean NOT NULL DEFAULT false,   -- verified in a real environment
    verification_note  text,
    updated_at         timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE host_instance (
    id                 text PRIMARY KEY,
    hostname           text NOT NULL,
    os                 text,
    user_name          text,
    collector_version  text,
    first_seen_at      timestamptz NOT NULL DEFAULT now(),
    last_seen_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (hostname, user_name)
);

CREATE TABLE agent_instance (
    id                 text PRIMARY KEY,
    provider_id        text NOT NULL REFERENCES ai_provider(id),
    name               text NOT NULL,
    model              text,
    role               text,
    host_id            text REFERENCES host_instance(id),
    kind               text NOT NULL DEFAULT 'AI' CHECK (kind IN ('AI','HUMAN')),
    tools              jsonb NOT NULL DEFAULT '[]'::jsonb,
    skills             jsonb NOT NULL DEFAULT '[]'::jsonb,
    last_heartbeat_at  timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    UNIQUE (provider_id, host_id, name)
);

CREATE TABLE agent_session (
    id                   text PRIMARY KEY,
    provider_id          text NOT NULL REFERENCES ai_provider(id),
    provider_session_id  text,
    agent_id             text NOT NULL REFERENCES agent_instance(id),
    project_id           text REFERENCES project(id),
    parent_session_id    text REFERENCES agent_session(id),
    host_id              text REFERENCES host_instance(id),
    pid                  int,
    tmux_session         text,
    tmux_pane            text,
    cwd                  text,
    git_repo             text,
    git_branch           text,
    git_worktree         text,
    integration_level    text NOT NULL DEFAULT 'MANUAL',
    -- lifecycle: ACTIVE (heartbeat ok) / IDLE (waiting for user turn) / ENDED
    -- liveness (below) is maintained by LivenessMonitor from heartbeat age; it never marks work as failed
    status               text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','IDLE','WAITING_USER','ENDED')),
    current_step         text,
    end_reason           text,
    exit_code            int,
    started_at           timestamptz NOT NULL DEFAULT now(),
    ended_at             timestamptz,
    last_activity_at     timestamptz NOT NULL DEFAULT now(),
    last_heartbeat_at    timestamptz,
    process_alive        boolean,                 -- last observed by wrapper/collector
    -- OK / STALE (heartbeat late) / UNKNOWN (cannot confirm state) / PROCESS_EXITED (observed) -- never 'FAILED'
    liveness             text NOT NULL DEFAULT 'OK',
    UNIQUE (provider_id, provider_session_id)
);
CREATE INDEX idx_session_project ON agent_session(project_id, status);
CREATE INDEX idx_session_agent ON agent_session(agent_id);

-- ---------------------------------------------------------------- tasks
CREATE TABLE task (
    id                   text PRIMARY KEY,
    project_id           text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    key                  text NOT NULL UNIQUE,
    title                text NOT NULL,
    description          text,
    type                 text NOT NULL DEFAULT 'FEATURE',
    priority             text NOT NULL DEFAULT 'P2' CHECK (priority IN ('P0','P1','P2','P3')),
    status               text NOT NULL DEFAULT 'BACKLOG' CHECK (status IN
                           ('BACKLOG','READY','ASSIGNED','RUNNING','BLOCKED','WAITING_APPROVAL',
                            'WAITING_INPUT','REVIEW','DONE','FAILED','CANCELLED')),
    assignee_type        text NOT NULL DEFAULT 'NONE' CHECK (assignee_type IN ('NONE','AGENT','HUMAN')),
    assignee_id          text,                    -- agent_instance.id or principal.id
    milestone_id         text REFERENCES project_milestone(id) ON DELETE SET NULL,
    expected_output      text,
    acceptance_criteria  text,
    requires_review      boolean NOT NULL DEFAULT false,
    blocker              text,
    next_action          text,
    planned_files        jsonb NOT NULL DEFAULT '[]'::jsonb,
    changed_files        jsonb NOT NULL DEFAULT '[]'::jsonb,
    test_result          jsonb,
    reported_progress    int CHECK (reported_progress BETWEEN 0 AND 100),  -- agent self-report, shown as such
    lease_epoch          int NOT NULL DEFAULT 0,  -- fencing counter, bumped on every claim
    status_before_wait   text,
    created_by           text,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),
    started_at           timestamptz,
    completed_at         timestamptz,
    version              int NOT NULL DEFAULT 0
);
CREATE INDEX idx_task_project_status ON task(project_id, status);
CREATE INDEX idx_task_assignee ON task(assignee_type, assignee_id);

CREATE TABLE task_checklist (
    id          text PRIMARY KEY,
    task_id     text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    title       text NOT NULL,
    done        boolean NOT NULL DEFAULT false,
    evidence    text,
    done_by     text,
    done_at     timestamptz,
    sort_order  int NOT NULL DEFAULT 0
);
CREATE INDEX idx_checklist_task ON task_checklist(task_id);

CREATE TABLE task_dependency (
    task_id             text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    depends_on_task_id  text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    PRIMARY KEY (task_id, depends_on_task_id),
    CHECK (task_id <> depends_on_task_id)
);

-- assignment history (who was responsible when)
CREATE TABLE task_assignment (
    id             text PRIMARY KEY,
    task_id        text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    assignee_type  text NOT NULL,
    assignee_id    text,
    assigned_by    text,
    reason         text,
    assigned_at    timestamptz NOT NULL DEFAULT now(),
    unassigned_at  timestamptz
);

-- N:M task <-> session; rows are never deleted so history survives session end
CREATE TABLE task_session (
    task_id      text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    session_id   text NOT NULL REFERENCES agent_session(id) ON DELETE CASCADE,
    role         text NOT NULL DEFAULT 'OWNER',
    linked_at    timestamptz NOT NULL DEFAULT now(),
    unlinked_at  timestamptz,
    PRIMARY KEY (task_id, session_id)
);

CREATE TABLE task_lease (
    task_id            text PRIMARY KEY REFERENCES task(id) ON DELETE CASCADE,
    holder_agent_id    text NOT NULL REFERENCES agent_instance(id),
    holder_session_id  text REFERENCES agent_session(id),
    lease_token        text NOT NULL,
    epoch              int  NOT NULL,
    acquired_at        timestamptz NOT NULL DEFAULT now(),
    renewed_at         timestamptz NOT NULL DEFAULT now(),
    expires_at         timestamptz NOT NULL,
    expired_notified   boolean NOT NULL DEFAULT false
);

-- ---------------------------------------------------------------- event log (append-only)
CREATE TABLE event (
    seq             bigserial PRIMARY KEY,
    event_id        text NOT NULL UNIQUE,         -- producer-supplied, dedup key
    schema_version  text NOT NULL DEFAULT '1.0',
    event_type      text NOT NULL,
    project_id      text,
    agent_id        text,
    session_id      text,
    task_id         text,
    occurred_at     timestamptz NOT NULL,         -- producer clock
    received_at     timestamptz NOT NULL DEFAULT now(),
    source          text NOT NULL,
    provenance      text NOT NULL DEFAULT 'REPORTED' CHECK (provenance IN ('OBSERVED','REPORTED','INFERRED')),
    principal_id    text,
    payload         jsonb NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX idx_event_project ON event(project_id, seq);
CREATE INDEX idx_event_task ON event(task_id, seq);
CREATE INDEX idx_event_session ON event(session_id, seq);
CREATE INDEX idx_event_type ON event(event_type, seq);

CREATE TABLE idempotency_record (
    idem_key      text NOT NULL,
    principal_id  text NOT NULL,
    tool          text NOT NULL,
    response      jsonb NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (principal_id, idem_key)
);

-- ---------------------------------------------------------------- shared workspace
CREATE TABLE shared_context (
    id               text PRIMARY KEY,
    scope            text NOT NULL CHECK (scope IN ('GLOBAL','PROJECT','TASK','SESSION')),
    project_id       text REFERENCES project(id) ON DELETE CASCADE,
    task_id          text REFERENCES task(id) ON DELETE CASCADE,
    session_id       text REFERENCES agent_session(id) ON DELETE SET NULL,
    slug             text NOT NULL,               -- stable key for upsert, unique per scope target
    kind             text NOT NULL,               -- GOAL, REQUIREMENT, CONVENTION, PLAN, API_SPEC, SCHEMA, ERROR, SOLUTION, FEEDBACK, REQUEST, NOTE ...
    title            text NOT NULL,
    body             text NOT NULL,
    tags             jsonb NOT NULL DEFAULT '[]'::jsonb,
    pinned           boolean NOT NULL DEFAULT false,   -- must-include in agent context bundles
    trust            text NOT NULL CHECK (trust IN ('HUMAN','AGENT')),
    risk_flags       jsonb NOT NULL DEFAULT '[]'::jsonb,
    status           text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','ARCHIVED')),
    source           text,
    author_type      text NOT NULL,
    author_id        text NOT NULL,
    current_version  int NOT NULL DEFAULT 1,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX uk_context_slug ON shared_context(scope, coalesce(project_id,''), coalesce(task_id,''), coalesce(session_id,''), slug);
CREATE INDEX idx_context_project ON shared_context(project_id, updated_at);

CREATE TABLE context_version (
    context_id   text NOT NULL REFERENCES shared_context(id) ON DELETE CASCADE,
    version      int  NOT NULL,
    title        text NOT NULL,
    body         text NOT NULL,
    author_type  text NOT NULL,
    author_id    text NOT NULL,
    change_note  text,
    created_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (context_id, version)
);

CREATE TABLE decision_record (
    id             text PRIMARY KEY,
    project_id     text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    task_id        text REFERENCES task(id) ON DELETE SET NULL,
    number         int  NOT NULL,
    title          text NOT NULL,
    status         text NOT NULL DEFAULT 'PROPOSED' CHECK (status IN ('PROPOSED','ACCEPTED','REJECTED','SUPERSEDED')),
    context        text,
    decision       text NOT NULL,
    consequences   text,
    author_type    text NOT NULL,
    author_id      text NOT NULL,
    superseded_by  text REFERENCES decision_record(id),
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (project_id, number)
);

CREATE TABLE handoff (
    id                   text PRIMARY KEY,
    project_id           text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    task_id              text NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    from_agent_id        text REFERENCES agent_instance(id),
    from_session_id      text REFERENCES agent_session(id),
    to_agent_id          text REFERENCES agent_instance(id),
    status               text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','ACCEPTED','CANCELLED')),
    package              jsonb NOT NULL,
    accepted_by_session  text REFERENCES agent_session(id),
    created_at           timestamptz NOT NULL DEFAULT now(),
    accepted_at          timestamptz
);

CREATE TABLE artifact (
    id          text PRIMARY KEY,
    project_id  text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    task_id     text REFERENCES task(id) ON DELETE SET NULL,
    session_id  text REFERENCES agent_session(id) ON DELETE SET NULL,
    kind        text NOT NULL,                    -- FILE, COMMIT, PR, URL, REPORT, TEST_RESULT
    name        text NOT NULL,
    uri         text,
    sha         text,
    summary     text,
    created_by  text NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- human-in-the-loop
CREATE TABLE approval_request (
    id                 text PRIMARY KEY,
    project_id         text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    task_id            text REFERENCES task(id) ON DELETE SET NULL,
    session_id         text REFERENCES agent_session(id) ON DELETE SET NULL,
    agent_id           text REFERENCES agent_instance(id),
    kind               text NOT NULL,             -- APPROVAL, DECISION, INPUT, API_KEY, PERMISSION, REQUIREMENT, CODE_REVIEW, DEPLOY, PAUSE_RESUME
    title              text NOT NULL,
    detail             text,
    options            jsonb NOT NULL DEFAULT '[]'::jsonb,
    status             text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','APPROVED','REJECTED','CANCELLED')),
    resolution         text,
    resolved_option    text,
    resolved_by        text,
    resolved_at        timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_approval_status ON approval_request(status, created_at);

-- ---------------------------------------------------------------- execution / skills / files / cost
CREATE TABLE execution_log (
    id          bigserial PRIMARY KEY,
    session_id  text REFERENCES agent_session(id) ON DELETE CASCADE,
    task_id     text,
    level       text NOT NULL DEFAULT 'INFO',
    category    text NOT NULL DEFAULT 'TOOL',
    message     text NOT NULL,
    data        jsonb,
    created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_exec_session ON execution_log(session_id, id);

CREATE TABLE skill_registry (
    id              text PRIMARY KEY,
    name            text NOT NULL,
    provider_scope  text NOT NULL DEFAULT '*',
    description     text,
    location        text,
    source          text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (name, provider_scope)
);

CREATE TABLE skill_execution (
    id          text PRIMARY KEY,
    skill_name  text NOT NULL,
    session_id  text REFERENCES agent_session(id) ON DELETE SET NULL,
    task_id     text REFERENCES task(id) ON DELETE SET NULL,
    project_id  text,
    phase       text,
    reason      text,
    status      text NOT NULL DEFAULT 'LOADED',   -- LOADED, SUCCEEDED, FAILED
    result      text,
    provenance  text NOT NULL DEFAULT 'REPORTED',
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE file_reservation (
    id                 text PRIMARY KEY,
    project_id         text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    path_pattern       text NOT NULL,
    holder_agent_id    text NOT NULL REFERENCES agent_instance(id),
    holder_session_id  text REFERENCES agent_session(id),
    task_id            text REFERENCES task(id) ON DELETE SET NULL,
    created_at         timestamptz NOT NULL DEFAULT now(),
    expires_at         timestamptz NOT NULL,
    released_at        timestamptz
);
CREATE INDEX idx_reservation_active ON file_reservation(project_id) WHERE released_at IS NULL;

CREATE TABLE file_activity (
    project_id       text NOT NULL,
    session_id       text NOT NULL REFERENCES agent_session(id) ON DELETE CASCADE,
    path             text NOT NULL,
    touch_count      int NOT NULL DEFAULT 1,
    last_touched_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (session_id, path)
);
CREATE INDEX idx_file_activity_path ON file_activity(project_id, path);

CREATE TABLE conflict (
    id           text PRIMARY KEY,
    project_id   text NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    kind         text NOT NULL,                   -- FILE_OVERLAP, RESERVATION_VIOLATION, DUPLICATE_TASK, LEASE_TAKEOVER
    subject      text NOT NULL,                   -- path or task id
    detail       jsonb NOT NULL DEFAULT '{}'::jsonb,
    status       text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','RESOLVED','IGNORED')),
    created_at   timestamptz NOT NULL DEFAULT now(),
    resolved_at  timestamptz,
    resolved_by  text
);
CREATE UNIQUE INDEX uk_conflict_open ON conflict(project_id, kind, subject) WHERE status = 'OPEN';

CREATE TABLE token_usage (
    id                  bigserial PRIMARY KEY,
    project_id          text,
    session_id          text REFERENCES agent_session(id) ON DELETE SET NULL,
    agent_id            text,
    task_id             text,
    provider_id         text,
    model               text,
    input_tokens        bigint NOT NULL DEFAULT 0,
    output_tokens       bigint NOT NULL DEFAULT 0,
    cache_read_tokens   bigint NOT NULL DEFAULT 0,
    cache_write_tokens  bigint NOT NULL DEFAULT 0,
    cost_usd            numeric(12,6),            -- null when no price is known: never invented
    provenance          text NOT NULL DEFAULT 'REPORTED',
    source_ref          text UNIQUE,              -- e.g. transcript message id; dedup
    recorded_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_token_project ON token_usage(project_id, recorded_at);

CREATE TABLE audit_log (
    id            bigserial PRIMARY KEY,
    principal_id  text,
    action        text NOT NULL,
    target_type   text,
    target_id     text,
    detail        jsonb,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE app_setting (
    key    text PRIMARY KEY,
    value  text NOT NULL
);

-- ---------------------------------------------------------------- seed reference data
INSERT INTO app_setting(key, value) VALUES
  ('heartbeat.interval.seconds', '30'),
  ('heartbeat.stale.seconds', '90'),
  ('heartbeat.unknown.seconds', '300'),
  ('lease.ttl.seconds', '900'),
  ('retention.event.days', '180'),
  ('retention.execution_log.days', '30');

INSERT INTO ai_provider(id, name, vendor, integration_level, verified, verification_note, capabilities) VALUES
  ('claude-code', 'Claude Code', 'Anthropic', 'NATIVE', true,
   'Hooks (SessionStart/UserPromptSubmit/PreToolUse/PostToolUse/Notification/Stop/SessionEnd) + MCP; hook payload format verified against Claude Code 2.1 in this environment',
   '{"hooks":true,"mcp":true,"sessionId":true,"transcriptTokens":true,"contextInjection":true,"wrapper":true}'),
  ('codex', 'OpenAI Codex CLI', 'OpenAI', 'WRAPPER', false,
   'CLI not installed in build environment. Wrapper + MCP client supported generically; native hooks not verified',
   '{"hooks":"unverified","mcp":true,"wrapper":true,"logs":"~/.codex/sessions (unverified)"}'),
  ('gemini-cli', 'Gemini CLI', 'Google', 'WRAPPER', false,
   'CLI not installed in build environment. Wrapper + MCP client supported generically; native hooks not verified',
   '{"hooks":"unverified","mcp":true,"wrapper":true}'),
  ('gravity', 'Gravity', null, 'MANUAL', false,
   'Product capabilities could not be verified; tracked via manual registration / wrapper if a CLI exists',
   '{"hooks":"unknown","mcp":"unknown","wrapper":"if CLI exists"}'),
  ('human', 'Human operator', null, 'MANUAL', true, 'Humans are first-class assignees', '{}'),
  ('generic', 'Generic CLI (wrapper)', null, 'WRAPPER', true, 'Any process launched through `acc run`', '{"wrapper":true}');
