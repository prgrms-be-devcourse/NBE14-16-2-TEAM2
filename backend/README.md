# 햇지 백엔드

Java 21, Spring Boot 4.2, MySQL 8.4를 씁니다. 작업과 승인 같은 기능은 아직 없습니다.

## 처음 실행하기

Java 21과 Docker Desktop이 필요합니다.

**1. 환경 변수 만들기** (레포 루트에서)

```bash
cp .env.example .env
```

`.env`의 `DB_PASSWORD`와 `DB_ROOT_PASSWORD`에 로컬에서만 쓸 값을 채웁니다.

**2. DB 켜기** (레포 루트에서)

```bash
docker compose -f infra/docker-compose.yml --env-file .env up -d --wait
```

**3. API 실행하기** (`backend` 폴더에서)

```bash
./gradlew :api:bootRun
```

**4. 워커 실행하기** (`backend` 폴더에서, 다른 터미널)

```bash
./gradlew :worker:bootRun
```

테이블은 API나 워커를 처음 실행할 때 자동으로 만들어집니다.

**5. 연결 확인하기**

```bash
curl -X POST http://localhost:8080/api/dev/sample-jobs
```

1~2초 뒤 워커 터미널에 `Sample job done`이 나오면 API, DB, 워커가 모두 연결된 것입니다.

### 자주 막히는 곳

- **포트가 이미 사용 중:** `.env`의 `API_PORT`나 `DB_PORT`를 바꿉니다.
- **IntelliJ에서 실행 버튼으로 API를 켤 때:** 실행 설정의 Active profiles에 `local`을 넣습니다. 넣지 않으면 모든 요청이 401로 막힙니다.
- **`.env`의 DB 비밀번호를 나중에 바꿨을 때:** 이미 만들어진 DB에는 적용되지 않습니다. DB를 새로 만들어야 합니다.

## 모듈

의존은 아래 방향으로만 합니다: `api`, `worker` → `agent-core` → `common`

| 모듈 | 하는 일 |
| --- | --- |
| `common` | 공통 엔티티, 오류 형식, 테이블 SQL, DB 설정. 바꿀 때는 팀과 맞춥니다. |
| `agent-core` | 에이전트, 작업과 승인, 웹 읽기. `api`와 `worker`가 함께 씁니다. |
| `api` | REST API와 인증. 오래 걸리는 일은 큐에 등록만 합니다. |
| `worker` | 큐에 있는 작업과 예약 실행을 처리합니다. |

## 파트별 폴더

| 파트 | 폴더 | 내용 |
| --- | --- | --- |
| A | `agent-core`의 `com.hedge.agent`, `com.hedge.device`, `com.hedge.user`, `api`의 `com.hedge.api.auth`, `com.hedge.api.settings` | 에이전트 루프, 도구 네 개의 규격, 검색, 기기, 회원가입과 로그인, 알림 설정 |
| B | `agent-core`의 `com.hedge.task`, `com.hedge.browser`, `worker` | 작업, 승인, 폰에 보낼 명령, 큐 처리 |
| C | `agent-core`의 `com.hedge.web` | 공개 페이지 읽기, 지켜보기 |
| 정하는 중 | `api`의 `com.hedge.api.site` (새로 만들기) | 사이트 API |

컨트롤러는 `api`의 `com.hedge.api.<기능>`에 둡니다.

## 함께 지킬 것

- **사용자 ID:** 컨트롤러에서 `@AuthenticationPrincipal Long userId`로 받습니다. 요청 본문의 ID는 믿지 않습니다. `local` 프로필에서는 항상 임시 사용자 1번입니다.
- **로그인:** `local`이 아닌 환경에서는 `Authorization: Bearer {accessToken}` 헤더가 있어야 합니다. 토큰은 7일 동안 유효합니다. `local` 프로필에서도 회원가입과 로그인을 호출할 수 있지만, 토큰은 검사하지 않습니다.
- **기기 ID:** `local` 프로필에는 임시 사용자의 테스트 기기 1번이 있습니다. 앱 없이 시험할 때 `Device-Id: 1` 헤더를 보냅니다.
- **오류:** 기능별로 `ErrorCode` enum을 만들고 `BusinessException`을 던집니다. 응답 형식은 자동으로 맞춰집니다. 성공 응답은 DTO를 그대로 반환합니다.
- **엔티티:** `created_at`과 `updated_at`이 모두 있으면 `BaseEntity`, `created_at`만 있으면 `BaseCreatedEntity`를 상속합니다.
- **테이블 변경:** 엔티티를 바꿔도 테이블은 바뀌지 않습니다. `common`의 `db/migration`에 `V3__내용.sql`처럼 새 파일을 추가합니다. 이미 병합된 SQL 파일은 고치지 않습니다. 번호가 겹치지 않게 팀에 먼저 알립니다.
- **시각:** `Instant`를 쓰고 UTC로 저장합니다.
- **큐 작업:** `QueueJobs`에 이름을 추가하고, `worker`에 `SampleJobConfig`와 같은 모양으로 처리 코드를 등록합니다. 실패하거나 워커가 죽으면 다시 실행되므로, 사이트에 쓰는 작업은 이미 반영됐는지 먼저 확인해야 합니다.
- **모델:** 기본은 비용이 없는 가짜 LLM입니다. 팀이 승인하기 전에는 실제 모델을 연결하지 않습니다.

## 테스트

```bash
./gradlew build
```

테스트가 MySQL을 Docker로 잠깐 띄우므로 Docker Desktop이 켜져 있어야 합니다. `infra`의 개발용 DB와는 별개라서 데이터가 섞이지 않습니다.
