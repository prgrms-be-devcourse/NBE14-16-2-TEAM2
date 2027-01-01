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
| INPUT | screenCommandId, elementNo, label, value | 쓰기 |

공통 키: commandId, taskId, commandNo, type, isWrite, planVersion, siteOrigin, url, screenCommandId, elementNo, label, value, direction, expectedValues, expiresAt. 불필요한 값은 null. `label`은 INPUT만 필수이고 나머지 null이며, B가 승인된 항목 이름을 넣는다. 확장 `expectedTarget`은 제출 CLICK만 필수이고 나머지 null. B는 승인할 때 저장한 값을 넣고, 값이 없는 제출 CLICK은 보내지 않는다. GET으로 보내는 폼도 같다(Q12). 읽기 명령은 planVersion=null. 쓰기는 반드시 isWrite=true와 승인된 최신 planVersion. 서버는 애매하면 쓰기로 판단한다. D/C는 origin, 실행 가능 여부, 기한 및 위험 행동을 독립 검증하고 불확실하면 수행하지 않는다.

## 화면과 대상의 연결 (D06)

기존 Notion screen: url(최대 2048), title(최대 200 또는 null), text(최대 20000 또는 금지 origin null), truncated, hasPasswordField. B에 보내는 DONE에는 screen 필수, errorCode=null. FAILED는 기존 오류 코드 필수, 안전한 화면을 확보할 수 없으면 screen=null. 금지 origin은 민감한 경로/query 제거 후 URL 외에는 반환하지 않는다.

추가 필드 `screen.submissionTargets`는 배열(없으면 []), 원소 `{elementNo, actionUrl, method, contextLabel}`. C는 승인 대상인 폼 전송 주소/방식/화면에 표시된 대상(제목·수신자 등)을 안전하게 추출한다. B는 이를 immutable 승인 snapshot에 연결한다. D는 PLAN 카드 target을 별도 보여 준다. `claim.expectedTarget: {actionUrl,method,contextLabel}`은 제출 CLICK에만 포함. 임의 JS submit, 폼 외 위험 버튼, 민감 URL 또는 모호한 제출 대상을 검증할 수 없으면 HANDOFF로 전환하고 자동 쓰기 금지(MVP 연습용 폼부터).

`contextLabel`은 다음 순서로 처음 나오는 것을 쓴다(Q5).

1. 폼의 이름(`aria-label`)
2. 폼 바로 앞의 제목

