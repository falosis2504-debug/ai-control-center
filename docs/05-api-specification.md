# 05. 공통 API 및 MCP 명세

- Base URL: `/api/v1` · JSON · UTF-8
- 인증: `Authorization: Bearer <token>` (SSE만 예외적으로 `?access_token=` 허용 — EventSource가 헤더를 못 보냄)
- **에이전트 Tool API = MCP Tool**: `POST /api/v1/tools/{name}` 과 `acc mcp`(stdio MCP 서버)가 **같은 레지스트리**를 사용합니다. 전체 Tool 입력 명세(자동 생성): [05-tool-reference.generated.md](05-tool-reference.generated.md)

## 인증·권한
| 역할 | 주체 | 가능 | 불가 |
|---|---|---|---|
| OPERATOR | HUMAN만 | 전체, 승인 처리, 토큰/설정, 재배정, 취소/재오픈, GLOBAL 컨텍스트, pinned 지정 | — |
| AGENT | AGENT/COLLECTOR | Tool 호출, 이벤트 전송, 프로젝트/작업 생성 | 승인 처리, REVIEW 완료, 보호된(pinned+HUMAN) 컨텍스트 수정, 토큰/설정 |
| VIEWER | 모두 | 조회 | 모든 쓰기 |
토큰에 `project_scope`가 있으면 해당 프로젝트만 접근(`PROJECT_FORBIDDEN`). 토큰은 SHA-256 해시로만 저장.

## Tool 목록 (32)
| 분류 | Tool |
|---|---|
| 식별 | `register_agent`, `register_session`, `send_heartbeat`, `close_session`, `report_activity` |
| 컨텍스트 | `get_project_context`(예산형 번들/델타), `read_shared_context`, `update_shared_context`, `publish_decision`, `publish_artifact` |
| 작업 | `get_project_tasks`, `list_remaining_tasks`, `get_available_tasks`, `get_task`, `create_task`, `claim_task`, `start_task`, `update_task_progress`, `report_blocker`, `complete_task`, `fail_task`, `release_task` |
| 사람 개입 | `request_human_approval`, `get_approval` |
| 인수인계 | `create_handoff`, `accept_handoff` |
| 충돌 | `reserve_files`, `release_files`, `check_files`, `record_file_activity` |
| 사용량 | `record_skill_execution`, `report_token_usage` |

프롬프트 7절의 21개 Tool은 모두 동일 이름으로 제공되며, 운영에 필요한 11개를 추가했습니다. 모든 변경 Tool은 선택적 `idempotencyKey`를 받으며 같은 키 재호출 시 저장된 응답을 반환합니다(응답 헤더 `Idempotent-Replayed: true`).

### 호출 예시
```bash
# 작업 점유 → 시작 → 증거 기반 진행 → 완료
curl -s -X POST $ACC/api/v1/tools/claim_task -H "Authorization: Bearer $T" -H 'Content-Type: application/json' \
  -d '{"taskId":"ACC-12","agentId":"agt_…","sessionId":"ses_…"}'
# => {"acquired":true,"leaseToken":"3.9f2c…","leaseExpiresAt":"…","task":{…}}
curl -s -X POST $ACC/api/v1/tools/update_task_progress … -d '{"taskId":"ACC-12","leaseToken":"3.9f2c…","checklistDone":["tests"],"evidence":"mvn test: 17 passed"}'
curl -s -X POST $ACC/api/v1/tools/complete_task … -d '{"taskId":"ACC-12","leaseToken":"3.9f2c…","testResult":{"passed":17}}'
```
MCP(Claude Code): `claude mcp add --scope user acc -- ~/.acc/bin/acc mcp` — `agentId/sessionId`는 생략 가능(부모 프로세스의 Hook 상태 또는 `ACC_*` 환경변수에서 자동 채움).

## 이벤트 수집
`POST /api/v1/events` — 단건, 배열, `{"events":[…]}` (최대 500). 응답은 이벤트별 `accepted | duplicate | rejected(+error)`. 규격은 [07](07-event-schema.md).

