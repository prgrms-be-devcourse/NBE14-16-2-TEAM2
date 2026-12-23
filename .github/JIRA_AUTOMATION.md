# HEDGE Jira REST API 협업 가이드 (보안 정책 호환 수정안)

1차 프로젝트의 Jira REST 방식을 현재 저장소의 `develop` 기반 흐름에 적용한다.
기존 backend-ci, pr-labeler, 브랜치 보호 규칙은 변경하지 않는다. 기존 GitHub 이슈 PR도 마무리할 수 있다.
Jira 티켓 제목/담당자 등의 내부 정보를 공개 GitHub에 복제하지 않는다.

## 팀 사용법

1. [Jira HEDGE 보드](https://wonseok3662.atlassian.net/jira/software/projects/HEDGE/boards/34)에서 작업 티켓을 만든다.
2. develop 최신화 후 예: `git switch -c feat/HEDGE-12-be-fridge-register`
3. 예: `git commit -m "[HEDGE-12]feat: 냉장고 등록"`, `git push -u origin feat/HEDGE-12-be-fridge-register`
4. develop 대상으로 PR을 연다. 제목 예: `[HEDGE-12] feat: 냉장고 등록`
5. PR 본문에 Jira 링크를 입력한다. 리뷰 및 기존 CI 통과 후 팀원이 병합한다.

| 이벤트 | Jira 동작 |
| --- | --- |
| 첫 브랜치 push | 할 일 → 진행 중 |
| 유효한 일반 PR 생성/수정/재오픈 | jira-checks 성공 후 PR 링크 upsert, 할 일이면 진행 중 |
| Draft PR | ready_for_review 전에는 변경하지 않음 |
| develop으로 Squash and merge | 실제 병합 SHA와 PR을 GitHub API에서 검증 후 링크 upsert 및 완료 (전환이 가능한 경우) |
| 병합 없이 PR 닫기 | 변경 없음 |
| 기존 GitHub 이슈 / fork PR / 다른 프로젝트 | Jira 호출 없음 |

리뷰 중 컬럼이 있다면 Environment variable `JIRA_REVIEW_STATUS`에 실제 Jira 상태명을 넣으면 일반 PR에서 해당 상태로 전환한다. 기본값은 미설정. Jira에서 전환이 허용되지 않거나 상태명이 다르면 오류로 남겨 수동 확인한다. 완료된 티켓을 뒤로 이동시키지 않는다. 링크는 globalId로 중복 방지한다. Jira 공식 GitHub 개발 패널을 채우는 앱은 아니며 Jira 이슈의 외부 링크를 만든다.

## 활성화 (기존 환경을 유지)

- 무료 플랜과 공개 저장소의 표준 GitHub-hosted runner 사용. 유료 기능을 켜지 않는다.
- GitHub 저장소 Settings → Environments → `jira-automation` 생성.
- Deployment branches and tags: Selected branches and tags, Branch `develop`만 허용. 다른 브랜치/태그 허용 금지.
- Environment secrets 두 개: `JIRA_USER_EMAIL`, `JIRA_API_TOKEN`. Repository-wide Secrets에는 저장하지 않는다.
- [Atlassian API token](https://id.atlassian.com/manage-profile/security/api-tokens)에서 Jira 용도의 새 scoped API token을 사용한다. 30일 만료 권장. GET issue 및 GET/POST transitions, POST remotelink에 필요한 scope만 허용한다. 클래식 scope 제공 시 `read:jira-work`, `write:jira-work`; granular만 제공하면 각 REST endpoint 문서의 scope 목록 확인.
- 토큰은 사용자 계정의 Jira 권한 내에서만 작동한다. 해당 프로젝트 Browse, Transition, Link Issues 권한이 필요하다. 채팅·커밋·로그에 입력하지 않는다.
- API는 확인된 HEDGE 사이트의 cloud ID를 고정한 api.atlassian.com/ex/jira 경로를 사용한다. 다른 사이트에 연동하려면 코드 검토 후 변경한다.

## 안전 및 확인

GitHub 공개 저장소 기본 정책은 `pull_request_target`을 차단한다. 이 수정안은 해당 이벤트를 제거하고 차단 정책을 유지한다.

- `jira-checks`: 기존 CI 및 비밀 없는 첫 push/PR 제목 검사, mock 테스트를 변경하지 않는다.
- `jira-sync`: 보호된 develop의 SHA만 체크아웃하며 PR head, PR 산출물, PR 본문 코드를 실행하지 않는다. GitHub 토큰은 contents/actions/pull-requests 읽기 권한만 사용한다. Jira 시크릿은 기존 develop 전용 환경에 유지한다.
- 최초 push/PR 생성: workflow_run의 동일 저장소, 실제 jira-checks workflow ID, 원래 run attempt 및 정확한 성공 job을 검증한다. PR의 경우 GitHub API로 현재 열린 develop 대상 PR과 head SHA/제목/브랜치/티켓을 재검증한다. CI 실패, draft, fork, 이전 head 이벤트는 새 링크를 쓰지 않는다.
- 병합: develop의 push.after가 실제 병합 SHA인 PR인지 GitHub API로 확인한다. 팀의 1PR/1Squash merge 기준이다. 복수 PR을 한 push에 반영하는 예외, 인덱싱 지연 또는 직접 push로 연결할 PR을 찾지 못하면 추측하지 않고 실패한다. PR을 닫기만 한 경우에는 완료 처리하지 않는다.
- 동시 실행: jira-sync의 Jira 쓰기를 하나의 concurrency group에 직렬화한다. queue:max는 최대 100개 대기를 지원하며 이벤트 발생 순서 자체를 보장하지 않는다. 상태 역행 방지 및 링크 globalId upsert를 유지한다.
- Jira 상태/전환이 유효하지 않으면 오류로 남긴다. 링크/상태 변경은 별개 API 요청이므로 부분 성공할 수 있으며 재실행은 멱등적으로 설계했다. 시크릿 누락 또는 API 오류 시 작업 실패로 표시된다.
- 기존 CI와 브랜치 보호는 변경하지 않는다. PR 제목 검사를 새 필수 체크로 지정하는 것은 별도 합의 사항이다.

## 병합 후 실연동 및 누락 복구

1. 새 테스트 티켓을 만들고 해당 key의 브랜치를 push한다. 이전과 같이 진행 중인지 확인한다.
2. develop 대상 일반 PR을 생성한다. jira-checks 성공 후 jira-sync와 Jira 외부 링크를 확인한다.
3. 담당자 팀 리뷰 및 기존 CI 통과 후 Squash and merge한다. 단일 merge commit과 Jira 완료 상태를 확인한다.
4. 누락 또는 예전 차단된 이벤트는 Actions → jira-sync → Run workflow → Branch: develop → pr_number에 확인한 PR 번호를 입력하여 하나씩 재실행한다. GitHub API가 현재 PR 상태를 다시 확인하며 임의의 Jira 키/상태 입력은 받지 않는다. 기존 HEDGE-2 / PR #12는 병합 확인 후 이 경로로 복구 가능하다(별도 실검증 필요). 병합 전에는 새 workflow_dispatch와 신뢰된 자동화가 활성화되지 않는다.

PR 검증 단계에서만 실행한 mock 테스트를 실연동 성공으로 간주하지 않는다.

로컬 모의 시험:
```sh
python3 -m unittest discover -s .github/scripts -p 'test_jira_sync.py' -v
```
공식 문서: [Jira REST issue](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issues/), [remote links](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issue-remote-links/), [GitHub events](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows).


## Slack GitHub 알림 (팀 채널)

- 기존 공식 GitHub 앱으로 팀 저장소만 구독한다. 별도 Slack Webhook, 토큰, Copilot, 유료 기능을 사용하지 않는다.
- 팀 채널에서 `/github subscribe prgrms-be-devcourse/NBE14-16-2-TEAM2 pulls reviews workflows`를 설정한다. 이미 구독된 경우 중복 설정하지 않는다.
- `/github subscribe list features`로 구독 범위를 확인한다. 현재 목표는 PR 생성·종료/병합, 리뷰, 기본 브랜치 대상 pull_request 워크플로 알림이다. 커밋 및 GitHub Issues 알림은 구독하지 않는다.
- 실제 PR 생성, 리뷰, CI 결과, 팀원 병합 메시지가 도착하는지 각각 확인한다. 구독 성공만으로 이벤트 수신이 검증된 것은 아니다. 기존 리뷰 및 CI 통과 후 팀원이 병합하는 규칙을 유지한다.
- 공식 문서: [Using GitHub in Slack](https://docs.github.com/en/integrations/how-tos/slack/use-github-in-slack).
