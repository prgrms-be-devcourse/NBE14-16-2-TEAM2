# HEDGE V2 공통 인터페이스 계약

Version: **1.2.0** · HEDGEV2-58, HEDGEV2-4 · 2026-12-24

> 1.0.0은 develop에 병합된 커밋 `1d212b1`부터, 1.1.0은 커밋 `e02d5d1`부터, 1.2.0은 develop에 병합된 커밋부터 팀 공통 기준으로 적용한다([확인할 안건 Q1](open-questions.md)). 구현 완료를 의미하지 않으며, 아직 확인하지 않은 항목은 [남은 확인](#남은-확인)에 있다.

## 먼저 읽을 파일

| 담당 | 읽을 계약 | 작업 |
|---|---|---|
| A 에이전트 | [01-worker.md](01-worker.md), [03-task-approval.md](03-task-approval.md) | HEDGEV2-12, 13, 16 |
| B 작업·승인 | 세 계약 모두 | HEDGEV2-17~22, 40, 41 |
| C 웹페이지 | [02-browser.md](02-browser.md), 01의 PageReader | HEDGEV2-24~27 |
| D 앱 | [02-browser.md](02-browser.md), [03-task-approval.md](03-task-approval.md) | HEDGEV2-28~30, 32, 49 |
| 모두 | [fixtures.json](fixtures.json), [검증·변경 절차](#검증과-변경) | HEDGEV2-33, 55 |
| 모두 | [확인할 안건](open-questions.md): 파트 사이에 물어볼 것과 결정 | 작업을 시작할 때마다 |

기준 develop: `fc9773c255cdb14440e6a1ce82f9b835e6cc2936`. A의 실제 Java 인터페이스 후보는 [PR #7](https://github.com/prgrms-be-devcourse/NBE14-16-2-TEAM2/pull/7) head `2564eee620a1b75f963d80fa655c98a58e3e875b`. 해당 PR은 이 계약을 작성할 때 열려 있었고, 이후 `1e32e02`로 병합됐다. 새 가상 AgentLoop를 중복 작성하지 않는다.

## 결정표

아래는 B 담당자의 추천안 채택으로 정리된 선택이며, PR 리뷰가 팀 승인 절차다.

| ID | 결정 | 주 담당 |
|---|---|---|
| D01 | PR #7의 `AgentLoop.run(LoopInput)` 및 도구 규격 사용, 외부 응답 기다리지 않음 | A/B/C |
| D02 | Notion 명령 필드 유지, snapshot ID는 전역 commandId, 명령/결과 브리지 일치 | B/C/D |
| D03 | Notion의 승인 decision, 카드 payload, activeTasks 형태 유지. 상태는 ERD 12개 | A/B/D |
| D04 | 만료·STARTED·불확실한 쓰기 재실행 금지; 읽기/사용자 확인 | A/B/C/D |
| D05 | receipt 최초 응답 보존, DB 트랜잭션 및 이벤트 기반 큐 dedup | B/A |
| D06 | 승인한 제출 대상/값/구조 연결. 필요 최소 metadata 확장(02/03) | A/B/C/D |
| D07 | 등록한 기기 하나, 로컬 연습 사이트 설정값, 직렬 명령 | A/B/C/D |
| D08 | 질문·승인·앱 대기 24시간, 안전 만료 및 권한 해제 | A/B/C/D |

## 변경 이력

| 버전 | 바뀐 내용 |
|---|---|
| 1.2.0 | [Q11, Q12](open-questions.md#q11-명령이-실패했을-때-c와-d가-답할-코드)의 결정 반영. 실행했는지 알 수 없는 실패의 코드, 화면 비교의 담당, `SCREEN_CHANGED`와 `ELEMENT_NOT_FOUND`의 구분, `expectedTarget`이 없는 제출의 처리를 정함. 필드와 오류 코드의 종류는 그대로임 |
| 1.1.0 | [확인할 안건](open-questions.md)의 결정 반영. `screen.items`, INPUT의 `label`, 오류 코드 `COMMAND_EXPIRED` 추가. CLICK 결과와 검사 분담, `contextLabel`과 화면 글의 형식, HANDOFF로 바꾸는 조건을 정함 |
| 1.0.0 | 첫 계약 |

## 검증과 변경

- 예시 파일은 테스트 시계가 고정된 가상 신청서용 데이터다. 실사이트·실제 사용자·유료 모델에 연결하지 않는다.
- 루트에서 `python3 docs/contracts/validate_fixtures.py` 실행. JSON 타입/키, 상태, 승인값·대상·스냅샷 연결 및 실패 사례를 검사한다. 이는 문서 fixture 검사이며 실제 제품 테스트를 대체하지 않는다.
- A/B는 실제 Java DTO와 서비스/DB/큐 통합 테스트, C는 DOM/WebView 스크립트 테스트, D는 앱 mock 및 실기기 테스트에서 같은 사례를 사용한다. 정상 요청→읽기→승인→입력→제출→재조회→RESULT는 전원 검증.
- 승인 전 쓰기, stale version, 값/대상 변경, 30초 만료, claim 중복, result 중복·충돌, worker 종료, 기기 불일치, 취소/권한 철회, 재개, 20회 모델 한도를 모두 부정 테스트한다. 이미 실행한 외부 쓰기를 되돌렸다고 가정하지 않는다.
- 원본 역할: 기획서(제품 범위), Notion API(HTTP 세부 명세), 최신 migration(DB), Java/TS 실제 구현(현황), 이 폴더(파트 간 선택과 보안 불변식). 다르면 조용히 한 쪽에 맞추지 말고 관련 담당과 계약 PR에서 조정한다.
- README의 12개 초안 중 이 계약과 충돌하는 항목(특히 #9 만료된 쓰기, #5 제출 대상)을 아래 계약 결정으로 수정하는 것을 병합 조건으로 한다. 변경된 HTTP 필드는 Notion API 명세에도 반영한 뒤 병합한다. Notion 공유 권한과 원본 링크를 변경하지 않는다.
- 변경은 실제 Jira 티켓과 계약 PR, 영향을 받는 생산자/소비자 리뷰로 관리한다. 기존 버전의 의미를 몰래 바꾸지 말고 호환 확장은 minor, 호환 깨짐은 major로 올린다. 계약·fixture·검증을 같은 PR에서 변경하고 병합 커밋 SHA를 사용한다. 개별 구현 티켓 PR에는 참조한 계약 버전·SHA와 테스트 결과를 적는다.
- 기존 제품 구현, 공통 DB migration, CI, 브랜치 보호 및 다른 파트 코드에는 이 문서 등록만으로 변경 권한이 생기지 않는다.

## 남은 확인

병합 전에 확인하려던 항목이다. 확인한 것만 체크한다.

- [ ] PR #7의 실제 최종 코드와 01 대조(A/B)
- [ ] 02의 신규 metadata 및 HTTP 상태, 03의 PLAN 대상 표시와 Notion 변경 반영(B/C/D)
- [ ] 승인/취소/불확실 결과의 상태·카드 동작 확인(A/B/D)
- [ ] fixture 검증과 기존 CI, 팀 리뷰
- [ ] 12/24 브라우저 PoC 결과로 브라우저 방식 계속 사용 확인(전원). 공식 API 방식으로 전환하면 02의 범위를 재검토하고 상태/승인 계약을 유지한다.
