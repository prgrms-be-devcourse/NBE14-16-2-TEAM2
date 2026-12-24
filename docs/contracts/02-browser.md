# II. B-C-D 브라우저 명령·결과

HTTP 형식은 기존 Notion claim/result를 유지한다. 아래 추가 필드와 명시적 응답 코드는 HEDGEV2-58의 선택(공통 명세 업데이트 후 병합).

## 요청과 전달

- `POST /api/browser-commands/claim`: Bearer + Device-Id, body 없음, 200 명령 1개 또는 204 명령 없음.
- `POST /api/browser-commands/{commandId}/result`: 같은 헤더, 204 성공(본문 없음). 동일 결과 재전송은 최초 성공 응답 그대로. 같은 ID 다른 결과는 409 BROWSER_RESULT_CONFLICT 제안, 최초 결과를 덮지 않는다.
- D는 foreground에서 PLANNING/APPROVED/EXECUTING 또는 허용된 reconciliation 중 1초 polling. 기기당 1개 명령 직렬 처리, 실행 중 다음 claim 중지. B는 task/사용자/등록기기/사이트 권한/상태를 검증한다. 기기 binding이 없으면 승인 시 등록 기기에 지정; 이미 지정된 다른 기기로 바꾸지 않는다.
- `commandId`: 전역 DB PK, `commandNo`: task 내 순서, `screenCommandId`: 같은 task·device에서 가장 최근 성공한 화면 스냅샷을 반환한 전역 commandId.

| type | 고유 필수 필드 | 쓰기 분류 |
|---|---|---|
| OPEN | url (정확한 siteOrigin의 안전한 URL) | 안전한 단순 이동만 읽기 |
| READ | 현재 화면 | 읽기 |
| SCROLL | direction UP/DOWN | 단순 화면 이동만 읽기 |
| CLICK | screenCommandId, elementNo; 제출 시 expectedValues, expectedTarget | 확실한 단순 링크 이동 이외 쓰기 |
| INPUT | screenCommandId, elementNo, value | 쓰기 |

공통 키: commandId, taskId, commandNo, type, isWrite, planVersion, siteOrigin, url, screenCommandId, elementNo, value, direction, expectedValues, expiresAt. 불필요한 값은 null. 확장 `expectedTarget`은 제출 CLICK만 필수이고 나머지 null. 읽기 명령은 planVersion=null. 쓰기는 반드시 isWrite=true와 승인된 최신 planVersion. 서버는 애매하면 쓰기로 판단한다. D/C는 origin, 실행 가능 여부, 기한 및 위험 행동을 독립 검증하고 불확실하면 수행하지 않는다.

## 화면과 대상의 연결 (D06)

기존 Notion screen: url(최대 2048), title(최대 200 또는 null), text(최대 20000 또는 금지 origin null), truncated, hasPasswordField. DONE에는 screen 필수, errorCode=null. FAILED는 기존 오류 코드 필수, 안전한 화면을 확보할 수 없으면 screen=null. 금지 origin은 민감한 경로/query 제거 후 URL 외에는 반환하지 않는다.

추가 필드 `screen.submissionTargets`는 배열(없으면 []), 원소 `{elementNo, actionUrl, method, contextLabel}`. C는 승인 대상인 폼 전송 주소/방식/화면에 표시된 대상(제목·수신자 등)을 안전하게 추출한다. B는 이를 immutable 승인 snapshot에 연결한다. D는 PLAN 카드 target을 별도 보여 준다. `claim.expectedTarget: {actionUrl,method,contextLabel}`은 제출 CLICK에만 포함. 임의 JS submit, 폼 외 위험 버튼, 민감 URL 또는 모호한 제출 대상을 검증할 수 없으면 HANDOFF로 전환하고 자동 쓰기 금지(MVP 연습용 폼부터).

C/D는 screenCommandId별 번호/종류/label·URL·제출 대상 mapping을 가리키는 snapshot을 보존한다. 명령 실행 직전 최신 snapshot과 현재 DOM 비교, 주소·항목·대상 변화는 SCREEN_CHANGED. 승인 당시 baseline과 현재 번호·종류·이름·대상도 B에서 검증; 값만 바뀐 것은 구조 변화로 보지 않는다. 입력별 반환 화면 결과를 받아 다음 번호를 재매핑하되 원래 승인 의미가 달라지면 중단한다. snapshot 기록 없음 또는 앱 재설치 후 실행 금지.

