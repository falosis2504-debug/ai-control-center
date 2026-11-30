# 06. AI Provider 연동

원칙: Provider들이 같은 Hook/세션 조회 기능을 제공한다고 가정하지 않는다. **실제로 확인한 범위**만 해당 수준으로 표기하고, 확인하지 못한 내부 세션 정보에는 접근하지 않는다.

## 1. 연동 가능성 비교표

| Provider | 공식 문서상 연동점 (2026-11 확인) | 이 환경 설치 여부 | 현재 연동 수준 | 검증 내용 |
|---|---|---|---|---|
| **Claude Code** 2.1 | Hooks(SessionStart, UserPromptSubmit, Pre/PostToolUse, Notification, Stop, SubagentStop, PreCompact, SessionEnd), MCP, transcript JSONL | ✅ | **Native** | 설치된 바이너리에서 Hook 입력 스키마 추출 · 실제 transcript에서 usage 구조 확인 · 어댑터에 동일 형식 재생(E2E). 실 세션 중첩 실행은 **승인 대기**(쿼터 소모) |
| **OpenAI Codex CLI** | Hooks(`~/.codex/hooks.json`/`config.toml`, 신뢰된 프로젝트만, `/hooks` 검토), `notify`(사용자 config만), MCP 클라이언트 | ❌ | **Wrapper** (+MCP) | `acc run --provider codex`를 실제 자식 프로세스로 검증. 네이티브 Hook 어댑터 미작성 |
| **Gemini CLI** (v0.26+) | `settings.json` Hooks(SessionStart, BeforeTool[exit 2 차단], AfterTool …), MCP | ❌ | **Wrapper** (+MCP) | 위와 동일. Claude 어댑터와 구조가 유사해 포팅 비용 낮음 |
| **Gravity** (Google Antigravity로 **가정**, 확인 필요) | IDE/CLI 모두 MCP 설정 문서화, Hooks 문서 페이지 존재(내용 미확인), SDK 수명주기 Hook | ❌ | **Manual** (+MCP, CLI 있으면 Wrapper) | 미검증 |
| 기타 CLI | — | — | **Wrapper** | `acc run --provider generic` |
| 사람 | — | — | **Manual** | UI / `acc task …` |

수준 정의: Native(공식 Hook/API) · Wrapper(실행 래퍼, 프로세스 사실 관측) · Log(로그 tail — 미구현) · Manual(자기 등록) · Unsupported. UI의 Settings > Provider와 세션 배지에 같은 값이 표시되며(데이터: `ai_provider`, 마이그레이션 V2/V3), 미검증 Provider는 `unverified`로 표시됩니다.

