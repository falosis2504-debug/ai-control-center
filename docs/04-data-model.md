# 04. ERD 및 데이터 모델

스키마 원본: `backend/src/main/resources/db/migration/V1__init.sql` (+V2/V3 데이터 보정). ID는 `접두사_` + 시간순 base32(정렬 가능). 시간은 모두 `timestamptz`.

## ERD
```mermaid
erDiagram
  PRINCIPAL ||--o{ API_TOKEN : has
  PROJECT ||--o{ PROJECT_MEMBER : has
  PROJECT ||--o{ PROJECT_MILESTONE : has
  PROJECT ||--o{ TASK : contains
  AI_PROVIDER ||--o{ AGENT_INSTANCE : runs
  HOST_INSTANCE ||--o{ AGENT_INSTANCE : hosts
  AGENT_INSTANCE ||--o{ AGENT_SESSION : opens
  AGENT_SESSION ||--o{ AGENT_SESSION : parent
  PROJECT ||--o{ AGENT_SESSION : maps
  TASK ||--o{ TASK_CHECKLIST : has
  TASK ||--o{ TASK_DEPENDENCY : depends
  TASK ||--o{ TASK_ASSIGNMENT : history
  TASK ||--o{ TASK_SESSION : "N:M"
  AGENT_SESSION ||--o{ TASK_SESSION : "N:M"
  TASK ||--o| TASK_LEASE : leased
  PROJECT ||--o{ SHARED_CONTEXT : scopes
  SHARED_CONTEXT ||--o{ CONTEXT_VERSION : versions
  PROJECT ||--o{ DECISION_RECORD : adr
  TASK ||--o{ HANDOFF : handoff
  TASK ||--o{ ARTIFACT : produces
  TASK ||--o{ APPROVAL_REQUEST : waits
  AGENT_SESSION ||--o{ EXECUTION_LOG : logs
  AGENT_SESSION ||--o{ SKILL_EXECUTION : uses
  SKILL_REGISTRY ||..o{ SKILL_EXECUTION : "by name"
  PROJECT ||--o{ FILE_RESERVATION : reserves
  AGENT_SESSION ||--o{ FILE_ACTIVITY : touches
  PROJECT ||--o{ CONFLICT : detects
  AGENT_SESSION ||--o{ TOKEN_USAGE : consumes
  EVENT }o..o| TASK : "refers (no FK)"
```

## 테이블 정의 요약
| 테이블 | PK | 주요 FK | UK / Index | 상태 코드 | 삭제 정책 |
|---|---|---|---|---|---|
| principal | id | — | — | kind HUMAN/AGENT/COLLECTOR, role OPERATOR/VIEWER/AGENT | 유지 |
| api_token | id | principal_id CASCADE | UK token_hash | revoked_at | 폐기(revoke), 삭제 안 함 |
| project | id | — | UK key | ACTIVE/PAUSED/ARCHIVED | 보관(ARCHIVED) |
| project_member | (project_id, principal_id) | 둘 다 CASCADE | — | role | CASCADE |
| project_milestone | id | project CASCADE | — | OPEN/DONE/CANCELLED | CASCADE |
| ai_provider | id(slug) | — | — | integration_level NATIVE/WRAPPER/LOG/MANUAL/UNSUPPORTED | 유지 |
| host_instance | id | — | UK (hostname,user_name) | — | 유지 |
| agent_instance | id | provider, host | UK (provider,host,name) | kind AI/HUMAN | 유지 |
| agent_session | id | agent, project, parent, host | UK (provider, provider_session_id); idx (project,status) | status ACTIVE/IDLE/WAITING_USER/ENDED; liveness OK/STALE/UNKNOWN/PROCESS_EXITED | 유지(이력) |
| task | id | project CASCADE, milestone SET NULL | UK key; idx (project,status), (assignee) | 11개 상태 | 프로젝트와 함께 |
| task_checklist | id | task CASCADE | idx task | done | CASCADE |
| task_dependency | (task, depends_on) | 둘 다 CASCADE | CHECK self | — | CASCADE |
| task_assignment | id | task CASCADE | — | — | CASCADE |
| task_session | (task, session) | CASCADE | — | role, unlinked_at | 세션 종료 시 unlinked만 기록 |
| task_lease | task_id | task CASCADE, agent, session | — | epoch, expires_at | 완료/해제 시 삭제 |
| event | seq(bigserial) | (의도적으로 FK 없음) | UK event_id; idx (project,seq),(task,seq),(session,seq),(type,seq) | provenance | 보존 기간 후 삭제(기본 180일) |
| idempotency_record | (principal, key) | — | — | — | 7일 |
| shared_context | id | project/task CASCADE, session SET NULL | UK (scope, project, task, session, slug) | ACTIVE/ARCHIVED, trust HUMAN/AGENT | 보관 |
| context_version | (context, version) | CASCADE | — | — | CASCADE |
| decision_record | id | project CASCADE, task SET NULL | UK (project, number) | PROPOSED/ACCEPTED/REJECTED/SUPERSEDED | 유지 |
| handoff | id | project/task CASCADE | — | OPEN/ACCEPTED/CANCELLED | 유지 |
| artifact | id | project CASCADE | — | kind | 유지 |
| approval_request | id | project CASCADE | idx (status, created_at) | PENDING/APPROVED/REJECTED/CANCELLED | 유지 |
| execution_log | id(bigserial) | session CASCADE | idx (session,id) | level | 보존 기간 후 삭제(기본 30일) |
| skill_registry | id | — | UK (name, provider_scope) | — | 유지 |
| skill_execution | id | session/task SET NULL | — | LOADED/SUCCEEDED/FAILED | 유지 |
| file_reservation | id | project CASCADE | partial idx (released_at IS NULL) | expires_at/released_at | 해제 기록 유지 |
| file_activity | (session, path) | session CASCADE | idx (project,path) | — | CASCADE |
| conflict | id | project CASCADE | partial UK (project,kind,subject) WHERE OPEN | OPEN/RESOLVED/IGNORED | 유지 |
| token_usage | id(bigserial) | session SET NULL | UK source_ref; idx (project, recorded_at) | provenance | 유지 |
| audit_log | id(bigserial) | — | — | action | 유지 |
| app_setting | key | — | — | — | — |

