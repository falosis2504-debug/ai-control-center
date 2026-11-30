# E2E acceptance results (2026-11-30 03:06 UTC)

Project `E2E6776` - 13/14 passed

| # | Scenario | Result | Evidence |
|---|---|---|---|
| 1 | 서로 다른 AI가 동일 프로젝트에서 독립 작업 수행 | PASS | E2E6776-1 RUNNING by claude-code (hooks), E2E6776-2 RUNNING by codex (wrapper pid 12371) |
| 2 | 하나의 AI가 여러 프로젝트에서 복수 세션 실행 | FAIL | AssertionError: sessions=7 projects=['E2E5256', 'E2E5256B', 'E2E6776', 'E2E6776B'] |
| 3 | 프로젝트별 잔여 작업이 중앙 화면에 반영 | PASS | remaining 2 -> 3 -> 2 (cancel); overview lists E2E6776 |
| 4 | AI별 세션과 작업 매핑 정확 표시 | PASS | session pj3ay0an -> ['E2E6776-1']; E2E6776-2 <- codex wrapper session |
| 5 | AI가 공유보드에 등록한 정보를 다른 AI가 조회 | PASS | claude wrote ctx v1 (flags ['AUTO_APPROVE', 'OVERRIDE_INSTRUCTIONS']); codex bundle contains it as untrusted; ADR-1 PROPOSED |
| 6 | AI 종료 이후 다른 AI가 작업을 이어받음 | PASS | handoff grfd31 accepted by gemini, old lease fenced (LEASE_LOST), E2E6776-1 DONE; orphan E2E6776-4 taken over by codex |
| 7 | 작업 중복 및 파일 수정 충돌 감지 | PASS | conflicts: [('DUPLICATE_TASK', 'tsk_01m8n6nv2hk9td0m884r'), ('FILE_OVERLAP', 'README.md'), ('RESERVATION_VIOLATION', 'src/api/orders.py')] |
| 8 | AI가 사용자에게 승인 요청 등록 | PASS | E2E6776-6 WAITING_APPROVAL; request in My Actions; agent self-approval -> SELF_APPROVAL_FORBIDDEN |
| 9 | 사용자 승인 이후 허용된 업무 재개 | PASS | approved by admin -> task RUNNING -> agent completed it |
| 10 | 네트워크 연결 종료 및 프로세스 장애 감지 | PASS | SIGKILL -> PROCESS_EXITED (observed); silent session -> UNKNOWN + agent.disconnected, task still RUNNING; offline hook spooled 1 file(s) and replayed |
| 11 | 시스템 재시작 이후 기존 상태 복구 | PASS | restarted control plane; 7 tasks, 7 sessions, context/approvals/conflicts identical; event seq 281 |
| 12 | 연결되지 않은 AI 상태를 가상 데이터로 표시하지 않음 | PASS | gravity: 0 agents/sessions, unverified; agentsRunning=3 from live sessions; cost=n/a without prices |
| 13 | Skill 적용 이력과 작업 결과 추적 | PASS | skill frontend-design observed via hook; e2e-testing SUCCEEDED on E2E6776-1; testResult & changedFiles recorded; tokens in=1500 |
| 14 | 사람 담당 업무와 AI 담당 업무 구분 | PASS | E2E6776-8 HUMAN (agent claim -> ASSIGNED_TO_HUMAN); 5 AI-owned tasks filtered separately |
