# ADR-0006: 출처(provenance) 표기와 Liveness 분리, 하트비트 누락은 실패가 아님
- 상태: Accepted
- 결정: 이벤트·토큰·Skill 기록에 OBSERVED/REPORTED/INFERRED. 진행률은 체크리스트(증거) 기반, 자기보고는 별도 표기. 세션 status(수명주기)와 liveness(신호)를 분리하고 STALE→UNKNOWN은 작업 상태를 바꾸지 않음. 비용은 가격 설정이 있을 때만 계산.
- 결과: “연결되지 않은 AI를 가상 데이터로 표시하지 않음” 요구를 구조적으로 충족(E2E #12).