## 이벤트 이력 vs 현재 상태 분리
- **현재 상태 테이블**은 화면·규칙 검사(lease, 전이, 의존성)에 사용 — 빠른 조회, 제약조건으로 무결성 보장.
- **event**는 타임라인·감사·재전송 중복 제거·외부 재처리를 위한 append-only 로그. 같은 트랜잭션에서 기록하므로 이중 쓰기 불일치가 없음.
- event에 FK를 두지 않은 이유: 대상 삭제/보존기간과 무관하게 이력을 남기고, 미래의 사용자 정의 이벤트 타입도 수용하기 위해.

## 보존 기간 (app_setting, 운영 중 변경 가능)
`retention.event.days=180`, `retention.execution_log.days=30`, 멱등성 레코드 7일. 매일 03:17 정리(`LivenessMonitor.retention`).

## 2단계 추가 (V4–V7)
| 테이블/컬럼 | 목적 |
|---|---|
| `principal.role` REVIEWER, `principal.status`(본인 설정) | 검토자 역할, 명시적 가용 상태 |
| `audit_log.role/project_id/task_id` | 누가·어떤 권한으로·어느 작업에서 |
| `task.owner_id/reviewer_id/risk/policy_overrides`, 상태 `VERIFYING` | 책임·위험도·작업별 정책 |
| `task_run` (UK task_id+attempt_no, partial UK RUNNING) | 실행 시도: 세션·모델·제어 수준·커밋·정책 스냅샷·예약·중단 요청/확인·재개 컨텍스트·principal |
| `verification` (source_ref UK, self_verified) | 검증 결과(관측/보고, 독립성) |
| `policy_version` (UK scope+project+version) | 전역/프로젝트 정책 버전 |
| `price_book`, `token_usage.run_id/principal_id/usage_kind/cost_amount/currency/price_id/cost_status`, `usage_settlement` | 가격표 버전·통화·비용 확실성·정산 |
| `dependency_change`, `provenance_source` | 의존성·라이선스, 참고 출처 등급 |
| `skill_registry.kind/version/content_hash/permissions/trust_status…`, `extension_history` | 스킬·플러그인·MCP·Hook 공급망 |
| `saved_view` (사용자별 기본 보기 partial UK) | 저장된 필터 |
마이그레이션은 모두 추가형(기존 행 유지): V5가 기존 `price.*` 설정을 가격표로 이관하고 기존 사용량은 UNPRICED로 둠. 운영 DB 적용 검증: 작업 50건, 레거시 lease 13건(다음 claim/start에서 시도 생성).
