# AI Control Center

Multi-agent control plane: one place to see which AI (Claude Code, Codex, Gemini, Antigravity, …) and which human is doing what, in which session, on which task — with shared context, handoffs, conflict prevention and human approvals. State shown is **observed** (hooks, wrappers, process checks) or clearly labelled as self-reported/inferred.

- Backend: Spring Boot 3.5 / Java 21 / PostgreSQL 16 · UI: Vue 3 + TypeScript · Agent: Python (`acc`: CLI, Claude Code hooks, wrapper, collector, MCP server)
- Verified: 17 backend integration tests, **14/14 acceptance scenarios** ([report](docs/reports/e2e-results.md)), WCAG 2.1 AA scan clean, Docker Compose deployment, installer install/uninstall.

```bash
ACC_DB_PASSWORD=change-me docker compose -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml exec app cat /data/bootstrap-token
./deploy/install.sh --url http://localhost:8080 --token-file ~/acc-agent-token --claude-hooks ask --mcp ask
```

Documentation (Korean): [docs/00-project-overview.md](docs/00-project-overview.md)

![overview](docs/screenshots/overview.png)
