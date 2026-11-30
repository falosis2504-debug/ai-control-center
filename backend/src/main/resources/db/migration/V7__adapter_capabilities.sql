-- Structured adapter capability matrix (requirement 10). Values: REALTIME | PERIODIC | MANUAL | UNSUPPORTED | UNVERIFIED.
-- Only what was implemented AND exercised in this build is REALTIME/PERIODIC; documented-but-unverified stays UNVERIFIED.
UPDATE ai_provider SET capabilities = capabilities || '{"matrix": {
  "status": "REALTIME (hooks: SessionStart/Notification/Stop/SessionEnd)", "usage": "REALTIME (transcript usage on Stop/SessionEnd, deduped by message id)",
  "start": "UNSUPPORTED (sessions are started by the user; or launch via acc run)", "cancel": "REALTIME (hook returns continue:false / deny)",
  "resume": "MANUAL (new attempt receives server-built resume context)", "results": "REALTIME (edited files, git head on Stop; tests via acc verify)"}}'::jsonb
WHERE id = 'claude-code';
UPDATE ai_provider SET capabilities = capabilities || '{"matrix": {
  "status": "PERIODIC (acc run heartbeat + exit code)", "usage": "MANUAL (agent/tool reports; native usage export UNVERIFIED)",
  "start": "REALTIME (acc run --task launches the CLI)", "cancel": "REALTIME (acc run terminates the process on a cancel signal)",
  "resume": "MANUAL (new attempt with resume context)", "results": "PERIODIC (git base/head by wrapper; tests via acc verify)", "nativeHooks": "UNVERIFIED"}}'::jsonb
WHERE id IN ('codex', 'gemini-cli', 'generic');
UPDATE ai_provider SET capabilities = capabilities || '{"matrix": {
  "status": "MANUAL (acc session / MCP tools)", "usage": "MANUAL", "start": "UNSUPPORTED", "cancel": "UNSUPPORTED (observe-only)",
  "resume": "MANUAL", "results": "MANUAL", "mcp": "UNVERIFIED (documented)"}}'::jsonb
WHERE id = 'gravity';
