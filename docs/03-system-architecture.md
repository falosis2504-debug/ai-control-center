# 03. 시스템 아키텍처

> 적용 Skill: `engineering:system-design` (요구사항 → 상위 설계 → 상세 → 확장성 → 트레이드오프). 주요 결정은 [ADR](adr/)에 기록.

## 1. 요구사항
**기능**: [02](02-functional-requirements.md) 참조.
**비기능**
| 항목 | 목표 | 설계 대응 |
|---|---|---|
| 규모 | 1~5인, 동시 세션 ~50, 이벤트 ~수십/초 | 단일 인스턴스 + PostgreSQL, 브로커 없음 |
| 지연 | UI 반영 < 1초 | 커밋 후 SSE 무효화 힌트 + 350ms 디바운스 재조회 |
| 에이전트 영향 | Hook < 0.2초, 서버 장애 시에도 에이전트 무중단 | 3초 타임아웃, 디스크 스풀, 항상 exit 0 |
| 정확성 | 관측되지 않은 상태를 정상으로 표시하지 않음 | provenance(OBSERVED/REPORTED/INFERRED), liveness 분리 |
| 내구성 | 재시작 후 상태 완전 복구 | 모든 상태는 DB, SSE는 힌트일 뿐 |
| 보안 | 내부망, 최소 권한 | 토큰 역할(OPERATOR/AGENT/VIEWER), 프로젝트 범위 토큰 |

**제약**: 소규모 팀, 기존 스택 없음 → 권장 스택(Spring Boot, Vue 3, PostgreSQL, Python 에이전트) 채택. MSA/K8s/Redis 미도입.

## 2. 논리 아키텍처
```text
 [Operator Browser: Vue 3 SPA]──REST /api/v1──┐      ┌── SSE /api/v1/stream (invalidation hints)
                                               ▼      │
 ┌──────────────────────── Control Plane (Spring Boot, 1 process) ───────────────────────┐
 │ AuthFilter(Bearer) → ApiController ─┬─ ProjectService   AgentService (agents/sessions) │
 │                                     ├─ TaskService (state machine, claim/lease/fencing)│
 │ ToolService (32 tools, one registry)┼─ ContextService (context, ADR, handoff, bundle)  │
 │ IngestService (standard events) ────┼─ ApprovalService  ConflictService  UsageService  │
 │ LivenessMonitor (scheduled)         └─ EventStore (append-only, dedup) → EventBus(SSE) │
 └───────────────────────────────┬───────────────────────────────────────────────────────┘
                                 │ JDBC (one transaction: state tables + event row)
                         [PostgreSQL 16]  (Flyway V1..V3)
                                 ▲
     REST /tools/* · /events     │ (Bearer AGENT token)
 ┌───────────────────────────────┴─────────────── each workstation ──────────────────────┐
 │ acc (Python, stdlib)                                                                    │
 │  ├─ hook claude   ← Claude Code hooks (stdin JSON)            [Native]                  │
 │  ├─ run --provider X -- cmd  ← Codex / Gemini / any CLI         [Wrapper]                │
 │  ├─ mcp           ← MCP client of any agent (stdio)             [Tool API]               │
 │  ├─ collect       → heartbeats, PID exit detection, spool replay [Collector]             │
 │  └─ session/task  ← humans or agents without hooks              [Manual]                 │
 │ ~/.acc/state (session map, by-pid map, spool)                                            │
 └──────────────────────────────── tmux / terminals / IDE ────────────────────────────────┘
```

## 3. 네트워크 구성도
```text
  Workstation A (Claude Code + acc) ─┐            ┌──────────── Server (Docker host) ───────────┐
  Workstation B (Codex via acc run) ─┼── HTTPS ──▶│ nginx :80/443 ─▶ app :8080 ─▶ db :5432      │
  Operator browser ──────────────────┘  (VPN /    │  (127.0.0.1 bound by default; TLS at nginx) │
                                         LAN)     │  volumes: acc-db, acc-data(bootstrap token) │
                                                  └─────────────────────────────────────────────┘
```
- 기본은 `127.0.0.1` 바인딩. 원격 접속은 VPN/사설망 + Nginx TLS 종단을 전제([11](11-deployment-guide.md)).
- 에이전트→서버 단방향(아웃바운드)만 필요. 서버는 에이전트에 접속하지 않음(원격 명령 실행 없음).

## 4. 핵심 데이터 흐름
1. **Hook 이벤트**: Claude Code → `acc hook claude` → 표준 이벤트 envelope(eventId) → `POST /events` → IngestService가 eventId advisory lock + 중복 검사 → 해당 Tool 핸들러 실행(동일 규칙) → 상태 테이블 + event 행 (한 트랜잭션) → 커밋 후 SSE 힌트 → UI 재조회.
2. **작업 수행**: `get_project_context`(예산형 번들) → `claim_task`(lease token) → `start_task` → `update_task_progress`(체크리스트 증거) → `complete_task`(체크리스트 완료 필수 / 검토 필요 시 REVIEW).
3. **장애**: 하트비트 없음 → LivenessMonitor: OK → STALE → UNKNOWN (작업 상태 불변) / lease 만료 → 재점유 가능(orphaned). Collector가 PID 소멸 관측 시 `session.ended(PROCESS_EXITED, OBSERVED)`.

## 5. 상세 설계 요점
- **상태 저장**: 현재 상태 테이블 + append-only `event` 동시 기록([ADR-0001](adr/0001-event-log-plus-state.md)).
- **동시성**: 작업 행 `SELECT … FOR UPDATE`, lease epoch 기반 fencing([ADR-0002](adr/0002-fencing-leases.md)), 프로젝트/작업/컨텍스트 낙관적 잠금(version).
- **단일 Tool 레지스트리**: REST와 MCP가 같은 정의 사용([ADR-0003](adr/0003-single-tool-registry.md)).
- **실시간**: SSE는 무효화 힌트만 전달, 재연결 시 전체 재조회([ADR-0005](adr/0005-sse-invalidation-hints.md)).
- **오류 처리**: 안정적 오류 코드([05](05-api-specification.md#오류-코드)), 이벤트별 accepted/duplicate/rejected 결과(배치 일부 실패 허용).

## 6. 트레이드오프
| 결정 | 얻은 것 | 대가 | 재검토 시점 |
|---|---|---|---|
| 단일 프로세스 + PG | 운영 단순, 트랜잭션 일관성 | 수평 확장 불가(SSE 인메모리) | 동시 운영자 >20 또는 이벤트 >500/s → PG LISTEN/NOTIFY 또는 Redis pub/sub |
| JDBC + SQL (JPA 미사용) | 쿼리 통제, 집계 성능 | 타입 안정성↓ (Map 반환) | 도메인 복잡도 증가 시 DTO 레코드화([ADR-0004](adr/0004-jdbc-over-jpa.md)) |
| Python stdlib 에이전트 | 의존성 0, 설치 간단 | 고성능 수집에 부적합 | 로그 tail 대량 수집 필요 시 Go collector |
| 협조적 파일 잠금 | 비침투적 | 외부 도구 편집은 막지 못함(감지만) | enforce 모드(PreToolUse ask) 확대 |
| 체크리스트 기반 진행률 | 근거 있는 수치 | 체크리스트 없는 작업은 “—” | — |

## 7. 성장 시 재검토 목록
- 이벤트 테이블 파티셔닝(월 단위) 및 보존 기간 단축
- 읽기 모델 캐시 / 집계 테이블 (현재는 요청 시 집계)
- 멀티 인스턴스 시 SSE 팬아웃, LivenessMonitor 리더 선출
- OIDC SSO, 감사 로그 외부 전송