출처: [Codex hooks](https://developers.openai.com/codex/hooks), [Codex advanced config](https://developers.openai.com/codex/config-advanced), [Gemini CLI hooks reference](https://geminicli.com/docs/hooks/reference/), [Gemini CLI hooks](https://geminicli.com/docs/hooks/), [Google Developers Blog – Gemini CLI hooks](https://developers.googleblog.com/en/tailor-gemini-cli-to-your-workflow-with-hooks/), [Antigravity IDE MCP](https://www.antigravity.google/docs/ide/mcp), [Antigravity CLI MCP](https://www.antigravity.google/docs/cli/mcp).

## 2. Claude Code Native 어댑터 (`acc hook claude`)
설치: `acc install-hooks claude [--scope user|project]` (settings.json 백업 후 병합, 사용자 Hook 보존) · 제거: `acc uninstall-hooks claude` (acc 항목만 제거).

| Hook | 전송 이벤트 | 내용 |
|---|---|---|
| SessionStart | `session.started` | provider+session_id로 세션 등록/재개, cwd→프로젝트 매핑, git/tmux, Claude 프로세스 PID. 선택: `injectContext=true`면 `additionalContext`로 작업 브리핑 주입 |
| UserPromptSubmit | `session.activity` ACTIVE | **프롬프트 본문은 전송하지 않음** |
| PreToolUse | `skill.loaded`(Skill 도구, OBSERVED) | 선택: `enforceReservations=true`면 Edit/Write 전 충돌 시 `permissionDecision: ask` |
| PostToolUse | `session.activity`(요약 1줄), Edit/Write는 `file.touched` | 파일 내용·도구 출력은 전송하지 않음 |
| Notification | `session.activity` WAITING_USER | 권한 요청 등 사용자 대기 |
| Stop / SubagentStop / PreCompact | `session.activity` IDLE, `token.usage` | transcript를 오프셋부터 증분 파싱, `message.id`로 중복 제거 |
| SessionEnd | `token.usage`, `session.ended` | reason 그대로 기록 |

안전장치: HTTP 타임아웃 3초, 실패 시 `~/.acc/state/spool`에 저장 후 재전송(eventId로 중복 제거), 예외는 `hook-errors.log`에만 기록하고 **항상 exit 0**.

## 3. Wrapper (`acc run`)
```bash
acc run --provider codex --project ACC --task ACC-12 -- codex "implement the endpoint"
```
- 세션 등록(WRAPPER) → 자식에 `ACC_SESSION_ID/ACC_AGENT_ID/ACC_TASK_ID/ACC_LEASE_TOKEN` 전달 → 30초 하트비트(processAlive) → 실제 종료코드로 `session.ended`.
- `--task`: 작업 점유+시작. 종료 시 자동 완료하지 않음(증거 없음). `--release-on-exit`로 반납 가능.
- 출력은 읽지 않음(프라이버시·토큰). 자식 에이전트가 MCP로 `acc mcp`를 쓰면 같은 세션으로 보고됨.

## 4. Collector (`acc collect`)
로컬 상태 파일의 세션마다: PID 생존 → 하트비트, 소멸(좀비 포함) → `session.ended(PROCESS_EXITED, OBSERVED)`. 스풀 재전송. 설치 스크립트가 systemd --user / launchd 등록 가능.

## 5. MCP (`acc mcp`)
도구 정의를 `GET /tools`에서 받아 그대로 노출(드리프트 없음). mcp 1.x/2.x 모두 지원. `agentId/sessionId` 자동 채움: `ACC_*` 환경변수 → 부모 프로세스 PID의 Hook 상태(`state/by-pid`).

## 6. Codex / Gemini 네이티브화 가이드 (다음 단계)
1. 실 설치 환경에서 Hook 입력 JSON을 캡처(`cat > /tmp/x.json`)해 필드 확인.
2. `agent/acc/hooks_claude.py`를 복제해 이벤트 매핑만 교체(`hooks_codex.py` / `hooks_gemini.py`).
3. `acc install-hooks codex|gemini` 추가(각 설정 파일 백업·병합).
4. Provider 레코드를 NATIVE/verified=true로 갱신(검증 근거를 verification_note에 기록).

## 7. 어댑터 능력 매트릭스 (2단계, DB `ai_provider.capabilities.matrix`)
| Provider | 상태 조회 | 사용량 | 작업 시작 | 중단 | 재개 | 결과·변경 수집 |
|---|---|---|---|---|---|---|
| Claude Code (Hook) | 실시간 | 실시간(transcript) | 미지원(사용자 시작 / `acc run`) | 실시간(`continue:false`) | 사용자(재개 컨텍스트) | 실시간(편집 파일, Stop 시 head) |
| Codex / Gemini / 기타 (`acc run`) | 주기(heartbeat·종료코드) | 사용자/도구 보고 | 실시간(`acc run --task`) | 실시간(프로세스 종료) | 사용자 | 주기(base/head 커밋), `acc verify` |
| Gravity(Antigravity 가정) | 사용자 등록 | 사용자 | 미지원 | 미지원(관측 전용) | 사용자 | 사용자 |
공급자의 사용량·과금 API 자동 동기화는 자격증명이 없어 구현하지 않았습니다(“주기적 동기화” 미지원). 정산액은 운영자가 입력합니다.
