# 08. UI/UX 화면 설계 및 가이드라인

> `impeccable` Skill은 설치되어 있지 않아 자체 Product-UI 방법론으로 설계했고, 검수는 `design:accessibility-review` Skill로 수행했습니다([13](13-skill-routing.md)). 분류: **운영 관제 대시보드(Product UI)** — 홍보형 사이트 아님.

## 1. 설계 원칙 → 구현
| 원칙 | 구현 |
|---|---|
| 5초 안에 “진행 중 / 개입 필요” 구분 | 종합 현황 최상단 **Needs attention 배너** + 8개 KPI(클릭 시 필터된 목록), SNB의 My Actions 배지 |
| 정보 밀도 ↔ 가독성 | 34px 행 테이블 중심, 13px 본문, tabular-nums, 장식 카드·큰 여백·설명 문구 배제 |
| 색만으로 상태 구분 금지 | 모든 상태 배지 = **글리프 + 텍스트 + 색** (`frontend/src/meta.ts` 단일 정의) |
| 관측 ≠ 자기보고 ≠ 추정 | 진행률 출처 표기(체크리스트 n/m / self / —), 이벤트 provenance 배지, Manual 세션 경고 |
| 상태 확인 불가 ≠ 실패 | Liveness 배지(정상/하트비트 지연/상태 확인 불가/프로세스 종료)와 작업 상태 분리, orphaned 태그 |
| Stale 표시 | 상단 연결 표시(Live/Reconnecting/Offline + “stale since”), 40초 무응답 워치독 |
| 패널 | Left SNB 접기(`[`), Right Detail Panel 접기(`]`)/닫기(Esc), 1100px 이하 오버레이, 760px 이하 전체화면 |
| 테마 | 다크/라이트, 시스템 선호 초기값, 토큰 기반(`styles.css`) |
| 검색·키보드 | Ctrl+K / `/` 전역 검색, `g`+`o/p/t/a/w/m/e/s` 이동, 표에서 `j/k`·Enter |
| Skeleton / Empty | 모든 목록에 로딩 스켈레톤과 행동 안내형 빈 상태 |

참고 패턴(복제 아님): Linear(키보드·작업 테이블), GitLab(실행 상태), Grafana/Datadog(타임라인·관측), tmux(세션 그리드).

## 2. 정보 구조 (메뉴 ↔ 라우트)
| 메뉴(프롬프트 8.1) | 라우트 | 내용 |
|---|---|---|
| Overview: 종합 현황 / 최근 활동 | `/overview` | KPI, 프로젝트별 현재 작업, 다음 실행 예정, 개입 필요, 최근 완료, 최근 활동 |
| Projects: 목록 / 상세 / 마일스톤 | `/projects`, `/projects/:key` | 완료율·잔여·차단·승인·AI/세션·충돌·토큰, 상세의 작업 탭·세션 매핑·최근 변경 |
| Tasks: 전체 / 칸반 / 잔여 / 의존성 | `/tasks?view=table|kanban|deps&remaining=` | **같은 데이터**의 3개 뷰 + 필터(프로젝트·상태·우선순위·사람/AI·Provider·세션) |
| Agents: 목록 / 활성 세션 / 실행 이력 | `/agents?tab=` | 세션 표(프롬프트 8.4 컬럼), 행 선택 시 상세·로그·tmux 이동 명령 |
| Shared Workspace: 컨텍스트 / 의사결정 / 인수인계 / 산출물 (+AI 간 요청) | `/workspace?tab=` | 버전 이력, 신뢰도·위험 플래그, ADR 수락/반려 |
| My Actions | `/actions` | 승인 대기(빠른 승인/반려), 사람 담당, REVIEW, 차단·입력 대기, 재배정 필요, 충돌 |
| Observability: 로그 / 타임라인 / 오류 / 토큰·비용 (+충돌) | `/observability?tab=` | provenance 표기, 일시정지, 가격 미설정 시 n/a |
| Settings: Provider / Skill Registry / 실행 환경 / 보안 | `/settings?tab=` | Capability·검증 여부, Skill 실행 이력, 정책 값, 토큰 발급/폐기, 감사 로그 |

## 3. 화면
| 화면 | 스크린샷 |
|---|---|
| 종합 현황 (다크) | ![](screenshots/overview.png) |
| 작업 + 상세 패널 | ![](screenshots/task-panel.png) |
| 칸반 | ![](screenshots/tasks-kanban.png) |
| 세션 상세 | ![](screenshots/session-panel.png) |
| My Actions / 승인 패널 | ![](screenshots/actions.png) ![](screenshots/approval-panel.png) |
| 공유보드 / 토큰·비용 | ![](screenshots/workspace.png) ![](screenshots/usage.png) |
| 라이트 테마 | ![](screenshots/overview-light.png) |
| 모바일 | ![](screenshots/mobile-overview.png) ![](screenshots/mobile-task-panel.png) |
| 전역 검색 | ![](screenshots/search.png) |
(스크린샷은 개발 DB의 실제 데이터 — 이 프로젝트 자체의 작업 보드)

## 4. 접근성 감사 결과 (WCAG 2.1 AA, 2026-11-30)
**Summary**: 1차 발견 rule 5종(Serious) → 수정 후 **0**. 도구: 토큰 대비 계산 스크립트, axe-core 4 (15개 화면 × 2 테마), Playwright 키보드 스위트. 원자료: [reports/a11y-scan.json](reports/a11y-scan.json), [reports/contrast.txt](reports/contrast.txt).

| # | 문제 | WCAG | 심각도 | 조치 |
|---|---|---|---|---|
| 1 | 보조 텍스트 `fg-3`가 `bg-2` 위 4.40/4.28:1 | 1.4.3 | 🟡 Major | 다크 #8a91a3(5.22:1), 라이트 #606878(5.04:1) |
| 2 | 다크 테마 primary 버튼 흰 글자 2.8:1 | 1.4.3 | 🔴 Critical | 글자색을 배경 토큰으로(≈6.5:1) |
| 3 | 검색 버튼 aria-label이 보이는 텍스트와 불일치 | 2.5.3 | 🟡 Major | aria-label 제거, `aria-keyshortcuts` |
| 4 | 스크롤 가능한 표 영역에 키보드 포커스 불가 | 2.1.1 | 🟡 Major | `tabindex=0 role=region aria-label` |
| 5 | 모바일 터치 타깃 28px | 2.5.5(AAA) | 🟢 Minor | coarse pointer에서 40–44px |
| 6 | Skip link가 포커스 시에도 보이지 않음 | 2.4.1 | 🟢 Minor | 포커스 시 표시 |

키보드: Tab→표 행 도달 ✅, j/k 이동 ✅, Enter 상세 ✅, Esc 닫기 ✅, Ctrl+K 검색 포커스 ✅, g m 이동 ✅, 포커스 링 ✅.
남은 사항: 행 내부 인라인 키 링크(행 전체가 클릭 가능하므로 중복 경로), 실제 스크린리더(VoiceOver/NVDA) 테스트는 미수행.