둘 다 없으면 페이지 제목으로 대신하지 않고 `submissionTargets`에서 뺀다. 이런 제출은 [03](03-task-approval.md#승인-스냅샷카드)에 따라 HANDOFF로 넘어간다. 받는 사람처럼 입력 칸에 적는 대상은 `expectedValues`로 확인하므로 `contextLabel`에 넣지 않는다.

추가 필드 `screen.items`는 배열(없으면 []), 원소 `{elementNo, kind, label}`(Q6). 화면 글에 번호가 적힌 항목을 번호 순서대로 담고, `kind`와 `label`은 화면 글과 같은 글자를 쓴다. `kind`는 `링크`, `버튼`, `입력칸`, `선택` 중 하나다. B는 화면 글을 해석하지 않고 이 목록으로 번호·종류·이름을 비교한다. C는 INPUT 직전에 명령의 `label`과 현재 항목의 이름을 비교하고, 다르면 입력하지 않고 SCREEN_CHANGED로 답한다.

D는 `items`와 `submissionTargets`를 바꾸지 않고 B에 전달한다.

### 화면 글의 형식 (Q4)

| 항목 | 예 |
|---|---|
| 입력칸 | `[1] 이름 입력칸: 비어 있음` |
| 고르지 않은 선택 칸 | `[2] 참석 날짜 선택: 비어 있음 (고를 수 있는 값: 1월 10일 \| 1월 11일)` |
| 체크박스 | `[3] 개인정보 수집 동의 선택: 선택 안 함 (고를 수 있는 값: 선택함 \| 선택 안 함)` |
| 제출 버튼 | `[4] 신청하기 버튼 (제출 대상: 백엔드 모임 신청)` |

`선택 안 함`은 체크박스의 값으로만 쓴다. 제출 대상에는 `contextLabel`과 같은 글을 적는다.

### 화면 비교와 승인값

화면 비교는 C만 한다(Q11). C는 마지막으로 읽은 화면의 screenCommandId, 번호/종류/label, URL, 제출 대상을 페이지 안에 기억하고, 명령 실행 직전에 현재 DOM과 비교한다. 주소·항목·대상이 바뀌었으면 SCREEN_CHANGED. 페이지가 새로 열려 기억이 사라졌을 때도 같다. D는 화면을 따로 보존하거나 비교하지 않고 C의 코드를 그대로 B에 보낸다. 승인 당시 baseline과 현재 번호·종류·이름·대상도 B에서 검증; 값만 바뀐 것은 구조 변화로 보지 않는다. 입력별 반환 화면 결과를 받아 다음 번호를 재매핑하되 원래 승인 의미가 달라지면 중단한다. snapshot 기록 없음 또는 앱 재설치 후 실행 금지.

B는 `planned_actions.input_values`의 승인값만 claim에 조립하고 payload에는 planVersion·번호/label·snapshot 참조만 보존한다. 제출 직전 C는 expectedValues[{elementNo,label,value}] 전체와 실제 화면의 값·기본 선택값·미승인 항목을 비교한다. 불일치면 VALUE_MISMATCH, 클릭하지 않는다. 누를 항목이 제출 버튼인데 `expectedTarget`이 없거나, `expectedTarget`이 있는데 제출 버튼이 아니거나 현재 제출 대상과 다르거나 확인할 수 없으면 C는 누르지 않고 SCREEN_CHANGED로 답한다(Q12). 빈 expectedValues는 사용자에게 값 없는 쓰기임을 명시하여 승인한 경우만 허용. 변경된 대상/구조/값은 기존 승인 폐기 후 재읽기·새 planVersion·재승인. 숨겨진 토큰이나 비밀번호는 저장하지 않는다.

## C-D 호출과 결과

C의 실행 진입점은 `executeCommand(command: Command): Promise<CommandResult>`로 통일한다(실제 WebView bridge는 D가 구현). D는 HTTP command를 C에게 전달하고, WebView 요청 correlation은 commandId로 한다. HTTP 결과 body에는 commandId를 추가하지 않고 URL path로 보냄. 수집한 screen은 B로 보내고 A의 Page에는 기존 필드만 전달한다.

**CLICK 결과(Q2).** 누르면 페이지가 넘어가며 스크립트가 사라질 수 있어 누르기와 읽기를 나눈다.

1. C는 누른 뒤 D에게 `status=DONE, screen=null`로 답한다. `screen=null`인 DONE은 C와 D 사이에서만 쓴다.
2. D는 화면이 멈춘 뒤 같은 `commandId`로 C에 READ를 실행해 화면을 채운다. B에는 `screen`이 있는 결과 하나만 보낸다.
3. 쓰기 CLICK 뒤에 화면을 읽지 못해 반영됐는지 알 수 없으면 D는 RESULT_UNKNOWN으로 답하고 다시 누르지 않는다.

화면이 멈췄다고 볼 기준과 최대 대기 시간은 D가 구현하면서 정해 공유한다.

**실행 전 검사(Q2).**

| 검사 | B (명령 전달 전) | D (C를 부르기 전) | C (실행 직전) |
|---|---|---|---|
| 승인 여부(planVersion) | 확인 | 확인 | - |
| 기한(expiresAt) | 확인 | 확인 | - |
| 사이트(siteOrigin) | 확인 | 확인 | 확인 |
| 항목·값·제출 대상 | 확인 | - | 확인 |

| errorCode | 책임/동작 |
|---|---|
| ELEMENT_NOT_FOUND | C: 화면은 그대로인데 명령의 번호가 없거나 종류가 맞지 않음. 클릭 없이 재읽기 |
| SCREEN_CHANGED | C: 읽은 뒤 주소·항목(번호·종류·이름)·제출 대상 중 하나라도 바뀜(항목이 사라진 것 포함). 값만 바뀐 것은 제외. 다시 읽기. 쓰기면 새 승인 필요 |
| VALUE_MISMATCH | C: 제출하지 않음, 새 승인 필요 |
| SITE_NOT_ALLOWED | B/D/C: 허용 origin 아님. 화면 데이터 전송 금지 |
| NOT_APPROVED | B/D: 승인 없거나 최신 버전 아님 |
| COMMAND_EXPIRED | D: 기한이 지나 실행하지 않음. screen=null. 이미 시작한 쓰기에는 쓰지 않고 RESULT_UNKNOWN으로 답함. B가 저장할 때의 뜻은 [만료 처리](#서버의-30초-만료-처리-130-후보-q17) |
| PAGE_LOAD_FAILED | C/D: 페이지를 열거나 읽지 못함. 쓰기는 명령을 시작하기 전의 확실한 실패에만 씀 |
| RESULT_UNKNOWN | C/D/B: 쓰기가 반영됐는지 모름. 읽기·사용자 확인만 허용 |

**실행했는지 알 수 없는 실패(Q11).** C와 D는 서버가 보낸 명령의 `isWrite`로 나눈다.

| 상황 | 판단 | 읽기 명령 | 쓰기 명령 |
|---|---|---|---|
| 페이지를 열지 못함 | D | PAGE_LOAD_FAILED | 명령을 시작하기 전이면 PAGE_LOAD_FAILED, 시작한 뒤면 RESULT_UNKNOWN |
| 스크립트가 10초 안에 답하지 않음 | D | PAGE_LOAD_FAILED | RESULT_UNKNOWN |
| 스크립트에서 예상하지 못한 오류가 남 | C | PAGE_LOAD_FAILED | RESULT_UNKNOWN |
| 누른 뒤 15초 안에 화면이 멈추지 않음(제출은 새 페이지가 열리지 않은 경우 포함) | D | PAGE_LOAD_FAILED | RESULT_UNKNOWN |
| 누른 뒤 이어서 실행한 READ가 실패함 | D | C가 답한 코드 그대로 | RESULT_UNKNOWN |

RESULT의 DONE은 명령 수행 성공이지 task 완료가 아니다.

### 다른 사이트로 넘어갔을 때 (후보, Q22)

[Q22](open-questions.md#q22-허용한-사이트가-다른-주소로-넘길-때)를 결정하기 전에는 구현하지 않는다. 쓰기가 아닌 OPEN과 링크 CLICK에만 적용하고, 쓰기의 결과 처리는 바꾸지 않는다. 여기서 SITE_NOT_ALLOWED는 그 명령 하나의 실패이며 작업을 끝내지 않는다.

**앱(D).** 넘어간 주소는 페이지에 묻지 않고 WebView가 알려 준 현재 주소로 판단한다. 실행 스크립트는 페이지 안에서 돌아 페이지가 답을 꾸밀 수 있기 때문이다.

1. 읽기 명령에서는 C를 부를 때마다 먼저 WebView의 주소가 이 명령의 화면 것인지 확인한다. 아래 중 하나라도 확실하지 않으면 C를 부르지 않고 PAGE_LOAD_FAILED, screen=null로 답한다. 이때 주소는 보내지 않는다.
   - 이 작업이 연 페이지다.
   - OPEN이면 이 명령이 연 페이지가 열리기 시작했다. 그 전의 주소는 앞 페이지의 것일 수 있다.
   - 요청했거나 여는 중인 이동이 없고 화면이 멈췄다.
2. 확실하면 WebView의 현재 origin을 명령의 siteOrigin과 비교한다. 다르면 C를 부르지 않고 SITE_NOT_ALLOWED로 답한다. OPEN으로 페이지를 열었거나 링크를 누른 뒤였으면 `screen.url`에 WebView의 현재 origin만 넣고 `title`과 `text`는 null, `truncated`와 `hasPasswordField`는 false, `items`와 `submissionTargets`는 []로 보낸다. origin이 http나 https가 아니거나 주소를 확인할 수 없으면 screen=null. READ와 SCROLL, 링크를 누르기 전의 CLICK도 screen=null.
3. 읽기 명령에서 C의 답은 아래를 모두 만족할 때만 받는다. 아니면 버리고, 답이 오지 않은 것과 같이 PAGE_LOAD_FAILED로 답한다.
   - commandId가 맞다.
   - WebView가 알려 준 메시지의 origin이 siteOrigin과 같다.
   - C를 부른 뒤 새 페이지가 열리기 시작하지 않았다. 링크 CLICK과 이어서 실행하는 READ는 commandId가 같아 commandId만으로는 늦은 답을 구분할 수 없다. 링크 CLICK의 답을 기다리다 새 페이지가 열리면 지금처럼 누른 것으로 보고 이어서 읽는다.
4. 메시지의 origin은 답을 버리는 데만 쓰고 넘어간 주소로 보내지 않는다. 구형 WebView에서는 메시지를 보낸 쪽이 아니라 페이지의 주소가 들어와 보낸 쪽을 확인할 수 없기 때문이다. origin이 같아도 화면의 글은 지금처럼 믿지 않는 자료로 다룬다.
5. 쓰기는 지금과 같다. C가 실행 직전에 SITE_NOT_ALLOWED로 거절하면 screen=null이고, 누른 뒤 다른 사이트로 넘어갔으면 RESULT_UNKNOWN이다.

**서버(B).** `screen.url`이 명령의 siteOrigin과 다를 때 아래처럼 처리한다.

| 넘어간 사이트 | B의 처리 |
|---|---|
| 서버가 차단함 | 카드와 READ를 만들지 않음 |
| 이미 허용함 | 그 사이트를 siteOrigin으로 하는 READ를 만듦 |
| 허용하지 않음 | 그 사이트의 SITE_PERMISSION 카드를 보냄. ALLOW면 위와 같은 READ를 만들고, DENY면 그 READ를 SITE_NOT_ALLOWED로 거절한 것으로 기록함 |

- 새 사이트는 기존 사이트의 허용을 물려받지 않는다.
- 반영 여부를 모르는 쓰기가 있는 작업에는 적용하지 않는다. 카드와 READ를 만들지 않고 기존 확인 절차를 따른다. 카드를 보낼 때와 READ를 만들 때 모두 확인하며, 아래 중 하나라도 맞으면 있는 것으로 본다.
  - reconciliationRequired=true
  - 전달한 쓰기 중 명령 기록으로 [반영을 확인했거나 제출하지 않았다고 판정](03-task-approval.md#반영-여부를-모르는-쓰기-130-후보-q15)할 수 없는 것이 있음. 표시가 false여도 해당하며, 다시 전달된 뒤 실패한 CLICK처럼 미실행의 근거가 없는 실패를 포함한다.
- 이 READ는 새 commandId와 새 기한을 쓰는 일반 읽기 명령이다. 권한·기한 확인을 똑같이 거친다. 쓰기의 반영 확인으로 쓰지 않으며, 확인 필요 표시나 승인 차단을 해제하지 않고 기존 승인을 새 사이트에 쓰지 않는다.
- 이 READ는 이동 한 번에 최대 한 번 만든다. READ가 SITE_NOT_ALLOWED로 실패해도 카드나 READ를 다시 만들지 않는다.
- 기다리는 동안 페이지가 닫혔으면 D는 PAGE_LOAD_FAILED로 답한다. 원래 주소를 다시 열지는 Q22에서 확인 중이다.
- FAILED와 SITE_NOT_ALLOWED인 결과의 `screen.url`을 서버가 해석하지 못하면 screen=null인 실패로 저장한다. 그 밖의 잘못된 입력은 지금처럼 400이다.

## 만료·중복·취소 (D04)

명령은 생성+30초 만료 고정. B의 시계 권위와 앱의 안전 기한을 모두 검증한다. 앱 시각을 신뢰할 수 없으면 실행 금지. 만료된 명령은 기존 README 9번 기록 없음 규칙과 달리 **절대 다시 실행하지 않는다**. 새 계획으로 다시 승인받아야 한다.

- B는 command claim/재전달을 원자화하고 유효 기간 내 동일 ID만 재전달한다. 승인·권한·기한은 명령 생성과 전달마다 재확인.
- D는 쓰기 전 기기 저장소에 commandId/taskId/planVersion과 STARTED를 원자적으로 기록(실패하면 실행 금지). 기록이 없고 유효한 경우만 1회 시작; 이전 실행 여부가 확실하지 않으면 읽기만. STARTED만 존재하면 RESULT_UNKNOWN, 절대 재클릭하지 않는다. 결과를 안전하게 저장하고 전송; 응답 유실은 저장 결과만 재전송. 민감 화면 결과를 장기 보존하지 않는다.
- B가 TIMEOUT/취소/종료 후 늦은 결과를 받으면 확인 증거로만 처리하고 상태를 재활성화하지 않는다. 읽기 확인에서 반영 확인이면 성공(취소 상태는 그대로), 반영 안 됐음을 입증해도 자동 재실행 금지; 알 수 없으면 사용자 확인.
- 취소/사이트 권한 철회 후 신규 쓰기 발행/실행 금지. D는 확인 가능한 최신 상태·권한을 실행 직전에 확인. 이미 claim되어 외부 전송이 진행된 작업은 되돌릴 수 없으므로 결과 불명임을 표시. 철회된 사이트는 읽기 확인도 금지.
- 실제 외부 시스템에 정확히 한 번 반영됨을 완벽히 보장할 수 없으므로 미확인 쓰기를 재시도하지 않는 쪽으로 실패 안전성을 우선한다.

### 서버의 30초 만료 처리 (1.3.0 후보, Q17)

위 규칙을 B가 언제, 어떤 값으로 저장하는지 정한다. 앱과 주고받는 필드는 바뀌지 않는다.

- `now >= expiresAt`이면 만료다. 정각부터 전달하지 않고, 정각 이후에 온 결과는 늦은 결과다.
- 기한이 지난 PENDING/SENT 명령만 조건부로 TIMEOUT으로 바꾸고 아래 errorCode와 completedAt(만료를 처리한 시각)을 저장한다. 명령 상태, 작업 전체로 판정한 reconciliationRequired, 작업 상태는 함께 커밋한다.
- 이미 결과가 저장됐거나 TIMEOUT, CANCELED인 명령은 바꾸지 않는다. 바뀐 행이 없으면 작업도 바꾸지 않으므로, 검사가 겹쳐도 한 번만 처리된다.

| 만료된 명령 | 저장할 errorCode | reconciliationRequired |
|---|---|---|
| 전달하지 않은 읽기·쓰기 | COMMAND_EXPIRED | 작업 전체로 다시 판정 |
| 전달한 읽기 | COMMAND_EXPIRED | 작업 전체로 다시 판정 |
| 전달한 쓰기, 결과 없음 | RESULT_UNKNOWN | true |
| 전달한 쓰기, 만료 처리 전에 늦은 결과가 옴: CLICK의 DONE, 또는 모든 쓰기의 RESULT_UNKNOWN | RESULT_UNKNOWN | true |
| 전달한 명령, 만료 처리 전에 늦은 결과가 옴: 그 밖의 실패 | 폰이 보낸 코드 그대로 | 작업 전체로 다시 판정 |
| 전달한 명령, 만료 처리 전에 늦은 결과가 옴: 그 밖의 DONE | COMMAND_EXPIRED | 작업 전체로 다시 판정 |

- errorCode는 만료된 명령 하나의 값이고, reconciliationRequired는 작업 전체의 값이다. 읽기가 만료돼도 앞서 DONE이 된 제출 CLICK을 아직 확인하지 못했으면 true가 된다. 판정 기준은 [03](03-task-approval.md#반영-여부를-모르는-쓰기-130-후보-q15)에 있다.
- B가 직접 정해 저장하는 COMMAND_EXPIRED(전달하지 않은 명령, 읽기, INPUT의 DONE)는 "이 명령의 결과를 기한 안에 받지 못했고, 이 명령으로 제출했을 가능성은 없음"이라는 뜻이다. 실행하지 않았다는 뜻은 아니다. 폰이 보내 그대로 저장한 COMMAND_EXPIRED에는 이 뜻이 없다. 시작 기록을 지키지 않는 앱이라면 앞선 전달에서 제출했을 수 있다. 전달한 읽기나 INPUT은 실행됐을 수 있다. 폰의 결과 원문은 바꾸지 않고, 폰이 보고하지 않은 SCREEN_CHANGED 등을 대신 적지 않는다.
- **만료된 명령이 그 작업의 마지막 명령일 때만** 작업을 AWAITING_APP으로 바꾼다. 더 최근 명령이 있거나 이미 끝난 작업이면 명령만 TIMEOUT으로 바꾼다.
- 만료된 쓰기는 전달하지 않았더라도 CANCELED가 아니라 TIMEOUT이다. 그 승인은 다시 쓸 수 없고 새 planVersion으로 승인받는다. 읽기의 만료는 승인을 없애지 않으며, 다시 읽을 때 승인을 요구하지 않는다.
- TIMEOUT 뒤에 온 결과에는 처음이면 204, 같은 결과면 204, 다른 결과면 409로 답한다. 저장한 상태와 errorCode, completedAt, 작업 상태, 큐는 바꾸지 않는다.
- TIMEOUT이 된 명령은 errorCode만 모델에 전달하고, 늦게 온 화면은 전달하지 않는다. COMMAND_EXPIRED를 받은 모델이 화면을 다시 읽도록 하는 지시문은 A가 맡는다.

### 시작 기록과 미실행의 근거 (1.3.0 후보, Q15)

실패 코드만으로는 쓰기를 실행하지 않았다고 볼 수 없다. 첫 전달에서 이미 누르고 결과를 잃은 뒤, 다시 전달받은 명령이 승인이나 기한 검사에서 실패할 수 있기 때문이다. 그래서 D는 승인·기한·사이트 검사보다 **먼저** 명령 ID의 기록을 확인한다. 기록은 앱을 다시 켜도 남아야 한다.

| 기기의 기록 | D의 동작 |
|---|---|
| 저장된 결과가 있음 | 실행하지 않고 그 결과를 다시 보냄 |
| 쓰기인데 STARTED만 있거나 기록을 읽을 수 없음 | 실행하지 않고 RESULT_UNKNOWN. 기한이 지났어도 COMMAND_EXPIRED로 답하지 않음 |
| 기록이 없음 | 검사를 모두 통과하면 STARTED를 저장하고 한 번 실행 |
| STARTED를 저장하지 못함 | 실행하지 않고 PAGE_LOAD_FAILED(D 제안) |

B는 아래 경우에만 제출하지 않았다고 본다.

- 전달한 기록이 없는 명령
- 폰이 위 순서를 지키면서 RESULT_UNKNOWN이 아닌 코드로 실패를 답한 쓰기. COMMAND_EXPIRED도 폰이 STARTED가 없음을 확인하고 답한 것만 근거가 된다. B가 만료를 처리하며 저장한 COMMAND_EXPIRED는 근거가 아니다.

**새 시도의 실패는 앞선 시도를 덮지 않는다.** 첫 전달에서 눌렀을 수 있는 명령이 다시 전달된 뒤 STARTED 저장에 실패해 PAGE_LOAD_FAILED로 답하더라도, 그 코드는 첫 전달에서 실행하지 않았다는 근거가 아니다.

INPUT은 DONE이면 제출은 하지 않았지만 칸의 값은 바뀐 것이고, VALUE_MISMATCH처럼 실패해도 값이 바뀌었을 수 있다. 제출하지 않았다는 것이 화면이 그대로라는 뜻은 아니다.

**구현 의존성.** D는 앱에 claim을 연결하기 전에 이 기록을 구현한다(HEDGEV2-62). [PR #34](https://github.com/prgrms-be-devcourse/NBE14-16-2-TEAM2/pull/34)로 구현되어 develop에 병합됐다.

**서버가 보장을 믿는 방법**은 `미확정`이다. 앱 버전 문자열만으로는 믿지 않는다. 정해질 때까지는 모든 앱이 지키지 않는 것으로 보고, 실패 코드를 이유로 확인 필요 표시를 해제하거나 승인을 다시 쓰지 않는다. 비교한 방법은 [Q15](open-questions.md#q15-결과를-알-수-없을-때의-판정과-종료)에 있다.

### 기한 안의 시간 배분 (1.3.0 후보, Q17)

지금 앱의 제한은 스크립트 10초, 화면 멈춤 15초, 이어 읽기 10초여서 모두 쓰면 35초로 기한 30초를 넘는다. 명령의 기한은 그대로 두고 D가 남은 시간에 맞춰 줄이는 **A안을 후보로 채택한다.**

- 쓸 수 있는 시간은 `expiresAt까지 남은 시간 - 결과를 보낼 여유`다. 기한은 만든 때부터 30초이므로 claim을 기다린 시간도 이미 빠져 있다.
- 단계마다 제한 시간은 `min(그 단계의 제한, 쓸 수 있는 시간)`이다. 10초와 15초는 상한으로 남는다. 단계를 시작할 때마다 다시 계산한다.
- 쓸 수 있는 시간이 최소 필요 시간보다 짧으면 읽기와 쓰기 모두 시작하지 않고 COMMAND_EXPIRED로 답한다. 같으면 시작한다. **최소 필요 시간은 시작할지 정하는 기준이지, 모자란 시간을 채워 주는 값이 아니다.**
- 기한이 아직 지나지 않았을 때도 COMMAND_EXPIRED를 쓰므로 1.2.0의 뜻보다 넓다. C는 아직 이 부분에 답하지 않았다.
- 이미 시작한 쓰기는 제한 시간이 지나도 멈췄다고 보지 않는다. 결과를 모르면 RESULT_UNKNOWN이다.
- 이 방법도 결과가 기한 안에 도착한다고 보장하지 않는다. 늦게 온 결과는 위의 늦은 결과 규칙을 따른다.
- 결과를 보낼 여유와 최소 필요 시간은 HEDGEV2-62의 실기기 측정 뒤에 정한다. fixture의 숫자는 계산 예시다.

시작 기한과 결과 기한을 나누는 B안은 채택하지 않고 [Q17](open-questions.md#q17-30초-만료를-서버가-저장하는-방법)에 비교 대안으로만 남긴다.

### 취소한 뒤 확인용 읽기 (1.3.0 후보, Q14)

취소한 작업에는 새 명령을 보내지 않는다(Jira 40). 예외는 이미 전달한 쓰기의 반영 여부를 보는 READ 하나뿐이다. 이 READ는 화면을 바꾸지 않고, 작업을 이어 가지 않으며, 작업 상태도 CANCELED 그대로다. 작업을 이어 가려는 명령이 아니라, [취소 응답](03-task-approval.md#취소와-재개-130-후보-q13)에서 알린 확인 결과를 채팅에 남기기 위한 것이다. 팀이 예외에 동의하지 않으면 READ도 보내지 않고 사용자에게 직접 확인하도록 안내한다.

이 READ는 B의 서버가 만들고 결과도 서버가 판정한다. AgentLoop를 다시 부르지 않는다. B는 READ를 미리 만들지 않고, 지정된 기기가 claim할 때 아래를 모두 만족하면 같은 트랜잭션에서 만들고 전달한 것으로 저장한다. 1~3과 6은 다시 전달할 때도 확인한다.

1. 작업이 CANCELED이고 reconciliationRequired=true
2. 사이트 허용이 유효하고, 쓰기를 전달한 뒤 해제한 적이 없음. 다시 허용했더라도 앞선 작업은 읽지 않음
3. 작업에 지정된 기기의 claim
4. 이미 전달한 쓰기의 결과가 왔거나 TIMEOUT이 됨. 그 전에 만들면 앞선 쓰기에 막힌 채 만료될 수 있음
5. 이 작업에서 취소한 뒤 전달한 READ가 아직 없음
6. 쓰기를 전달한 뒤 같은 기기에 다른 작업의 명령을 전달하지 않았음. 전달했으면 화면이 바뀌어 근거가 될 수 없음. 그래서 확인용 READ를 다른 작업의 명령보다 먼저 전달함
7. 쓰기를 전달한 지 24시간이 지나지 않음

**확인 기간 24시간의 기준**

- 판정하는 순간 반영 여부를 모르는 쓰기 중 **가장 먼저 전달한 것**의 처음 전달 시각부터 센다. 여러 개면 가장 이른 것을 써서 기간이 길어지지 않게 한다.
- 정각 24시간은 지난 것이다(`now >= 전달 시각 + 24시간`). 그 직전에 전달한 READ의 결과는 명령의 30초 기한 안에 오면 판정에 쓴다.
- 취소한 시각이나 만료를 처리한 시각으로 다시 세지 않는다. 다시 전달한 시각도 쓰지 않는다.
- [activeTasks에서 빼는 시각](03-task-approval.md#취소한-작업을-activetasks에-두는-기간-130-후보-q14)도 같은 기준이다.

**기회는 전달 한 번이다.**

- 폰이 꺼져 있어 claim하지 않았거나 전달이 rollback됐으면 기회를 쓰지 않은 것이다.
- 전달했다는 서버의 기록은 폰이 받았거나 실행했다는 뜻이 아니다. claim 응답을 잃었으면 만료 전까지 같은 commandId를 다시 전달하며, 이것은 새 기회가 아니다. D는 같은 commandId의 저장된 결과가 있으면 다시 보낸다.
- 전달한 READ가 실패하거나 만료되면 다시 만들지 않고 사용자에게 직접 확인을 안내한다.
- READ를 만들 수 없거나 확인하지 못했으면 표시를 유지하고 TEXT로 직접 확인을 안내한다.
- 화면을 되찾으려고 OPEN이나 쓰기를 보내지 않는다. 끝난 작업을 다시 활성화하지도 않는다.
- 결과는 [같은 트랜잭션에서 판정하고 화면은 저장하지 않는다](03-task-approval.md#반영-확인-130-후보-q15).

D의 동작:

- [멈춤]을 누르면 그 작업의 명령 중 시작하지 않은 것은 실행하지 않는다. 이미 시작한 쓰기는 되돌리거나 다시 누르지 않고 결과를 보낸다.
- 응답이나 activeTasks가 CANCELED, reconciliationRequired=true이면 foreground에서 claim을 계속하되 그 작업은 READ만 실행한다.
- 승인, 계속, 이어서 하기 버튼을 켜지 않는다. 확인 결과는 TEXT로 온다.
- **앱을 다시 켠 경우(HEDGEV2-62 의존성):** 확인용 READ를 위해 연습 사이트나 새 페이지를 자동으로 열지 않는다. 원래 페이지를 잃었으면 PAGE_LOAD_FAILED로 답하고, 서버는 직접 확인을 안내한다. 새로 열린 빈 신청서는 반영되지 않았다는 근거가 아니다.

C/D 연습 사이트: API와 다른 로컬 포트, URL/포트 설정값 관리. B는 `local` 프로필에서만 설정값의 주소를 시작할 때 `site_permissions`에 넣는다(Q3, HEDGEV2-21). 앱과 서버는 프로토콜·호스트·포트까지 같은 주소를 쓰고, 정확히 같은 주소만 허용한다. 운영 환경에는 넣지 않는다. Android emulator는 10.0.2.2 등 실제 환경 주소를 사용, 운영에서 HTTP 허용 확대 금지. 실제 계정/결제/실사이트 쓰기로 시험하지 않는다.
