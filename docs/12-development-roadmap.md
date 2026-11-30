# 12. 단계별 구현 로드맵 및 체크리스트

이 프로젝트 자체의 진행은 Control Plane의 `ACC` 프로젝트(작업 ACC-1~ACC-10)로 관리했습니다(dogfooding).

| Phase | 전제조건 | 완료 기준 | 테스트 | 산출물 | 상태 |
|---|---|---|---|---|---|
| 0. 환경 분석·기획 | — | 환경/Skill 조사, Provider 비교, PRD, MVP 범위, 아키텍처 | 문서 리뷰 | docs 00–03, 06, 13 | ✅ |
| 1. 중앙 상태관리 MVP | Phase 0 | 프로젝트·에이전트·세션·작업·매핑·잔여·공유 컨텍스트·기본 UI·개입 요청 | 통합 17건 | backend, UI | ✅ |
| 2. 실행 환경 연동 | Phase 1 | Gateway(Tool API), Adapter(Claude Native), Wrapper, MCP, tmux 정보, Heartbeat, 실시간 동기화 | 어댑터 재생, MCP 스모크, E2E #1/#10 | agent/ | ✅ (Codex/Gemini 네이티브 제외) |
| 3. 협업·병렬 | Phase 2 | 의존성, Claim/Lease/Fencing, Worktree 감지, 충돌 감지, Handoff | E2E #6/#7 | — | ✅ (자동 배정·worktree 자동 생성 제외) |
| 4. UX/UI 고도화 | Phase 1 | 상세 화면, 칸반/테이블/의존성, 타임라인, 승인 센터, 접근성·반응형 | Playwright, axe | frontend/ | ✅ |
| 5. 운영 고도화 | Phase 2 | 토큰·비용, 장애 감지, 재배정, 백업/복구, 보안 검수, 통합 테스트, 원클릭 설치 | E2E 14/14, 설치/복구 검증 | deploy/, scripts/ | ✅ (Windows 미검증) |

## 다음 단계 (우선순위순)
1. **[사용자 승인 필요]** 실제 Claude Code 세션으로 Hook end-to-end 확인(쿼터 소모) — 보드의 승인 요청 참조
2. Codex/Gemini 네이티브 Hook 어댑터(실설치 PC에서 입력 JSON 캡처 후) — [06 §6](06-agent-integration.md)
3. “Gravity”가 Google Antigravity가 맞는지 확인 후 MCP 연동 안내 확정
4. 자동 배정 정책(우선순위·역할·가용 세션 기반), worktree 자동 생성 옵션
5. 스트림 티켓/HttpOnly 쿠키 인증, OIDC
6. 로그 기반(Log) 연동: Codex `~/.codex/sessions` 등 tail(문서 확인 후)
7. 부하 테스트 및 event 파티셔닝

## Phase 6. 통제·추적 고도화 (2026-11-30, 완료)
ACC-11 격리 결함 수정 · ACC-12 실행 시도/검증 게이트 · ACC-13 정책·가격·예산 · ACC-14 실제 중단·재개 · ACC-15 출처·공급망 · ACC-16 보드 UX · ACC-17 검증·보안 리뷰·문서. 각 작업은 보드에서 독립 검증(acc verify)으로 DONE 처리.
다음 후보: 공급자 사용량/과금 API 동기화(자격증명 필요), Codex/Gemini 네이티브 Hook(실설치 필요), CI 파이프라인 구성(저장소 원격 필요), OIDC, 작업별 worktree 자동 생성, 알림 채널(Slack/메일, 외부 발송 권한 필요).
