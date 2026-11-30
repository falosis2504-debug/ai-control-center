# 07. 이벤트 및 상태 전이 규격

## 1. Envelope (schemaVersion 1.0)
```json
{
  "schemaVersion": "1.0",
  "eventId": "evt_6f1c…",            // 생산자 생성, 전역 유일 — 중복 제거 키
  "eventType": "task.progress.updated",
  "projectId": "prj_…", "agentId": "agt_…", "sessionId": "ses_…", "taskId": "tsk_…",
  "timestamp": "2026-11-30T02:31:04.123Z",   // 생산자 시각 (occurred_at)
  "source": "claude-code-hook",
  "provenance": "OBSERVED",           // OBSERVED | REPORTED | INFERRED
  "payload": {}
}
```
- `payload`의 필드는 대응 Tool 입력과 같습니다. `sessionId`를 모르는 오프라인 생산자는 `provider`+`providerSessionId`를 넣으면 서버가 해석합니다.
- 서버는 수신 시각(`received_at`)과 단조 증가 `seq`를 부여합니다.

## 2. 이벤트 타입
| 타입 | 생산자 | 처리 |
|---|---|---|
| agent.registered / agent.connected | 에이전트·서버 | `register_agent` / 하트비트 복구 시 서버 |
| agent.disconnected, session.stale | **서버만**(INFERRED) | LivenessMonitor |
| session.started / session.heartbeat / session.activity / session.ended | Hook·Wrapper·Collector | 세션 Tool |
| session.status.changed | 서버 | activity의 상태 변화 |
| task.created / assigned / started / progress.updated / blocked / completed / failed | 에이전트·서버 | 작업 Tool (lease 검사 동일) |
| task.reassigned, task.lease.expired, task.status.changed, task.updated | **서버만** | 운영자 재배정/만료/전이 |
| context.updated, decision.published | 에이전트 | 컨텍스트 Tool |
| skill.loaded, artifact.created, file.touched, token.usage | 에이전트 | 해당 Tool |
| approval.requested | 에이전트 | 요청 |
| approval.resolved | **사람만**(UI) | 생산자 전송 시 `NOT_INGESTIBLE` |
| handoff.created / handoff.accepted | 에이전트 | Handoff Tool |
| conflict.detected / conflict.resolved, file.reserved / file.released | 서버 | 충돌 서비스 |
| (그 외 미등록 타입) | — | 그대로 저장(전방 호환) |

## 3. 신뢰성 정책
| 문제 | 정책 |
|---|---|
| 중복 | `event_id` UNIQUE + 트랜잭션 내 `pg_advisory_xact_lock(hashtext(eventId))` → 동시 재전송도 1회만 처리, 결과 `duplicate` |
| 재전송 | 생산자는 실패 시 스풀 후 동일 eventId로 재전송(at-least-once) → 서버에서 exactly-once 효과 |
| 순서 역전 | 하트비트·활동 시각은 `greatest()`로 단조 증가, 과거 시각의 상태 변경은 무시. 종료된 세션의 늦은 activity 무시. 생산자 시계가 미래면 서버 시각으로 클램프 |
| 상태 규칙 위반 | 예: 완료된 작업에 progress → `rejected / INVALID_TRANSITION` (배치의 다른 이벤트는 계속 처리) |
| 재연결(UI) | SSE `Last-Event-ID`/재연결 후 전체 재조회 — SSE는 힌트일 뿐 상태 원천이 아님 |
| 상태 복구 | 모든 상태는 DB. 재시작 후 동일(E2E #11) |
| 스키마 버전 | 지원 목록(`1.0`) 외는 `rejected`. 하위 호환 필드 추가는 마이너, 의미 변경은 메이저 버전 + 병행 지원 |

## 4. 출처·신뢰도
| provenance | 의미 | 예 |
|---|---|---|
| OBSERVED | 실측 | Hook의 도구 호출, PID 소멸, transcript usage |
| REPORTED | 자기보고 | `update_task_progress.reportedProgress`, Manual 세션 |
| INFERRED | 서버 추론 | 하트비트 타임아웃, lease 만료 |
UI는 진행률 출처(CHECKLIST / SELF_REPORTED / NONE)와 이벤트 provenance를 항상 함께 표시합니다.

## 5. 작업 상태 전이
```mermaid
stateDiagram-v2
  [*] --> BACKLOG
  BACKLOG --> READY
  BACKLOG --> ASSIGNED
  READY --> ASSIGNED: claim / assign
  ASSIGNED --> RUNNING: start_task
  READY --> RUNNING
  RUNNING --> BLOCKED: report_blocker
  RUNNING --> WAITING_APPROVAL: request_human_approval
  RUNNING --> WAITING_INPUT: blocker kind=INPUT
  WAITING_APPROVAL --> RUNNING: approved (이전 상태로 복귀)
  WAITING_APPROVAL --> BLOCKED: rejected
  BLOCKED --> READY: 의존성 완료(자동) / 해소
  RUNNING --> VERIFYING: complete (필수 검사 미관측)
  VERIFYING --> REVIEW: 검사 관측됨 + 검토 필요
  VERIFYING --> DONE: 검사 관측됨
  VERIFYING --> READY: 검사 실패(재작업)
  RUNNING --> REVIEW: complete (requiresReview)
  REVIEW --> DONE: 사람만
  RUNNING --> DONE: complete (체크리스트 완료 필수)
  RUNNING --> FAILED: fail_task
  FAILED --> READY: 재시도
  DONE --> READY: 운영자 재오픈
  CANCELLED --> BACKLOG: 운영자
```
허용 전이 전체: `backend/.../TaskStateMachine.java`. 취소·재오픈은 운영자 전용.

## 6. 세션 상태와 Liveness (분리)
- **status**(수명주기): ACTIVE(작업 중) · IDLE(턴 종료, 사용자 대기) · WAITING_USER(권한/알림) · ENDED
- **liveness**(신호): OK · STALE(`heartbeat.stale.seconds` 초과) · UNKNOWN(`heartbeat.unknown.seconds` 초과, “상태 확인 불가”) · PROCESS_EXITED(관측)
- 하트비트 누락은 **작업을 실패시키지 않습니다.** lease가 만료되면 작업은 `orphaned`(재점유 가능)로 표시되고 운영자가 재배정하거나 다른 에이전트가 점유합니다.

## 7. 2단계 이벤트
`run.started`, `run.ended`, `run.cancel.requested`, `run.cancel.acknowledged`(OBSERVED), `run.git`, `verification.recorded`, `budget.warning`, `budget.exceeded`, `task.escalated`, `policy.published`, `policy.decision`(Hook의 deny/ask), `dependency.changed`, `extension.inventory`, `project.member.added/removed`. 실행 시도 상태: RUNNING / COMPLETED(완료 보고) / FAILED / CANCELLED(중단 확인) / ABANDONED(세션 종료·lease 만료·재배정) / HANDED_OFF / RELEASED.
