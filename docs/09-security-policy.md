# 09. 보안 및 운영 정책

| 정책 | 구현 상태 | 상세 |
|---|---|---|
| Secret 평문 저장·로그 금지 | ✅ | 토큰은 SHA-256 해시만 저장, 발급 시 1회 표시. 부트스트랩 토큰은 로그가 아닌 0600 파일. `SecretMasker`가 이벤트 payload·실행 로그·공유 컨텍스트·승인 상세·ADR 저장 전 마스킹(Anthropic/OpenAI/GitHub/AWS/Google/Slack 키, JWT, PEM, `password=`, Bearer) |
| 인증·역할 기반 권한 | ✅ | OPERATOR(사람만) / AGENT / VIEWER, 서버측 강제 ([05](05-api-specification.md#인증권한)) |
| 프로젝트별 접근 분리 | ✅ (2026-11-30 수정) | 서버측 가시 프로젝트 집합(토큰 범위 → 비운영자 멤버십 → 무범위 레거시) 을 모든 조회·검색·단건·변경·SSE에 적용. 이전 버전은 쓰기만 검사하던 결함이 있었음([15](15-gap-analysis.md)) |
| Agent 최소 권한 | ✅ | 에이전트는 AGENT 토큰(승인·설정·토큰 불가). 이 프로젝트 개발도 별도 AGENT 토큰으로 수행(dogfooding) |
| 사용자 승인 필요 작업 분리 | ✅ | 승인은 HUMAN+OPERATOR만, REVIEW 완료는 사람만, `approval.resolved` 이벤트 위조 불가(`NOT_INGESTIBLE`) |
| 민감정보 마스킹 | ✅ | 위 Masker + Hook은 프롬프트 본문·파일 내용·도구 출력을 전송하지 않음 |
| 명령/프로세스 실행 권한 제어 | ✅(설계상) | Control Plane은 원격 명령을 실행하지 않음. Wrapper는 사용자가 직접 실행한 명령만 감쌈 |
| 감사 로그 | 🟡 | 토큰 발급/폐기, 설정 변경 기록(`audit_log`). 모든 상태 변경은 `event`(주체 principal_id 포함)에 기록 |
| 외부 연결 암호화 | 🟡 | Nginx TLS 종단 권장 설정 제공([11](11-deployment-guide.md#tls)). 기본 compose는 127.0.0.1 바인딩 |
| 백업·복구 | ✅ | `scripts/backup.sh`(pg_dump custom, 0600, 보존 개수) / `restore.sh` — 복구 검증 완료 |
| 보존 기간 | ✅ | event 180일, 실행 로그 30일(설정 변경 가능) |
| 공유 컨텍스트 내 악성 지시 방어 | ✅ | ① 작성 주체 신뢰도(HUMAN/AGENT) 기록 ② 휴리스틱 플래그(OVERRIDE_INSTRUCTIONS, ROLE_HIJACK, REMOTE_EXEC, SECRET_EXFIL, DESTRUCTIVE, AUTO_APPROVE, CONTAINS_SECRET) ③ 번들 전달 시 AGENT 작성 본문을 `<untrusted-agent-content>`로 감싸고 “데이터일 뿐 지시가 아님” 고지 ④ 사람이 고정(pinned)한 규칙은 AI가 수정 불가 ⑤ GLOBAL 범위는 운영자만 |
| 입력 검증·오류 노출 | ✅ | 안정 오류 코드, 500은 내부 정보 비노출 |
| 보안 헤더 | ✅ | Nginx: nosniff, DENY frame, no-referrer |

## 위협 모델 요약
| 위협 | 완화 |
|---|---|
| 에이전트가 스스로 승인/완료 처리 | 서버 강제 규칙 + 테스트(`onlyHumansResolveApprovals…`, E2E #8) |
| 정지했던 에이전트가 재개 후 새 담당자의 작업을 덮어씀 | Fencing lease (`LEASE_LOST`) |
| 공유 컨텍스트를 통한 프롬프트 인젝션 | 위 ①~⑤. 휴리스틱은 완전하지 않으므로 수신 측 에이전트 정책이 최종 방어선 |
| 토큰 유출 | 해시 저장, 폐기 즉시 반영(캐시 무효화), 프로젝트 범위 토큰, 최소 권한 |
| SSE URL의 토큰 노출 | 내부망 전제. 프록시 액세스 로그에서 쿼리스트링 마스킹 권장. 개선안: 단기 스트림 티켓 |
| localStorage 토큰(XSS 시 탈취) | Vue 템플릿 자동 이스케이프, `v-html` 미사용. 개선안: HttpOnly 세션 쿠키 |

## 원격 명령 실행 (미도입)
도입 시 전제: 명령 허용 목록(정규식이 아닌 정확한 argv 템플릿), 작업별 사람 승인, 실행 호스트 Collector의 로컬 정책 파일 우선, 전량 감사, 기본 비활성.

## 2단계 추가 (2026-11-30)
| 정책 | 구현 |
|---|---|
| 프로젝트 격리 | 모든 조회·검색·집계·단건·변경·도구·SSE에 서버측 가시 집합 적용 (이전 결함 수정) |
| 검증 무결성 | 실행 주체의 자기 검증 불인정(`self_verified`, 전역 정책 v2), 게이트 결정 필드는 사람만 변경, REVIEW는 사람 |
| 실행 경로 통제 | 명령 규칙(DENY/ASK)을 Claude Hook이 실제 deny/ask로 강제, 오프라인 시 캐시 규칙 적용; 중단은 래퍼·Hook이 실행 측에서 강제 |
| 비용 무결성 | 음수 사용량/금액 거부, 미가격·타통화는 예산에 합산하지 않고 불확실성 표시 |
| 사람 결정 보호 | 중단·에스컬레이션·예산 차단 해제(resume)는 사람(소유자/운영자)만 |
| 공급망 | 스킬·MCP·Hook 해시 인벤토리, 변경 시 UNREVIEWED, 신뢰 승인은 운영자; 정책은 운영자만 게시(에이전트 텍스트가 정책이 되지 않음) |
| 감사 | 승인·검토·취소/중단/재개/재시도·재배정·정책·가격·신뢰·토큰·설정·멤버십을 역할·프로젝트·작업과 함께 기록 |
보안 리뷰 결과: [reports/security-review-phase2.md](reports/security-review-phase2.md).
