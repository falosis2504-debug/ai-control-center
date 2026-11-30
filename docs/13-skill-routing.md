# 13. Skill 탐색·적용 기록

## 1. 탐색 결과 (실행 환경, 2026-11-30)
- 전역: `~/.claude/skills` → `session-start-hook`, 동기화 스킬(docx/pdf/pptx/xlsx/docs/deep-research/skill-creator 등).
- 플러그인: `engineering:*`, `design:*`, `data:*`, `figma:*` 등. 프로젝트 단위 Skill 없음(신규 저장소).
- **미설치**: `pm-skills`, `impeccable`, `agent-orchestration`, `frontend-design`, `e2e-testing` (동일 이름/기능 없음).

## 2. 매핑 및 적용 이력
| 요청 Skill | 매핑 결과 | 적용 단계 | 실제 실행 | 결과 |
|---|---|---|---|---|
| pm-skills | 없음 → **자체 PRD 방법론** | Phase 0 | — (Skill 미실행) | [01-prd](01-prd.md) |
| impeccable | 없음 → **자체 Product-UI 방법론** | Phase 4 | — (Skill 미실행) | [08](08-ui-ux-guidelines.md) |
| system-architecture | `engineering:system-design` | Phase 0 | ✅ 실행 | [03](03-system-architecture.md) 구조(요구→설계→확장→트레이드오프) |
| agent-orchestration | 없음 → 자체 설계(lease/handoff/context bundle) | Phase 1–3 | — | [ADR-0002](adr/0002-fencing-leases.md) |
| frontend-design | 없음 → 자체 구현 | Phase 4 | — | frontend/ |
| ux-audit | `design:accessibility-review` | Phase 4 | ✅ 실행 | WCAG 위반 5→0 ([08 §4](08-ui-ux-guidelines.md)) |
| e2e-testing | 없음(`engineering:testing-strategy`는 계획용으로 판단해 미실행) → 자체 E2E 러너 | Phase 5 | — | 14/14 PASS |

실행한 Skill은 Control Plane의 `skill_execution`에도 기록되어 있습니다(Settings > Skill Registry > 실행 이력, 작업 ACC-1/ACC-9).

## 3. 정책
- 메타데이터(목록·설명)만 먼저 보고, 작업과 직접 관련된 Skill만 로드. 동일 역할 중복 적용 금지.
- 실행하지 않은 Skill은 실행했다고 기록하지 않음(위 표의 “—”).
- 에이전트 측 기록: Hook이 `Skill` 도구 호출을 관측하면 `skill.loaded(OBSERVED)`, 에이전트가 사유·결과를 `record_skill_execution`으로 보고(REPORTED).
- CLI별 Skill/슬래시 명령 차이는 Provider Adapter가 흡수(현재 Claude Code의 `Skill` 도구 관측만 구현).

## 4. 2단계 적용 기록
| 단계 | Skill | 실제 실행 | 결과 |
|---|---|---|---|
| 보안 검증 | `security-review` (설치됨) | ✅ (원격 없음 → 임시 로컬 ref로 phase-1 기준 diff) | 5건 발견·수정, 회귀 테스트 5건 |
| 제품·UX·구현 | pm-skills / impeccable 등 | — 미설치(재확인), 자체 방법론 | [16](16-phase2-controls.md) |
