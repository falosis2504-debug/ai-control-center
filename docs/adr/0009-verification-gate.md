# ADR-0009: 완료 게이트 — 관측된, 독립적인 검증만 인정
- 상태: Accepted (보안 리뷰 반영)
- 결정: AI의 complete는 VERIFYING으로. 작업 유형별 필수 검사(정책)는 OBSERVED PASSED + 실행 주체가 아닌 검증자(self_verified=false)일 때만 충족. REVIEW는 사람. 유형·검토 필요 여부·완료 조건은 사람만 변경.
- 결과: “AI가 완료라고 말함”과 “검증됨”이 구조적으로 분리. 대가: CI/collector 토큰 또는 사람이 검증해야 함(프로젝트 정책으로 self-verification 명시 허용 가능, 감사됨).
