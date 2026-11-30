# 10. 테스트 전략 및 결과

| 계층 | 도구 | 범위 | 결과 (2026-11-30) | 실행 |
|---|---|---|---|---|
| 통합(백엔드) | JUnit 5 + **실제 PostgreSQL 16**(zonky embedded) + Flyway | lease/fencing, takeover, 의존성·순환, 체크리스트·REVIEW, 승인 권한, ingest 멱등·순서, 컨텍스트 버전·마스킹·인젝션·예산, 예약/충돌, liveness, handoff, idempotencyKey, 낙관적 잠금, 중복 감지, 목록 쿼리, 키 해석 | **17/17 pass** | `cd backend && mvn test` |
| 읽기 모델 스모크 | 위와 동일 | UI가 쓰는 모든 조회 SQL 실행 | 포함(17건 중 1) | 〃 |
| 어댑터 | Hook 재생(실 스키마), MCP 공식 클라이언트 | Hook 7종, 오프라인 스풀, MCP 32 tools | pass | `tests/e2e/mcp_smoke.py` |
| E2E 수용 | Python 러너 + 실제 프로세스(acc hook/run/collect, SIGKILL, 서버 재시작) | 프롬프트 17절 14개 시나리오 | **14/14 pass** — [reports/e2e-results.md](reports/e2e-results.md) | 아래 |
| UI | Playwright | 24개 화면(다크/라이트/모바일), 콘솔 오류, Stale 표시 | pass(의도적으로 차단한 SSE 요청 오류 2건 제외) | `node tests/e2e/ui-screens.cjs` |
| 접근성 | axe-core + 대비 계산 + 키보드 | WCAG 2.1 AA | 위반 0 | `node tests/e2e/a11y-scan.cjs` |
| 배포 | Docker | 이미지 빌드, compose 기동, 헬스, SSE 프록시 | pass | [11](11-deployment-guide.md) |
| 설치 | 임시 HOME | 설치→Hook 동작→제거·원복 | pass | `deploy/install.sh` |
| 백업 | pg_dump/pg_restore | 행 수 일치 | pass | `scripts/backup.sh` |

```bash
.venv/bin/python tests/e2e/scenarios.py --operator-token-file .run/data/bootstrap-token \
  --acc $PWD/.venv/bin/acc --restart-cmd "$PWD/scripts/restart-server.sh --no-build" --out tests/e2e/out
```

## 개발 중 발견·수정된 결함 (테스트/도그푸딩으로 발견)
1. Java text block 결합 시 공백 소실로 SQL 오류 3건(`t.idWHERE`, `e.seqdesc`, `1=1ORDER`) → 수정 + 읽기 모델 스모크 테스트 추가
2. 좀비 프로세스를 생존으로 판단 → `/proc/<pid>/stat` 상태 검사
3. `record_skill_execution`이 작업 키(ACC-9)를 해석하지 않음 → 해석 + 회귀 테스트
4. 같은 에이전트의 두 세션 동시 편집이 충돌로 감지되지 않음 → 세션 기준 비교
5. 모바일에서 우선순위 문제로 숨김 클래스 미적용 → 레이아웃 폭 초과 수정
6. 운영자 토큰으로 에이전트 작업 수행(자가 승인 가능) → 에이전트 전용 토큰으로 전환
7. E2E 재실행 시 시나리오 2 실패: 이전 실행의 Hook 세션이 같은 에이전트(호스트 단위 식별)에 남아 단언이 과도하게 엄격 → 이번 실행 프로젝트로 한정 + 실행 종료 시 자기 세션 정리. 연속 2회 14/14 확인

## 미수행
실제 Claude Code 세션 중첩 실행(쿼터 소모, 승인 대기), Codex/Gemini 실설치 검증, Windows 설치, 스크린리더 실기 테스트, 부하 테스트.

## 2단계 결과 (2026-11-30)
| 계층 | 결과 |
|---|---|
| 백엔드 테스트 | **36/36** — ControlPlane 17, PolicyCostControl 8, SecurityRegression 5, ProjectIsolation 4, ReadModelSmoke 1, EventBusScope 1 (`mvn test` exit 0) |
| E2E (기존 14) | **14/14** — 완료 게이트에 맞게 시나리오 6·9 갱신(독립 CI 토큰으로 검증) |
| E2E 2단계 | **6/6** — [reports/e2e-phase2.md](reports/e2e-phase2.md) |
| UI | Playwright 2단계 화면, 콘솔 오류 0, 모바일 폭 390 |
| 운영 DB 마이그레이션 | V4–V7 기존 데이터에 적용, 레거시 lease 호환 확인 |
개발 중 발견·수정: 복구 스크립트가 파일을 비운 문제(쓰기 전 읽기), 오래된 surefire 결과를 성공으로 오인(이후 종료코드 확인), 깨진 빌드 후 이전 jar 재기동(스크립트가 실패하도록 수정), 확장 인벤토리 이름 충돌, 재개 시 이전 담당 유지, 보관 프로젝트가 집계를 부풀림, 기본 저장 보기 적용이 보이지 않음.
