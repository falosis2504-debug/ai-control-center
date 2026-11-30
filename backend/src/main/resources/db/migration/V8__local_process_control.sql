ALTER TABLE agent_session
    ADD COLUMN process_identity text,
    ADD COLUMN process_seen_at timestamptz,
    ADD COLUMN stop_requested_at timestamptz;
