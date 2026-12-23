# 햇지 v2 협업 가이드

## 시작하기

- Node.js 22.12 이상(LTS 권장), npm, Git이 필요합니다. 백엔드/JDK 및 앱 설치 방법은 각 모듈 안내를 따릅니다.
- 저장소를 받은 뒤 **루트**에서 `npm ci`를 한 번 실행합니다. Husky가 로컬 Git hook을 등록합니다.
- 기존 브랜치에 규칙에 맞지 않는 작업이 남았다면 새 규칙에 맞는 메시지로 커밋합니다. 기존 이력은 재작성하지 않습니다.
- 검증: `npm run test:commitlint`; hook 설정 확인: `git config --local --get core.hooksPath` (예상: `.husky/_`).
- 의존성 설치 과정에서 hook 설정에 실패하면 원인을 해결한 뒤 루트에서 `npm run prepare`를 실행합니다.

## Jira와 GitHub Flow

1. [HEDGEV2 Jira 보드](https://wonseok3662.atlassian.net/jira/software/projects/HEDGEV2/boards/35/backlog)에서 실제 티켓을 만들거나 할당받습니다. 번호는 예시가 아닌 실제 티켓을 사용합니다.
2. 최신 `develop`에서 티켓 전용 브랜치를 만듭니다.
3. 한 Jira 티켓 = 한 작업 브랜치 = 한 PR을 원칙으로 합니다.
4. 브랜치, 커밋, PR에 같은 티켓 번호를 씁니다.
5. PR은 `develop`을 대상으로 열고, 기존 리뷰 및 CI를 통과한 뒤 팀원이 Squash and merge 합니다. `main`은 승인된 릴리스 흐름을 따릅니다.

```bash
git switch develop
git pull --ff-only origin develop
git switch -c feat/HEDGEV2-12-be-todo-list
git add <변경할-파일>
git commit -m "[HEDGEV2-12] feat: 할 일 조회 구현"
git push -u origin feat/HEDGEV2-12-be-todo-list
```

브랜치 예: `feat/HEDGEV2-12-be-todo-list`, `fix/HEDGEV2-13-be-task-retry`, `chore/HEDGEV2-14-infra-config`.

## 커밋과 PR 제목

| 타입 | 의미 |
|---|---|
| feat | 기능 추가 |
| fix | 버그 수정 |
| refactor | 동작을 유지하는 구조 개선 |
| docs | 문서 변경 |
| test | 테스트 변경 |
| chore | 설정·의존성·기타 관리 |

- 커밋: `[HEDGEV2-12] feat: 할 일 조회 구현` (티켓 뒤 공백 한 칸을 권장하며, 호환을 위해 공백 없는 형식도 허용).
- PR 제목: `[HEDGEV2-12] feat: 할 일 조회 구현` (티켓 뒤 한 칸 필수, 기존 Jira PR 검사와 일치).
- 번호는 양의 정수, 타입은 위 표의 소문자, 콜론 뒤 한 칸과 내용 필수입니다.
- Git 자동 생성 merge/revert/fixup 메시지도 로컬 검사 대상입니다. 필요한 경우 티켓 형식의 명시적인 메시지를 작성하고 팀과 협의합니다. GitHub의 서버 측 병합에 로컬 hook은 적용되지 않습니다.
- `--no-verify` 또는 Husky 비활성화로 검사를 우회하지 않습니다. 단, 로컬 hook 자체가 원격 강제 검사는 아닙니다.

## PR·코드 리뷰

- 기존 PR 템플릿과 Jira 링크를 사용하고 변경 목적·테스트 결과·영향 범위를 적습니다.
- 작은 단위로 리뷰하고, 재현 가능한 지적과 수정 사항을 남깁니다.
- 기존 브랜치 보호 규칙과 CI를 유지합니다. 직접 push/merge로 우회하지 않습니다.
- 시크릿·토큰·사용자 정보는 커밋, 로그, PR, Slack에 공유하지 않습니다.
- Jira 자동화 및 상태 확인 방법은 [Jira 자동화 안내](.github/JIRA_AUTOMATION.md)를 참고합니다.

## 신규 저장소 초기화 및 검증

- 최초 협업 설정 PR은 아직 Jira 티켓이 없으므로 티켓 번호를 임의로 만들지 않습니다. 이 한 건 이후 새 작업은 HEDGEV2 티켓이 필수입니다.
- 백엔드가 없는 동안에는 양쪽 커밋에 backend가 없고 허용된 협업 설정 파일만 변경된 경우에 한해 필수 build job이 commitlint 및 Python 자동화 테스트를 실행합니다. 제품 파일 추가 또는 기존 backend 삭제는 이 경로로 통과할 수 없습니다.
- backend가 추가된 이후에는 기존 Java 21 / Gradle 빌드가 필수입니다. 브랜치 보호와 리뷰 기준은 그대로 유지합니다.
- 로컬 자동화 검증: `python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v`, `npm run test:commitlint`.
- 실제 Jira API 연동, Slack 구독 및 수신 검증은 팀 승인 후 별도 진행합니다. 기존 프로젝트에는 작업하지 않습니다.
