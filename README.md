# AI 제어 센터

여러 컴퓨터에서 실행하는 AI 세션과 프로젝트별 작업을 한 화면에서 확인하고 제어합니다. 로컬 수집기가 실행 중인 CLI를 찾아 등록합니다. 훅과 래퍼를 연결하면 작업, 도구 호출, 사용량도 함께 추적할 수 있습니다.

## 실행

저장소 루트에서 아래 명령을 실행합니다. Bash 또는 Zsh에서 데이터베이스 비밀번호를 입력하세요. 기존 설치를 갱신할 때는 기존 비밀번호를 사용합니다.

```bash
read -rs ACC_DB_PASSWORD
export ACC_DB_PASSWORD
docker compose -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml exec app cat /data/bootstrap-token
```

브라우저에서 [로컬 제어 센터](http://localhost:8080)에 접속해 출력된 토큰으로 로그인합니다. **설정 → 보안 · 토큰**에서 로컬 수집기용 토큰을 발급하고, AI가 실행 중인 컴퓨터에 수집기를 설치합니다. 비밀번호와 데이터 볼륨은 다음 실행을 위해 보관하세요.

- [전체 메뉴와 로컬 세션 제어 가이드](docs/user-guide.md)
- [배포·설치·롤백](docs/11-deployment-guide.md)
- [프로젝트 개요 및 기술 문서](docs/00-project-overview.md)

서버는 Spring Boot 3.5·Java 21·PostgreSQL 16, 웹 화면은 Vue 3·TypeScript, 로컬 수집기는 Python 3.9 이상을 사용합니다.
