# ADR-0008: 실행 시도(task_run)를 1급 엔터티로
- 상태: Accepted (2026-11-30)
- 맥락: 재시도·모델 교체·세션 재개 시 작업 행의 필드(test_result, changed_files, started_at)가 덮어써져 이력이 사라졌다. 비용·커밋·정책도 “어느 시도의 것인지” 귀속할 곳이 없었다.
- 결정: claim 시 시도 n+1 생성(작업당 RUNNING 1개, partial unique index), 이전 시도와 retry_of/resume_of로 연결, 정책 스냅샷·예산 예약·제어 수준을 시도에 기록. 종료는 정확히 한 번(조건부 UPDATE).
- 결과: 이력 보존, 비용·검증·커밋의 시도 단위 귀속. 기존 lease는 다음 claim/start에서 시도를 지연 생성(호환).
