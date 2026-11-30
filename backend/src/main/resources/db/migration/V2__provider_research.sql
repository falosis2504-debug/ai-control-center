-- Provider capability notes from official documentation (2026-11). None of these CLIs is installed in the build
-- environment, so they stay verified=false: documented != verified. Update after verifying on a real machine.
UPDATE ai_provider SET
  capabilities = '{"hooks":"documented: ~/.codex/hooks.json or config.toml (trusted projects only); event list to confirm","notify":"user config.toml only","mcp":"client","wrapper":true}',
  verification_note = 'Official docs describe hooks (hooks.json/config.toml, /hooks review & trust). Not installed here: Wrapper integration (acc run) verified generically; native hook adapter not yet written.'
WHERE id = 'codex';
UPDATE ai_provider SET
  capabilities = '{"hooks":"documented: SessionStart, BeforeTool (exit 2 blocks), AfterTool ... in settings.json (v0.26+)","mcp":"client","wrapper":true}',
  verification_note = 'Official docs describe settings.json hooks similar to Claude Code. Not installed here: Wrapper integration verified generically; native adapter is a small port of the Claude adapter (not done).'
WHERE id = 'gemini-cli';
UPDATE ai_provider SET
  name = 'Gravity (assumed Google Antigravity)',
  capabilities = '{"mcp":"documented (IDE mcp_config.json, CLI ~/.gemini/config/mcp_config.json)","hooks":"docs page exists; content unverified","wrapper":"CLI agy, if installed"}',
  verification_note = 'Assumed to mean Google Antigravity - confirm with the user. MCP lets its agent call acc tools; IDE sessions otherwise Manual.'
WHERE id = 'gravity';
