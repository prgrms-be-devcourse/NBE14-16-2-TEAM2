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
