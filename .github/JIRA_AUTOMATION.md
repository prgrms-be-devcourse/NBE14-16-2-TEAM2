# HEDGEV2 Jira REST API 협업 가이드

새 저장소 `prgrms-be-devcourse/NBE14-16-2-TEAM2`와 신규 Jira 프로젝트 **HEDGEV2 (Hedge v2, ID 10034)** 전용입니다. 기존 프로젝트의 티켓·자격 증명·이력을 재사용하지 않습니다. Jira 티켓 제목·담당자 등 내부 정보는 공개 GitHub에 복제하지 않습니다.

## 팀 사용법

1. [HEDGEV2 Jira 보드](https://wonseok3662.atlassian.net/jira/software/projects/HEDGEV2/boards/35/backlog)에서 실제 작업 티켓을 생성하거나 할당받습니다.
2. develop 최신화 후 예: `git switch -c feat/HEDGEV2-12-be-todo-list`
3. 예: `git commit -m "[HEDGEV2-12] feat: 할 일 조회 구현"`, `git push -u origin feat/HEDGEV2-12-be-todo-list`
4. develop 대상으로 PR을 열고 제목에 같은 실제 티켓 번호를 씁니다. 예: `[HEDGEV2-12] feat: 할 일 조회 구현`
5. PR 본문에 Jira 링크를 입력합니다. 리뷰 및 기존 CI 통과 후 팀원이 Squash and merge 합니다. 번호 12는 형식 예시입니다.

| 이벤트 | Jira 동작 (활성화·실검증 후) |
| --- | --- |
| 첫 작업 브랜치 push | 할 일 → 진행 중 |
| 유효한 일반 PR 생성/수정/재오픈 | jira-checks 성공 후 PR 링크 upsert, 할 일이면 진행 중 |
| Draft PR | ready_for_review 전에는 변경하지 않음 |
| develop으로 Squash and merge | 실제 병합 SHA와 PR 검증 후 외부 링크 upsert 및 완료 (전환이 가능한 경우) |
| 병합 없이 PR 닫기 | 변경 없음 |
| 구 프로젝트 키, 다른 프로젝트, fork PR | Jira 쓰기 금지 |

현재 HEDGEV2의 모든 작업 유형은 **할 일 / 진행 중 / 완료** 상태를 사용합니다. 리뷰 중 상태는 없습니다. 이관된 `JIRA_REVIEW_STATUS` 환경 변수는 현 워크플로에서 읽지 않으며, 팀이 실제 리뷰 상태를 추가하고 코드 검토를 마친 뒤에만 사용합니다. 완료된 티켓은 이전 상태로 이동하지 않습니다.

## 활성화 전제 (별도 승인 필요)

- 무료 플랜과 공개 저장소의 표준 GitHub-hosted runner를 사용하며 유료 기능을 추가하지 않습니다.
- 기존 `jira-automation` Environment의 허용 브랜치가 develop만인지 확인합니다. 다른 브랜치/태그 허용 금지.
- Environment secrets `JIRA_USER_EMAIL`, `JIRA_API_TOKEN`은 HEDGEV2 전환 PR 병합·검토 후 별도 승인으로 등록합니다. Repository-wide Secrets에는 저장하지 않습니다.
- [Atlassian API token](https://id.atlassian.com/manage-profile/security/api-tokens)에서 별도의 만료 기간이 있는 scoped API token을 발급하고, GET issue / GET·POST transitions / POST remotelink에 필요한 최소 scope와 Jira 권한을 확인합니다. 토큰 자체가 프로젝트 권한을 제한한다고 가정하지 않습니다.
- 토큰이나 개인정보를 채팅·커밋·로그·Slack에 입력하지 않습니다. 고정 cloud ID의 API에서 이슈 키, 프로젝트 키 및 프로젝트 ID가 모두 일치할 경우에만 쓰기합니다.
- 새 설정이 develop에 병합되기 전에는 이전 프로젝트 키를 사용하는 신뢰 코드가 남아 있으므로 **어떤 Jira 자격 증명도 등록하지 않습니다.**

## 보안 및 검증

- `jira-checks`: 비밀이 없는 최초 push 신호 및 develop 기반 PR의 브랜치/제목 일치 검사. 현재 base의 신뢰된 스크립트로 제목을 검사하며, PR 소스에 대한 Python 모의 테스트 및 실제 commitlint CLI 테스트는 비밀 없는 별도 job에서 수행합니다.
- `jira-sync`: 보호된 develop의 SHA만 체크아웃합니다. PR head·산출물·본문의 코드를 실행하지 않습니다. GitHub 토큰은 contents/actions/pull-requests 읽기 전용, Jira 자격 증명은 develop 전용 환경에 둡니다.
- 최초 push/PR 생성: 동일 저장소, 실제 workflow ID, run attempt, 정확한 성공 job, 현재 PR head SHA/제목/브랜치를 검증합니다. fork·draft·오래된 이벤트는 링크를 추가하지 않습니다.
- 병합: develop push SHA와 실제 병합 PR을 확인합니다. 팀의 1 PR / 1 Squash merge 기준입니다. 연결 PR을 찾지 못하면 실패하고 추측으로 쓰지 않습니다. 첫 설정 PR은 아직 Jira 티켓이 없어 `chore/hedgev2-collaboration-bootstrap`와 `chore: HEDGEV2 협업 설정 초기화`의 정확한 쌍을 가진 병합 건만 동기화 대상에서 제외합니다. 이후 검사는 티켓 없는 신규 PR을 거부합니다.
- Jira 쓰기는 하나의 concurrency group으로 직렬화합니다. 상태 역행 방지 및 링크 globalId upsert를 유지합니다. 링크와 상태는 별개 API 요청이므로 부분 성공할 수 있습니다. 오류 시 상태를 확인한 뒤 재실행합니다.
- 이 통합은 Jira 외부 PR 링크를 생성하는 REST 연동이며 공식 GitHub 개발 패널 앱과는 다릅니다.
- 브랜치 보호 및 필수 build job 이름을 유지합니다. 아직 backend가 없는 경우에만 허용된 협업 파일 변경을 확인하고 commitlint·Python 테스트를 실행합니다. 실제 backend가 생기면 Gradle 빌드를 실행하며 삭제로 우회할 수 없습니다.

## 병합 후 실연동 및 누락 복구

[Jira 실연동 체크리스트](JIRA_SMOKE_TEST.md)를 참고합니다. 검증 티켓은 HEDGEV2에서 새로 발급받습니다. 이전 프로젝트의 티켓·PR은 재실행하지 않습니다.

실패 또는 누락 시 Actions → jira-sync → Run workflow → Branch: develop → 확인한 신규 저장소 PR 번호를 입력해 한 건씩 재실행합니다. 임의의 Jira 키나 상태는 입력받지 않습니다. 현재 PR을 다시 검증합니다. 토큰 등록 및 실제 API 검증은 별도 승인 후 진행합니다.

로컬 모의 검증:

```sh
npm ci --ignore-scripts
npm run test:commitlint
python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v
```

공식 문서: [Jira REST issue](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issues/), [remote links](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-remote-links/), [GitHub events](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows).

## Slack GitHub 알림 (팀 채널)

- 팀 채널에서 공식 GitHub 앱을 사용합니다. 별도 Webhook·토큰·유료 기능은 추가하지 않습니다.
- 별도 승인 후 `/github subscribe prgrms-be-devcourse/NBE14-16-2-TEAM2 pulls reviews workflows`를 설정합니다. 기존 구독이 있는지 먼저 확인하고 중복 구독하지 않습니다. 기존 프로젝트의 구독은 변경하지 않습니다.
- `/github subscribe list features`로 범위를 확인하고 실제 PR 생성·리뷰·CI·병합 알림 수신을 검증합니다.
- 자동 라벨러는 기존 설정을 유지합니다. 조직의 이벤트 정책 때문에 실행되지 않는 경우 해당 PR에 라벨을 수동 부여하고 팀과 별도 수정 여부를 논의합니다.
- 공식 문서: [Using GitHub in Slack](https://docs.github.com/en/integrations/how-tos/slack/use-github-in-slack).
