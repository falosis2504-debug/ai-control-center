# 02. 기능 목록 및 구현 우선순위

범례 — 상태: ✅ 구현·검증 / 🟡 부분 / ⬜ 미구현. 우선순위 P0(MVP 필수) ~ P2.

## 4.1 프로젝트 관리
| 기능 | P | 상태 | 구현 위치 |
|---|---|---|---|
| 등록/수정(낙관적 잠금) | P0 | ✅ | `ProjectService.create/update` (version 필수) |
| Repository/로컬 경로 연결, cwd → 프로젝트 자동 매핑 | P0 | ✅ | `ProjectService.byCwd` (최장 접두사) |
| 실행 환경 메타데이터 | P2 | 🟡 | `project.environment` jsonb (UI 편집 없음) |
| 작업 목록·잔여·완료율·차단 | P0 | ✅ | 프로젝트 목록/상세 집계 쿼리 |
| 목표·마일스톤 | P1 | ✅ | `project_milestone`, 상세 화면 표시 |
| 참여 AI·활성 세션·최근 변경 | P0 | ✅ | 상세 화면 세션 매핑·이벤트 |
| 토큰·비용 집계 | P1 | ✅ | `token_usage` 집계 |

## 4.2 AI Agent 관리
| 기능 | P | 상태 | 비고 |
|---|---|---|---|
| Provider와 Agent Instance 분리 | P0 | ✅ | `ai_provider` / `agent_instance` (provider+host+name 유일) |
| Host/PID/역할/모델/Tool/Skill | P0 | ✅ | |
| 활성 세션 수·현재 업무·마지막 Heartbeat | P0 | ✅ | |
| 토큰·비용·작업 이력 | P1 | ✅ | 할당 이력 `task_assignment` |
| Capability Registry | P1 | ✅ | `ai_provider.capabilities`, Settings > Provider |

## 4.3 세션 관리
| 기능 | P | 상태 |
|---|---|---|
| 내부/Provider Session ID, 부모/자식 | P0 | ✅ |
| tmux session/pane, cwd, git repo/branch/worktree | P0 | ✅ (Hook/Wrapper가 실측) |
| N:M 작업 매핑, 종료 후 이력 보존 | P0 | ✅ `task_session`(unlinked_at) |
| 현재 단계, 실행 로그, 사용 Skill, 산출물 | P0 | ✅ |
| tmux pane 직접 이동 | P2 | 🟡 이동 명령 복사 버튼 |

## 4.4 작업 관리
| 기능 | P | 상태 |
|---|---|---|
| 11개 상태 모델 + 전이 규칙 | P0 | ✅ `TaskStateMachine` |
| Agent/Session/Task 상태 분리 | P0 | ✅ (세션 status ≠ liveness ≠ task status) |
| 체크리스트 기반 진행률, 자기보고는 별도 표시 | P0 | ✅ `progress.source` |
| DONE은 체크리스트 완료 필수, requiresReview → 사람 검토 | P0 | ✅ |
| 선후행 의존성, 순환 방지, 완료 시 자동 READY | P0 | ✅ |
| 계획/실제 변경 파일, 테스트 결과, 수행 시간 | P0 | ✅ |

## 4.5 공유보드
| 기능 | P | 상태 |
|---|---|---|
| 범위(GLOBAL/PROJECT/TASK/SESSION), 종류, 버전 이력 | P0 | ✅ |
| 작성자·시간·버전·출처·신뢰도(HUMAN/AGENT) | P0 | ✅ |
| 인젝션 휴리스틱 플래그 + untrusted 래핑 | P0 | ✅ |
| 의사결정(ADR) PROPOSED/ACCEPTED | P0 | ✅ |
| AI 간 업무 요청(kind=REQUEST) | P1 | ✅ (컨텍스트 종류로 구현) |

## 4.6 인수인계
| 기능 | P | 상태 |
|---|---|---|
| 구조화 Handoff 패키지(목적/완료/잔여/결정/파일/Git/테스트/실패/다음 단계/참조/Skill) | P0 | ✅ |
| 생성 시 lease 해제·fencing, 수락 시 새 lease | P0 | ✅ |
| 전체 대화 미전달, 참조 기반 | P0 | ✅ |

## 4.7 충돌 방지
| 기능 | P | 상태 |
|---|---|---|
| Ownership/Claim/Lease/Heartbeat 갱신 | P0 | ✅ |
| Fencing token (epoch) | P0 | ✅ |
| 파일 예약(협조적, glob, all-or-nothing) | P1 | ✅ |
| 관측 편집 기반 FILE_OVERLAP / RESERVATION_VIOLATION | P1 | ✅ |
| 중복 작업 감지 | P1 | ✅ (정규화 제목 일치) |
| Git worktree 격리 | P2 | 🟡 worktree 감지·표시만, 자동 생성 없음 |
| 실패/중단 작업 재배정 + 멱등성 | P0 | ✅ (operator reassign, idempotencyKey) |
| 자동 배정 | P2 | ⬜ |

## 4.8 Human-in-the-Loop
| 기능 | P | 상태 |
|---|---|---|
| 사람 담당 작업 | P0 | ✅ (AI claim 거부) |
| 승인/결정/입력/API Key/권한/요구사항/리뷰/배포/중단·재개 요청 | P0 | ✅ (kind 9종) |
| My Actions 화면 | P0 | ✅ |
| AI의 자가 승인 금지 | P0 | ✅ `SELF_APPROVAL_FORBIDDEN` (AGENT 주체는 OPERATOR 역할도 불가) |

## 17. 수용 시나리오 ↔ 기능
| # | 시나리오 | 검증 |
|---|---|---|
| 1~14 | 프롬프트 17절 | `tests/e2e/scenarios.py` — 14/14 PASS ([결과](reports/e2e-results.md)) |
