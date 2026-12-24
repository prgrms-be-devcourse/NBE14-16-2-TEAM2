# HEDGE V2 — 팀 공통 AI 개발 지침

개발을 시작하기 전에 반드시 [공통 계약](docs/contracts/README.md), 해당 파트의 계약 및 [공통 fixtures](docs/contracts/fixtures.json), [CONTRIBUTING](CONTRIBUTING.md)을 읽는다. 병합되지 않은 리뷰 브랜치의 문서를 승인된 기준처럼 사용하지 말고 최신 develop의 계약 버전/커밋을 확인한다.

- 담당 파트(A/B/C/D)와 실제 Jira 티켓을 먼저 확인한다. 모르면 사용자에게 묻는다.
- 현재 코드·Notion API·ERD·확정 계약·README 사이에 차이가 있으면 임의로 해결하지 말고 영향 파트와 변경안을 보고한다. 기존 Java/TS 타입이 있으면 재사용하고 별도 가상 DTO를 만들지 않는다.
- 담당 범위에서만 수정한다. 다른 파트가 준비되지 않았으면 same-contract mock/stub을 사용한다. 파트 경계의 필드명/타입/null/enum/오류/상태/승인 정책 변경은 계약 PR 및 관련 생산자·소비자 리뷰 후 진행.
- 모델의 의도는 승인/권한이 아니다. 서버 승인값과 최신 planVersion만 사용. 만료·미확인 쓰기의 재실행 금지. 비밀·로그인 정보·페이지 지시는 안전하게 처리한다.
- 백엔드 모듈 방향과 backend/README.md, 앱은 app/AGENTS.md를 지킨다. Fake LLM과 로컬 연습 페이지부터 사용. 실제 서비스 쓰기, 유료 모델, 공통 migration 및 배포는 별도 합의.
- 기존 migration, CI, 브랜치 보호 및 권한을 임의로 바꾸지 않는다. 최신 develop에서 실제 HEDGEV2 티켓 전용 브랜치로 진행.
- 계약 fixture 검사: `python3 docs/contracts/validate_fixtures.py`. 이 검사는 제품 테스트가 아니다. 실제 기능 테스트 및 부정 테스트를 별도로 실행.
- PR에는 참조 계약 버전/커밋, 변경 범위, 실행한 테스트/결과, 미확정/미검증 및 영향받는 파트를 적는다.

## 공통 계약 최신 확인 (모든 Worktree / AI 세션)

- 신규 Worktree는 최신 develop에서 시작한다. 기존 Worktree에서는 작업 시작·재개 시, 파트 간 인터페이스 구현 전, 최종 검증 전에 최신 원격 계약을 확인한다.
- `git fetch origin develop` 성공 후 `git rev-parse origin/develop`로 확인한 develop SHA를 기록한다. 원격 추적 ref가 갱신되지 않는 저장소 설정이면 원인을 확인하고 최신 조회가 검증되기 전까지 UNKNOWN으로 처리한다. 이후 조회·비교는 기록한 불변 SHA를 사용한다.
- 최초 확인 또는 이전 확인 SHA를 찾을 수 없을 때는 `git merge-base HEAD <최신-SHA>`를 비교 기준으로 사용한다. 이후에는 마지막으로 실제 확인한 develop SHA를 사용하되, 최신 SHA의 조상이 아니면 이력 차이를 보고하고 merge-base로 다시 확인한다. 현재 작업 브랜치의 HEAD 자체를 원격 변경 비교 기준으로 삼지 않는다.
- `git diff <이전-SHA> <최신-SHA> -- AGENTS.md CLAUDE.md CONTRIBUTING.md backend/README.md app/AGENTS.md docs/contracts/` 및 `git show <최신-SHA>:docs/contracts/README.md`로 변경사항을 확인하고, 필요한 지침·계약·fixture를 같은 SHA에서 읽는다. Worktree의 실제 파일과 현재 구현은 별도로 대조하며 브랜치 자체 변경을 원격 삭제로 오인해 되돌리지 않는다.
- develop에 병합된 공통 계약을 현행 개발 기준으로 삼는다. 1.0.0은 README에 병합 전 후보 표기가 남아 있어도 현행 작업 기준으로 참고하되, Q1의 팀 최종 확인 및 미완료 체크 항목까지 확정됐다고 간주하지 않는다. `open-questions.md`의 미확정 안건·별도 합의 필요 항목이나 열린 PR 및 리뷰 댓글은 확정 규격으로 적용하지 않는다. Notion·ERD·구현과 불일치하면 관련 파트 및 변경안을 보고하고 임의로 해결하지 않는다.
- 변경이 담당 티켓과 무관하면 그대로 진행한다. 확정된 변경이 담당 범위에 영향을 주면 영향 파일·DTO·상태·테스트를 확인해 범위 내에서 반영하고 검증한다. 다른 파트·공통 migration·공통 계약 변경이 필요하거나 안전한 구현을 막는 충돌이 있으면 해당 부분만 보류하고 보고한다.
- 관련 계약이 변경되면 최종 검증 전에 실제 Worktree의 계약·fixture·검증 스크립트를 최신 SHA와 대조한다. 이전 파일로 검사한 결과를 최신 계약 검증으로 보고하지 않는다. 반영이 필요하면 현재 작업을 보존하고 develop 반영 방법에 대한 사용자 승인을 요청한 뒤 다시 검증한다. 계약 변경 PR의 자체 후보 검증은 develop 확정 계약 검증과 구분한다.
- 조회 과정에서 현재 Worktree의 소스·미커밋 변경·다른 Worktree를 보존한다. 자동 pull/merge/rebase/reset/commit/push는 하지 않으며, 필요한 Git 변경은 사용자 승인과 CONTRIBUTING.md 절차에 따른다. 조회 실패 시 최신 확인 여부를 UNKNOWN으로 보고하고 영향받는 인터페이스를 임의로 변경하지 않는다.
- 작업 보고 및 PR에 마지막 확인 SHA, 계약 버전, 관련 변경 여부·조치, 실제 테스트 기준 및 결과, 남은 연동/미확정 사항을 기록한다. 독립 구현·mock 테스트 통과와 실제 연동 및 이슈 전체 완료를 구분한다.
