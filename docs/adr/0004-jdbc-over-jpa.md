# ADR-0004: JPA 대신 JdbcClient + 명시적 SQL
- 상태: Accepted
- 맥락: 화면 대부분이 집계·조인 중심이며 `FOR UPDATE`, `ON CONFLICT`, advisory lock, jsonb, partial unique index 등 PostgreSQL 기능을 적극 사용.
- 결정: Spring `JdbcClient`, camelCase Map 읽기 모델.
- 결과: 쿼리 통제와 성능. 대가: 컴파일 타임 타입 안정성 감소 → 모든 읽기 모델을 실행하는 스모크 테스트로 보완(실제로 SQL 조립 결함 3건을 잡음).
