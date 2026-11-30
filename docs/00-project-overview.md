# 00. 프로젝트 개요 — AI Control Center

여러 AI 실행 환경(Claude Code, Codex CLI, Gemini CLI, Antigravity 등)과 사람이 수행하는 업무를 **하나의 Control Plane**에서 추적·조율하는 시스템입니다. 작업 관리 도구가 아니라 실제 AI 실행 환경(Hook, Wrapper, MCP, Collector)과 연동되어 **관측된 사실**을 기준으로 상태를 보여줍니다.

## 무엇이 동작하는가 (2026-11-30 기준, 검증 완료)

| 영역 | 상태 | 근거 |
|---|---|---|
| Control Plane API (Spring Boot 3.5 / Java 21 / PostgreSQL 16) | 동작 | 통합 테스트 17건 통과 (`backend/src/test`) |
| 표준 이벤트 수집 (`POST /api/v1/events`, eventId 중복 제거) | 동작 | 통합 테스트, E2E #10 |
| 공통 Tool API = MCP Tool (32개) | 동작 | 공식 MCP 클라이언트로 검증 (`tests/e2e/mcp_smoke.py`) |
| Claude Code Native 연동 (Hook) | 동작 | 설치된 2.1 바이너리의 Hook 스키마 기준 재생 검증, E2E #1/#6/#7/#13 |
| 범용 Wrapper (`acc run`) — Codex/Gemini/기타 CLI | 동작 | tmux 내 실행, 종료코드 보고, E2E #1 |
| Collector (Heartbeat, 프로세스 종료 감지, 오프라인 스풀 재전송) | 동작 | SIGKILL 시나리오, E2E #10 |
| 관제 UI (Vue 3 + TS) | 동작 | Playwright 24개 화면, axe-core WCAG 2.1 AA 위반 0 |
| 원클릭 설치/제거 (`deploy/install.sh`) | 동작 | 임시 HOME에서 설치→Hook 동작→제거 후 설정 원복 확인 |
| Docker Compose 배포 (Postgres + App + Nginx) | 동작 | 이미지 빌드, 헬스체크, SSE 프록시 확인 |
| 백업/복구 스크립트 | 동작 | 복구 DB 행 수 일치 확인 |
| Windows 설치 스크립트 | **미검증** | Windows 환경 없음 |
| Codex/Gemini Native Hook 어댑터 | **미구현** | 공식 문서상 Hook 존재 확인, 실행 환경 미설치 |

전체 14개 수용 시나리오 결과: [`docs/reports/e2e-results.md`](reports/e2e-results.md) — **14/14 PASS**.

## 2단계 고도화 (2026-11-30, [16](16-phase2-controls.md))
| 영역 | 상태 | 근거 |
|---|---|---|
| 프로젝트 격리 결함 수정(조회·검색·SSE 포함) | 동작 | `ProjectIsolationTest`, E2E P5, 실서버 프로브 0건 누출 |
| 실행 시도·검증 게이트(VERIFYING)·소유자/검토자 | 동작 | `ControlPlaneIntegrationTest`, E2E P1 |
| 정책 버전·가격표·예산 예약/정산·동시실행/재시도/모델/도구/시간 제한·에스컬레이션 | 동작 | `PolicyCostControlTest` 8건, E2E P2 |
| 실제 중단(래퍼 프로세스 종료, Claude Hook continue:false)·재개 요약 | 동작 | E2E P2·P3·P4 |
| 출처·공급망(커밋, 의존성·라이선스, 출처 등급, 스킬/MCP 인벤토리·신뢰) | 동작 | E2E P1, 인벤토리 79건 |
| 보안 리뷰 5건 수정 | 완료 | [보고서](reports/security-review-phase2.md), `SecurityRegressionTest` |
| Codex/Gemini 네이티브 Hook, 공급자 사용량 API 자동 수집 | **미구현** | 실행 환경 미설치·자격증명 없음 |

## 저장소 구조

```text
backend/    Spring Boot Control Plane (REST, SSE, Tool registry, Flyway migrations, tests)
frontend/   Vue 3 + TypeScript 관제 UI (빌드 결과는 backend static 리소스로 포함)
agent/      Python 로컬 에이전트: acc CLI, Claude Code hook, wrapper, collector, MCP server
deploy/     install.sh / install.ps1, docker-compose.yml, nginx.conf
scripts/    restart-server.sh, backup.sh, restore.sh
tests/e2e/  14개 시나리오 러너, MCP 스모크, UI 스크린샷, 접근성 스캔
docs/       본 문서 세트 + ADR
```

## 빠른 시작

```bash
# 1) 서버 (Docker)
ACC_DB_PASSWORD=change-me docker compose -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml exec app cat /data/bootstrap-token   # 운영자 토큰
# 2) 브라우저: http://localhost:8080 → 토큰 입력 → Settings > Tokens 에서 에이전트 토큰 발급
# 3) 각 PC에서 에이전트 연결
./deploy/install.sh --url http://<server>:8080 --token-file ~/acc-agent-token --claude-hooks ask --mcp ask
```

자세한 내용: [11-deployment-guide](11-deployment-guide.md), 운영: [14-operation-manual](14-operation-manual.md).

## 문서 지도
[01 PRD](01-prd.md) · [02 기능 요구사항](02-functional-requirements.md) · [03 아키텍처](03-system-architecture.md) · [04 데이터 모델](04-data-model.md) · [05 API](05-api-specification.md) · [06 에이전트 연동](06-agent-integration.md) · [07 이벤트](07-event-schema.md) · [08 UI/UX](08-ui-ux-guidelines.md) · [09 보안](09-security-policy.md) · [10 테스트](10-testing-strategy.md) · [11 배포](11-deployment-guide.md) · [12 로드맵](12-development-roadmap.md) · [13 Skill 라우팅](13-skill-routing.md) · [14 운영](14-operation-manual.md) · [15 현황 조사](15-gap-analysis.md) · [16 2단계 통제](16-phase2-controls.md) · [ADR](adr/)
