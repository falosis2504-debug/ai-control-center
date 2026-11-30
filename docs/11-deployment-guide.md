# 11. 설치 및 배포 가이드

## 1. 서버
### Docker Compose (권장)
```bash
export ACC_DB_PASSWORD='<strong-password>'          # 필수
docker compose -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml exec app cat /data/bootstrap-token   # 최초 운영자 토큰
open http://localhost:8080
```
구성: `db`(postgres:16, 볼륨 acc-db) · `app`(비루트 uid 10001, 볼륨 acc-data) · `proxy`(nginx, **127.0.0.1:8080**). 환경변수: `ACC_DB_PASSWORD`, `ACC_HTTP_PORT`(기본 8080), `ACC_BOOTSTRAP_TOKEN`(지정 시 파일 대신 사용).

### JAR 직접 실행
```bash
cd frontend && npm ci && npx vite build && cd ../backend && mvn -B package -DskipTests
ACC_DB_URL=jdbc:postgresql://localhost:5432/acc ACC_DB_USER=acc ACC_DB_PASSWORD=… ACC_DATA_DIR=/var/lib/acc \
  java -jar target/acc-control-plane.jar
```
| 변수 | 기본값 | 설명 |
|---|---|---|
| ACC_PORT | 8080 | HTTP 포트 |
| ACC_DB_URL / USER / PASSWORD | localhost/acc | PostgreSQL 14+ |
| ACC_DATA_DIR | ./data | bootstrap-token 저장 |
| ACC_BOOTSTRAP_TOKEN | (생성) | 최초 운영자 토큰 지정 |

### TLS
원격 접속 시 Nginx에 인증서를 추가하고 `listen 443 ssl;` + HTTP→HTTPS 리다이렉트. SSE 위치 블록(`proxy_buffering off`, `proxy_read_timeout 1h`) 유지. 가능하면 VPN/사설망에서만 노출.

### 업그레이드
`docker compose … up -d --build` — Flyway가 시작 시 마이그레이션. 사전 `scripts/backup.sh` 권장.

## 2. 워크스테이션 (원클릭)
| OS | 방법 | 지원 |
|---|---|---|
| Linux | `deploy/install.sh` | ✅ 검증 (systemd --user collector) |
| macOS | `deploy/install.sh` | 🟡 동일 스크립트, launchd collector (실기 미검증) |
| Windows | `deploy/install.ps1` | ⚠ 작성만, 미검증. WSL에서는 install.sh 사용 |

```bash
./deploy/install.sh --url https://acc.internal --token-file ~/acc-agent-token --claude-hooks ask --mcp ask --collector yes
./deploy/install.sh --uninstall [--purge]
```
수행: OS·의존성 감지 → `~/.acc/venv`에 에이전트 설치 → `config.json`(0600, 기존 파일 백업) → 연결 확인(실패 시 중단) → (동의 시) Claude Code Hook 병합·MCP 등록 → (선택) collector 서비스 → 도구 프로브. 모든 변경은 `~/.acc/install-manifest.json`에 기록되어 역순으로 롤백합니다. 사용자 settings.json은 덮어쓰지 않고 병합하며 타임스탬프 백업을 남깁니다.

Claude Code 외 CLI: `acc run --provider codex|gemini-cli|generic -- <command>`.

## 3. 백업·복구
```bash
ACC_PGURL=postgresql://acc:…@localhost:5432/acc KEEP=14 scripts/backup.sh /backups      # cron 일 1회 권장
ACC_PGURL=… scripts/restore.sh /backups/acc-20261130-030000.dump                        # 서버 중지 후
```
Compose 환경: `docker compose exec db pg_dump -U acc -Fc acc > acc.dump`.

## 4. 개발 환경
```bash
scripts/restart-server.sh            # 백엔드 빌드 + :8080 재시작 (로컬 PostgreSQL 필요)
cd frontend && npm run dev           # :5173, /api → :8080 프록시
python3 -m venv .venv && .venv/bin/pip install -e 'agent[mcp]'
```

## 5. 2단계 설정
- 마이그레이션 V4–V7은 시작 시 자동 적용(추가형). 적용 전 `scripts/backup.sh` 권장.
- 토큰 체계: 에이전트 = 프로젝트 범위 AGENT, CI = COLLECTOR(독립 검증자, `acc verify` 실행), 검토자 = HUMAN REVIEWER + 프로젝트 멤버십. 기존 무범위 에이전트 토큰은 모든 프로젝트를 보므로 재발급 권장.
- 가격표·정책은 UI(Settings)나 API로 등록. 가격이 없으면 비용은 “unpriced”로 남습니다.
- 래퍼 설정(`~/.acc/config.json`): `heartbeatSeconds`(중단 전달 지연 상한), `stopGraceSeconds`(SIGTERM 후 SIGKILL 유예), `timeoutSeconds`(Hook 네트워크 대기).
