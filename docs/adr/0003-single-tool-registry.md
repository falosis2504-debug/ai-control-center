# ADR-0003: REST와 MCP가 하나의 Tool 레지스트리를 공유
- 상태: Accepted
- 결정: 서버의 `ToolService`에 Tool 이름·설명·JSON Schema·핸들러를 한 번만 정의. `GET /tools`로 노출하고, `acc mcp`는 이를 그대로 MCP Tool로 프록시. 이벤트 수집도 이벤트 타입을 같은 핸들러에 매핑.
- 결과: Provider와 무관하게 동일한 검증·오류 코드·lease 규칙. 문서도 레지스트리에서 생성(`scripts/gen-tool-docs.py`). 신규 Provider 추가 시 코어 변경 없음.
