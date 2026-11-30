# Phase-2 E2E results (2026-11-30 06:32 UTC)

Project `P22119` - 6/6 passed

| # | Scenario | Result | Evidence |
|---|---|---|---|
| P1 | 작업 생성 → AI 세션 → 비용 귀속 → 변경·검증 → 검토 → 완료 | PASS | wrapper run COMPLETED f5e0f06→1064f5f, $2.00 provisional (price e2e-v1), VERIFYING → acc deps (left-pad-e2e, license UNKNOWN) → acc verify OBSERVED → REVIEW → reviewer → DONE |
| P2 | 하드 예산 초과 → 실행 프로세스 실제 중단 → 신규 시도 차단 | PASS | spent 5.0 USD of 5 (overshoot 0.00 from in-flight usage before the next heartbeat), wrapper exit 143, run CANCELLED (session-ended:CANCELLED), task BLOCKED, new claim → BUDGET_EXCEEDED |
| P3 | Claude Code hook: 중단 신호(continue:false)와 명령 정책(deny/ask) | PASS | rm -rf / → deny, force push → ask, ls → allowed; stop → PreToolUse returned continue:false; attempt CANCELLED (ack CLAUDE_HOOK) |
| P4 | 장애(SIGKILL) 후 상태 확인 → 다른 AI가 재개 요약으로 이어받음 | PASS | attempt 1 ABANDONED (PROCESS_EXITED, observed), task orphaned not failed; attempt 2 by gemini got resume context (criteria, remaining, decision, command rules) |
| P5 | 프로젝트 격리: 다른 고객 프로젝트 토큰은 API·SSE로 접근 불가 | PASS | 5 direct reads → PROJECT_FORBIDDEN, 7 list/search/aggregate endpoints show no data, SSE: scoped A got 1 hint(s), B got 0 for A |
| P6 | 중복·지연 이벤트가 비용·상태를 왜곡하지 않음 | PASS | event replay: accepted then ['duplicate', 'accepted']; tokens +100000 once; verification retry → same record; DONE task unchanged |