B는 `planned_actions.input_values`의 승인값만 claim에 조립하고 payload에는 planVersion·번호/label·snapshot 참조만 보존한다. 제출 직전 C는 expectedValues[{elementNo,label,value}] 전체와 실제 화면의 값·기본 선택값·미승인 항목을 비교한다. 불일치면 VALUE_MISMATCH, 클릭하지 않는다. 빈 expectedValues는 사용자에게 값 없는 쓰기임을 명시하여 승인한 경우만 허용. 변경된 대상/구조/값은 기존 승인 폐기 후 재읽기·새 planVersion·재승인. 숨겨진 토큰이나 비밀번호는 저장하지 않는다.

## C-D 호출과 결과

C의 실행 진입점은 `executeCommand(command: Command): Promise<CommandResult>`로 통일한다(실제 WebView bridge는 D가 구현). D는 HTTP command를 C에게 전달하고, WebView 요청 correlation은 commandId로 한다. HTTP 결과 body에는 commandId를 추가하지 않고 URL path로 보냄. C는 read/click 분리; 페이지 이동·AJAX 이후 D가 C를 다시 호출해 화면을 안정적으로 읽는다. 수집한 screen은 B로 보내고 A의 Page에는 기존 필드만 전달한다.

| errorCode | 책임/동작 |
|---|---|
| ELEMENT_NOT_FOUND | C: 클릭 없이 재읽기 |
| SCREEN_CHANGED | C/D: 주소·구조·대상 다름, 새 승인 필요 |
| VALUE_MISMATCH | C: 제출하지 않음, 새 승인 필요 |
| SITE_NOT_ALLOWED | B/D/C: 허용 origin 아님. 화면 데이터 전송 금지 |
| NOT_APPROVED | B/D: 승인 없거나 최신 버전 아님 |
| PAGE_LOAD_FAILED | C/D: 명령 시작 전 확실한 실패. 쓰기 시작 후 불명확하면 RESULT_UNKNOWN |
| RESULT_UNKNOWN | D/B: 반영 여부를 모름. 읽기·사용자 확인만 허용 |

RESULT의 DONE은 명령 수행 성공이지 task 완료가 아니다.

## 만료·중복·취소 (D04)

명령은 생성+30초 만료 고정. B의 시계 권위와 앱의 안전 기한을 모두 검증한다. 앱 시각을 신뢰할 수 없으면 실행 금지. 만료된 명령은 기존 README 9번 기록 없음 규칙과 달리 **절대 다시 실행하지 않는다**. 새 계획으로 다시 승인받아야 한다.

- B는 command claim/재전달을 원자화하고 유효 기간 내 동일 ID만 재전달한다. 승인·권한·기한은 명령 생성과 전달마다 재확인.
- D는 쓰기 전 기기 저장소에 commandId/taskId/planVersion과 STARTED를 원자적으로 기록(실패하면 실행 금지). 기록이 없고 유효한 경우만 1회 시작; 이전 실행 여부가 확실하지 않으면 읽기만. STARTED만 존재하면 RESULT_UNKNOWN, 절대 재클릭하지 않는다. 결과를 안전하게 저장하고 전송; 응답 유실은 저장 결과만 재전송. 민감 화면 결과를 장기 보존하지 않는다.
- B가 TIMEOUT/취소/종료 후 늦은 결과를 받으면 확인 증거로만 처리하고 상태를 재활성화하지 않는다. 읽기 확인에서 반영 확인이면 성공(취소 상태는 그대로), 반영 안 됐음을 입증해도 자동 재실행 금지; 알 수 없으면 사용자 확인.
- 취소/사이트 권한 철회 후 신규 쓰기 발행/실행 금지. D는 확인 가능한 최신 상태·권한을 실행 직전에 확인. 이미 claim되어 외부 전송이 진행된 작업은 되돌릴 수 없으므로 결과 불명임을 표시. 철회된 사이트는 읽기 확인도 금지.
- 실제 외부 시스템에 정확히 한 번 반영됨을 완벽히 보장할 수 없으므로 미확인 쓰기를 재시도하지 않는 쪽으로 실패 안전성을 우선한다.

C/D 연습 사이트: API와 다른 로컬 포트, URL/포트 설정값 관리. Android emulator는 10.0.2.2 등 실제 환경 주소를 사용, 운영에서 HTTP 허용 확대 금지. 실제 계정/결제/실사이트 쓰기로 시험하지 않는다.