## UI/운영 REST
| Method | Path | 설명 |
|---|---|---|
| GET | `/health` | 무인증 헬스체크 |
| GET | `/me` | 현재 주체 |
| GET | `/stream` | SSE (`hello`, `change`, `ping`) |
| GET | `/overview` | 종합 현황 |
| GET | `/search?q=` | 전역 검색 |
| GET | `/events?after=&before=&projectId=&taskId=&sessionId=&type=&limit=` | 이벤트 타임라인 (`type`은 `task*` 접두 매칭) |
| GET/POST | `/projects` · GET/PATCH `/projects/{idOrKey}` | 프로젝트 (PATCH는 `version` 필수) |
| POST | `/projects/{id}/milestones` | 마일스톤 |
| GET | `/projects/{id}/context-bundle?taskId=&budgetChars=&since=` | 컨텍스트 번들 |
| GET/POST | `/tasks` (필터: projectId,status,remaining,assigneeType,assigneeId,priority,provider,sessionId,q) | 작업 |
| GET | `/tasks/graph?projectId=` | 의존성 간선 |
| GET/PATCH | `/tasks/{idOrKey}` | 상세/수정(`version`) |
| POST | `/tasks/{id}/transition` · `/reassign` · `/checklist` · `/dependencies` | 상태/재배정/체크리스트/의존성 |
| PATCH | `/checklist/{itemId}` | 체크 토글(증거) |
| GET/PUT | `/providers`, `/providers/{id}` | Provider·Capability |
| GET | `/agents`, `/sessions`, `/sessions/{id}` | 에이전트·세션 |
| GET/POST | `/contexts`, GET `/contexts/{id}`, `/contexts/{id}/versions/{v}` | 공유 컨텍스트 |
| GET/POST | `/decisions`, POST `/decisions/{id}/status` | ADR |
| GET | `/handoffs`, `/handoffs/{id}`, `/artifacts` | 인수인계·산출물 |
| GET | `/approvals`, `/approvals/{id}`; POST `/approvals/{id}/resolve` · `/cancel` | 승인 (resolve는 HUMAN OPERATOR만) |
| GET | `/my-actions` | 사용자 개입 목록 |
| GET | `/conflicts`, POST `/conflicts/{id}/resolve`, GET `/reservations` | 충돌·예약 |
| GET | `/logs`, `/usage?projectId=&days=`, `/skills`, `/skill-executions` | 관측 |
| GET/PUT | `/settings`, `/settings/{key}` | 운영 설정 |
| GET/POST/DELETE | `/tokens`, `/tokens/{id}` | 토큰 발급/폐기 (평문은 발급 시 1회만) |
| GET | `/audit`, `/humans` | 감사 로그, 사람 목록 |

## 오류 코드
본문: `{"error":{"code","message","details?"}}`
| HTTP | code | 의미 |
|---|---|---|
| 400 | `VALIDATION_ERROR` | 필수값/형식 오류 |
| 401 | `UNAUTHORIZED` | 토큰 없음/무효 |
| 403 | `FORBIDDEN`, `PROJECT_FORBIDDEN` | 역할/범위 부족 |
| 403 | `SELF_APPROVAL_FORBIDDEN` | AI/비운영자가 승인 처리 시도 |
| 403 | `REVIEW_REQUIRES_HUMAN` | REVIEW 작업을 AI가 완료 시도 |
| 403 | `CONTEXT_PROTECTED` | 사람이 고정한 컨텍스트를 AI가 수정 |
| 403 | `NOT_INGESTIBLE` | 사람 전용/파생 이벤트를 생산자가 전송 |
| 403 | `NOT_RECIPIENT` | 다른 에이전트에게 지정된 Handoff |
| 404 | `NOT_FOUND`, `UNKNOWN_TOOL` | 대상 없음 |
| 409 | `VERSION_CONFLICT`, `VERSION_REQUIRED` | 낙관적 잠금 충돌 |
| 409 | `ALREADY_CLAIMED`, `ASSIGNED_TO_HUMAN`, `NOT_CLAIMABLE` | 점유 불가 |
| 409 | `LEASE_REQUIRED`, `LEASE_LOST` | lease 없음/만료 후 탈취됨(fencing) |
| 409 | `DEPENDENCY_NOT_MET`, `DEPENDENCY_CYCLE` | 의존성 |
| 409 | `INVALID_TRANSITION`, `CHECKLIST_INCOMPLETE` | 상태 규칙 |
| 409 | `RESERVATION_CONFLICT` | 파일 예약 충돌 |
| 409 | `ALREADY_RESOLVED`, `HANDOFF_CLOSED`, `DUPLICATE_KEY`, `INTEGRITY_VIOLATION` | 기타 충돌 |
| 500 | `INTERNAL_ERROR` | 서버 로그 참조(내부 정보 비노출) |

## 2단계 추가 API
| Method | Path | 권한 |
|---|---|---|
| POST | `/tasks/{id}/cancel` · `/stop` · `/resume` · `/retry` | cancel/stop/resume: 운영자·소유자(사람), retry: 쓰기 |
| GET | `/tasks/{id}/resume-context`, `/tasks/{id}/provenance` | 프로젝트 가시성 |
| POST/GET | `/verifications`, `/verifications/recent` | REVIEW는 사람 검토자 |
| GET/POST | `/policies`, `/policies/effective` | 게시: 운영자 |
| GET/POST | `/prices`, POST `/usage/settlements` | 추가: 운영자 |
| GET | `/projects/{id}/budget` | 프로젝트 가시성 |
| GET/POST/DELETE | `/projects/{id}/members` | 변경: 운영자 |
| POST/GET | `/extensions/{id}/trust`, `/extensions/{id}/history` | 신뢰 변경: 운영자 |
| GET/POST/DELETE | `/views` | 본인 |
| PUT | `/me/status` | 본인 |
신규 Tool(MCP 동일): `get_run_control`, `acknowledge_control`, `get_resume_context`, `record_git`, `record_verification`, `record_dependencies`, `record_source`, `report_extensions` (총 40개, [자동 생성 명세](05-tool-reference.generated.md)).
신규 오류 코드: `BUDGET_EXCEEDED`, `CONCURRENCY_LIMIT`, `RETRY_LIMIT`, `MODEL_NOT_ALLOWED`, `VERIFICATION_REQUIRED`, `NO_ACTIVE_RUN`, `STOP_NOT_CONFIRMED`, `NOT_REVIEWER`.
