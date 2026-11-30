# 16. 고도화(2단계): 실행 시도 · 검증 · 비용 통제 · 실제 중단 · 격리 · 출처

이 문서는 2026-11-30 고도화에서 **실제로 구현·검증된 것**만 기술합니다. 검증 근거: 백엔드 테스트 36건, E2E [14/14](reports/e2e-results.md) + [2단계 6/6](reports/e2e-phase2.md), [보안 리뷰](reports/security-review-phase2.md).

## 1. 중심 구조
```text
프로젝트 ─┬─ 작업(task: owner·reviewer·risk·type·policy_overrides·의존성·차단사유)
          │     └─ 실행 시도(task_run, 1..n, 덮어쓰지 않음: retry_of / resume_of)
          │           ├─ AI 세션(agent_session) · 도구 실행(execution_log, tool_calls)
          │           ├─ 기준/결과 커밋(base_commit → head_commit, branch, worktree)
          │           ├─ 정책 스냅샷(policy_refs, effective_policy) · 예산 예약(reserve_amount)
          │           ├─ 사용량·비용(token_usage.run_id, cost_status, price_id)
          │           └─ 검증(verification: TEST/BUILD/LINT/SECURITY_SCAN/ARTIFACT/REVIEW, OBSERVED|REPORTED, self_verified)
          ├─ 산출물·의존성 변경(dependency_change)·참고 출처(provenance_source)
          └─ 승인·감사(approval_request, audit_log: who·role·project·task)
```

## 2. 상태: 표시 단계 8개 ↔ 내부 상태
| 표시 | 내부 상태 | 의미 |
|---|---|---|
| 대기 | BACKLOG, READY, ASSIGNED | 실행 전 |
| 실행 중 | RUNNING | 실행 시도 진행 |
| 차단 | BLOCKED, WAITING_APPROVAL, WAITING_INPUT | 사람·외부 요인 대기 (중단·에스컬레이션 포함) |
| 검증 중 | **VERIFYING** (신규) | AI가 완료를 보고했고 필수 검사가 아직 관측되지 않음 |
| 검토 대기 | REVIEW | 사람 검토 필요 |
| 완료 / 실패 / 취소 | DONE / FAILED / CANCELLED | |

별도로 관리되는 4가지 근거(작업 상세 “상태 근거”): **AI 보고**(reported_summary, reported_progress) · **관측**(실행 시도 상태, 제어 확인, 세션 liveness) · **검증**(verification, OBSERVED만 인정) · **연결**(liveness + 마지막 신호).

### 완료 게이트
`complete_task`는 판정이 아니라 보고입니다. 체크리스트 완료 → 시도 COMPLETED → 정책 `completion[type]`의 필수 검사가 모두 **OBSERVED PASSED**이고 **실행 주체 자신이 아닌** 검증자(CI/collector 토큰 또는 사람)가 기록했을 때만 DONE. `requiresReview`/검토자 지정 시 사람의 REVIEW 판정 필요. 검사 실패 → READY(재작업, 실패 내용이 다음 행동). 운영자의 수동 DONE은 사유 필수 + 감사(`task.done.forced`).

기본(전역 정책 v2): FEATURE/BUGFIX/REFACTOR → TEST, SECURITY → TEST+SECURITY_SCAN, DOCS → ARTIFACT, 기타 → 체크리스트만. `acceptReported=false`, `allowSelfVerification=false`.

## 3. 비용·사용량
- 귀속: 프로젝트·작업·**실행 시도**·에이전트·보고 주체(principal)·공급자·모델, 소유자(owner) 기준 집계.
- `cost_status`: **UNPRICED**(가격 미상, 금액 null — 0으로 표시하지 않음) / **PROVISIONAL**(사용 시점에 유효한 가격표 버전으로 계산, `price_id`) / **REPORTED**(생산자가 금액 제공). 운영자가 입력하는 **정산액**(usage_settlement)은 잠정액과 나란히 표시.
- 통화: 기록마다 `currency`. 예산은 예산 통화의 금액만 합산하고 다른 통화·미가격 사용량은 “불확실”로 따로 표시.
- `usage_kind`: AI / COMPUTE(실행 환경 비용).
- 중복 방지: `source_ref` 유니크(재전송·재연결 시 1회만), 음수 값 거부.

## 4. 정책과 제한 (정책 버전 → 실행 시 스냅샷)
| 정책 | 적용 지점 | 강제 범위 |
|---|---|---|
| `budget` / `taskBudget` {amount,currency,warnPct,hard} | 시작 전 예약 검사(`BUDGET_EXCEEDED`), 사용량 기록 후 초과 시 실행 중 시도에 중단 요청 | 시작 거부: 모든 실행. 실행 중 중단: **제어 가능** 시도만 |
| `limits.runReserve` | 시작 시 예약, 종료 시 해제 | |
| `limits.maxConcurrentRuns` | 시작 전(`CONCURRENCY_LIMIT`) | 모든 실행 |
| `limits.maxAttempts` | 시작 전(`RETRY_LIMIT`) | 모든 실행 |
| `limits.maxRunSeconds`, `maxToolCalls` | 주기 점검 / 도구 호출 관측 시 중단 요청 | 제어 가능 시도 |
| `limits.failuresBeforeEscalation` | 연속 실패 시 BLOCKED + 소유자 배정 + 결정 요청 | |
| `models.allowed/byRisk/fallback` | 시작 전(`MODEL_NOT_ALLOWED`, 허용 목록·대체 모델 반환) | 모델이 알려진 경우 |
| `commandRules` | Claude Code PreToolUse(Bash): DENY→deny, ASK→ask | Claude Code Hook 세션 |

