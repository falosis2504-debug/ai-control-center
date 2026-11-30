-- Precise wording of what was verified for Claude Code in the build environment.
UPDATE ai_provider SET verification_note =
  'Hook input schema read from the installed Claude Code 2.1 binary (session_id, transcript_path, cwd, hook_event_name, tool_*, reason) and transcript usage format read from a real transcript; adapter verified by replaying those payloads. A live nested Claude session with hooks installed was NOT run (needs user approval: consumes quota).'
WHERE id = 'claude-code';
