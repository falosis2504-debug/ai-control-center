# 14. 운영 매뉴얼

## 매일 보는 순서
1. **종합 현황** 상단 배너: 승인 대기 / 고아 작업 / 충돌 — 있으면 클릭.
2. **My Actions**: 승인(빠른 승인/반려 또는 옵션 선택), 사람 담당 작업, REVIEW(검토 후 DONE), 차단·입력 대기, 재배정 필요.
3. **Agents · Sessions**: Liveness가 ◐/◌/⏹ 인 세션 확인.

## 상태 해석
| 표시 | 의미 | 조치 |
|---|---|---|
| ● Live | 최근 신호 있음 | — |
| ◐ Heartbeat late | stale 임계 초과 | 대개 일시적. 지속되면 해당 PC/네트워크 확인 |
| ◌ State unknown | unknown 임계 초과 — **실패 아님** | 에이전트가 살아있을 수 있음. tmux 이동 명령으로 확인, 필요 시 작업 재배정 |
| ⏹ Process exited | Collector/Wrapper가 종료를 관측 | 작업이 orphaned면 재배정 |
| ✎ Manual 세션 | 자기보고 | 관측값이 아님을 감안 |
| 진행률 `self` | 에이전트 자기보고 | 체크리스트 없는 작업 — 체크리스트 추가 권장 |
| orphaned | 담당 세션 종료/lease 만료 | 상세 패널 → Unassign 또는 다른 에이전트가 claim |

## 자주 하는 작업
- **재배정**: 작업 상세 → Unassign / Assign to me, 또는 API `POST /tasks/{id}/reassign {assigneeType, assigneeId}`. 이전 lease는 즉시 무효(fencing).
- **충돌 처리**: Observability > 충돌 또는 My Actions → 당사자 세션 확인 → Mark resolved.
- **에이전트 토큰 발급/폐기**: Settings > 보안·토큰 (평문은 1회만 표시). 유출 의심 시 즉시 Revoke.
- **가격 설정(비용 표시)**: Settings > 실행 환경에 `price.<model>.input|output|cache_read|cache_write` (USD/1M tokens). 미설정 모델은 n/a로 남음.
- **임계값 조정**: `heartbeat.stale.seconds`(90), `heartbeat.unknown.seconds`(300), `lease.ttl.seconds`(900).
- **보존 기간**: `retention.event.days`(180), `retention.execution_log.days`(30).

## 장애 대응
| 증상 | 확인 | 해결 |
|---|---|---|
| 상단 Offline/Reconnecting | 서버 헬스 `GET /api/v1/health` | 서버 재기동. 화면 데이터는 stale로 간주 |
| 세션이 안 보임 | 해당 PC `~/.acc/state/hook-errors.log`, `acc whoami`, `ls ~/.acc/state/spool` | 연결 복구 후 `acc flush` |
| 세션 프로젝트 미매핑 | 프로젝트 `repo_path`와 세션 cwd | 프로젝트에 repo_path 설정, 또는 `ACC_PROJECT=KEY` |
| Hook 제거 | `acc uninstall-hooks claude` 또는 `install.sh --uninstall` | acc 항목만 제거됨 |
| DB 복구 | 서버 중지 | `scripts/restore.sh <dump>` |

## 에이전트 운영 수칙 (공유 컨텍스트에 pinned로 게시 권장)
작업 전 `get_project_context` → `claim_task` → 체크리스트 증거와 함께 `update_task_progress` → 끝나면 `complete_task`(검토 필요 시 사람 대기) → 결정은 `publish_decision` → 승인 필요 시 `request_human_approval` 후 `get_approval` 폴링 → 중단 시 `create_handoff`.

## 2단계 운영
- **검증 대기(VERIFYING)**: CI 또는 독립 토큰으로 `acc verify --task KEY -- <테스트>`. 실행한 에이전트 자신의 검증은 인정되지 않습니다.
- **검토**: 작업 상세 → “Accept (review)” / “Request changes”(사유는 감사됨).
- **예산 경고/초과**: 종합 현황 배너·프로젝트 예산 열. 하드 초과 시 새 시도 거부, 제어 가능한 시도는 중단됨. 관측 전용 시도는 “강제 불가” 표시 — 사람이 직접 중단해야 합니다.
- **중단·재개**: 작업 상세 “Stop attempt” → 실행 측 확인 후 시도 CANCELLED → “Resume”(사람) → 다음 claim이 재개 컨텍스트를 받음.
- **에스컬레이션**: 연속 실패 시 BLOCKED + 소유자 배정 + 결정 요청(My Actions). 시도 한도 상향은 작업 정책 오버라이드(운영자).
- **공급망**: 정기적으로 `acc scan-extensions` 실행(collector와 함께 권장), Settings → Skill·MCP 공급망에서 UNREVIEWED 항목 승인/차단.
- **정산**: 공급자 청구서를 Observability → 토큰 및 비용 → Settled에 입력해 잠정액과 비교.