**초과 한계(정직한 고지)**: 이미 진행 중인 요청, 지연 보고되는 사용량, 다음 heartbeat(기본 30초, 설정 가능)까지의 간격 때문에 하드 예산을 넘을 수 있습니다. 관측 전용 세션은 중단을 강제할 수 없습니다. E2E P2에서 측정된 초과액은 표시됩니다.

## 5. 실제 중단 경로
| 실행 방식 | 제어 수준 | 중단 전달 | 확인(acknowledge) |
|---|---|---|---|
| `acc run` (Codex·Gemini·기타 CLI) | CONTROLLED | heartbeat 응답의 control.cancel → SIGTERM, 유예 후 SIGKILL | 세션 종료 관측 → 시도 CANCELLED |
| Claude Code Hook | CONTROLLED | PreToolUse/UserPromptSubmit에서 `continue:false` + deny | Hook이 `acknowledge_control` |
| Manual / Hook 미설치 | OBSERVE_ONLY | 기록만 (화면에 “강제 불가” 표시) | 세션 종료 시에만 |
작업 상태가 취소/중단으로 바뀌어도 **시도는 확인 전까지 RUNNING**으로 남고 “중단 요청됨”으로 표시됩니다. lease는 즉시 회수되어 중단된 에이전트의 추가 쓰기는 `LEASE_LOST`. 재개는 확인 전 `STOP_NOT_CONFIRMED`로 거부, 사람(소유자/운영자)만 가능.

## 6. 재개
`get_resume_context` / 재시도·재개 claim 응답의 `resumeContext`는 **기록에서 서버가 구성**합니다: 목표·완료 조건·필수 검사, 완료/잔여 체크리스트, 결정(ADR), 주의사항(차단·실패한 접근·검사 실패), 변경 파일, 시도 이력(커밋·모델·종료 사유), 최근 검증, 예산 잔여, 권한 범위(프로젝트·명령 규칙·한도·정책 버전). 요약 과정에서 이 항목이 빠지지 않으며 비밀값은 마스킹됩니다.

## 7. 프로젝트 격리
가시 프로젝트 집합(토큰 범위 → 비운영자 멤버십 → 레거시 무범위)을 모든 조회·검색·집계·단건·변경·도구·이벤트 수집·**SSE 팬아웃**에 서버측 적용. 전역에는 공통 규칙(GLOBAL 정책·GLOBAL 컨텍스트)만, 고객사 지식은 프로젝트 범위. 보관(ARCHIVED) 프로젝트는 운영 화면 집계에서 제외(명시적 선택 시 조회).

## 8. 출처·공급망
- 시도별 기준/결과 커밋(래퍼·Hook이 관측), 변경 파일, 산출물·PR 링크.
- `acc deps`: 기준 커밋 대비 매니페스트(package.json, requirements.txt, pom.xml, go.mod) 차이 → 의존성 추가/변경/삭제, 라이선스는 **로컬 설치 메타데이터에서 확인된 경우만** VERIFIED_LOCAL, 아니면 UNKNOWN.
- `record_source`: 참고 자료를 VERIFIED(사람) / AI_STATEMENT(에이전트 진술) / UNVERIFIABLE로 구분. AI 생성 코드의 학습 원천은 식별할 수 없으며 주장하지 않습니다.
- `acc scan-extensions`: 스킬·플러그인·MCP 서버·Hook을 내용 해시·버전·권한(허용 도구, env 변수 이름만)으로 인벤토리화. 내용이 바뀌면 신뢰 상태가 UNREVIEWED로 돌아가며, 승인(APPROVED/BLOCKED)은 운영자만.

## 9. 사람 중심 보드
종합 현황: 프로젝트별 실행·차단·검증·검토 수, 예산 사용률, 마지막 갱신 / 실행 중인 AI 시도(제어 수준·신호·실행 시간·비용·중단 요청) / 검토 부하(검토자별 대기 수 vs 정책 한도, 본인이 설정한 상태만 표시) / 최근 검증 / 다음 실행 예정·다음 행동 담당. 작업 목록: 8단계 필터, 내가 검토/내 소유, 위험도, **저장된 보기·사용자별 기본 보기**(적용 시 배너로 표시). 사람의 활동은 명시적 배정·본인이 설정한 상태·시스템 내 행동(감사 로그)으로만 표시하며 추정하지 않습니다.

## 10. 설정 방법 (요약)
1. Settings → 가격표: 모델별 단가·통화·버전·적용 시작일.
2. Settings → 정책 버전: 프로젝트 정책 게시(예: `{"budget":{"amount":50,"currency":"USD","warnPct":80,"hard":true},"limits":{"maxConcurrentRuns":2}}`).
3. Settings → 토큰: 에이전트는 **프로젝트 범위 AGENT 토큰**, CI는 **COLLECTOR 토큰**(독립 검증자), 검토자는 **HUMAN REVIEWER** + 프로젝트 멤버십.
4. 작업에 소유자·검토자·위험도 지정(운영자).
5. 실행: `acc run --provider codex --task KEY -- codex …` 또는 Claude Code Hook. 검증: CI에서 `acc verify --task KEY -- <test command>`.

## 11. 화면
| 종합 현황(실행 시도·예산·검토 부하·검증) | 작업 상세: 상태 근거·게이트·시도 | 비용·예산·정책·출처 |
|---|---|---|
| ![](screenshots/p2-overview.png) | ![](screenshots/p2-task-evidence-top.png) | ![](screenshots/p2-task-evidence-mid.png) |
| 정책 버전 | 비용 확실성·정산 | 스킬·MCP 공급망 |
| ![](screenshots/p2-policy.png) | ![](screenshots/p2-usage.png) | ![](screenshots/p2-supply.png) |
