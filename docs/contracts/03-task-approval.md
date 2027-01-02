# III. A-B-D 승인·작업 상태·카드

B가 상태/승인/DB/queue 원본을 소유. A는 ask로 의도와 결과를 전달, D는 사용자 입력·카드 UI 담당. C는 허용 사이트와 제출값 검증.

## 공통 HTTP

회원가입·로그인 제외 Bearer, userId는 token principal만. 다른 사용자의 데이터는 404. 요청/답변/승인/resume/browser command는 등록 Device-Id, create/reply/approval/cancel은 Idempotency-Key(공백 없는 1~64 ASCII; UUID 권장). 같은 키·동일 내용은 최초 결과, 다른 내용 409 IDEMPOTENCY_CONFLICT. 성공 DTO에 임의 wrapper 금지; 오류 code,message,errors,details? 기존 CommonErrorCode/BusinessException 사용. API 시각 한국 시간 ISO offset 초 단위, DB UTC Instant.

| endpoint | 계약 |
|---|---|
| POST /api/tasks | task와 enqueue 동일 TX |
| GET /api/messages?before/after/limit | 오래된 순; before/after 동시 금지, limit 1~100 기본 30; hasMore,messages,activeTasks |
| GET /api/tasks/{taskId}?after | 상태/메시지 다시 조회; 409 시 최신 조회 |
| POST /api/tasks/{taskId}/messages | 유효 pendingMessageId 카드 답변만, 중복 방지 |
| POST /api/tasks/{taskId}/approval | body decision APPROVE/REJECT, planVersion 양의 정수, reason nullable 최대500; response taskId,status(APPROVED/REJECTED) |
| POST /api/tasks/{taskId}/cancel | 원자 취소, 동일 키 replay. [응답](#취소와-재개-130-후보-q13) |
| POST /api/tasks/{taskId}/resume | 지정 기기에 대해 AWAITING_APP만 재개; 중복 이벤트 1회. [응답](#취소와-재개-130-후보-q13) |

새로운 요청·답변·취소·재개·등록의 구체 body/응답/오류는 기존 Notion endpoint 상세의 원본을 그대로 읽고 구현한다. 본 계약은 확인하지 않은 DTO를 가정해 복제하지 않는다. 공통 충돌 HTTP 409, stale 버전 전용 code는 Notion 기존 code를 사용(없으면 PLAN_VERSION_MISMATCH). 세부 명세와 계약을 먼저 조정.

## 상태 전이 (ERD 12개)

| 현재 | 사건 | 다음 |
|---|---|---|
| 없음 | 요청·enqueue | RECEIVED |
| RECEIVED | worker 진행권 확보 | PLANNING |
| PLANNING | 읽기 결과 대기/재개 | PLANNING |
| PLANNING/EXECUTING | QUESTION/SITE_PERMISSION/HANDOFF | AWAITING_INPUT |
| AWAITING_INPUT | 유효한 답/계속 | PLANNING (기존 쓰기 권한 자동 재사용 금지) |
| PLANNING | PLAN 저장 | AWAITING_APPROVAL |
| PLANNING | 제출 대상을 확인할 수 없는 PLAN(HANDOFF로 바꿔 저장) | AWAITING_INPUT |
| AWAITING_APPROVAL | 최신 계획 승인 | APPROVED |
| AWAITING_APPROVAL | 거절 | REJECTED |
| APPROVED | worker 검증 후 실행 | EXECUTING |
| PLANNING/APPROVED/EXECUTING | 앱 응답 없음 30초 | AWAITING_APP |
| AWAITING_APP | 지정 기기의 resume | PLANNING 또는 EXECUTING(미확인 쓰기는 READ 우선) |
| EXECUTING | 변경된 값/대상·불일치 | PLANNING, 새 PLAN |
| PLANNING/EXECUTING | 읽기 답변 또는 외부 반영을 검증한 RESULT | COMPLETED |
| 활성 상태 | 확실한 실패/한도 | FAILED |
| 활성 상태 | 취소 | CANCELED |
| AWAITING_INPUT/APPROVAL/APP | 24시간 대기 기한 초과 | EXPIRED |

Terminal = COMPLETED, REJECTED, CANCELED, EXPIRED, FAILED. 되살리지 않는다. 계획 상태는 ERD의 PENDING/APPROVED/DONE/FAILED/CANCELED/SUPERSEDED; 명령 상태는 PENDING/SENT/DONE/FAILED/TIMEOUT/CANCELED. 승인 버전은 task 내 증가. tasks.version은 동시성, planVersion은 사용자 승인 대상.

- 미확인 실행에는 reconciliationRequired=true 후 읽기 확인. CANCELED에서 확인이 필요할 때만 Notion activeTasks에 CANCELED를 포함; 신규 쓰기 발행 및 상태 되살리기는 금지. 해당 사이트 권한이 철회됐거나 24시간 경과한 EXPIRED 상태 등 자동 확인 불가하면 TEXT로 외부 반영 여부 불명을 남기고 사용자가 직접 확인. 알 수 없는 상태를 RESULT의 DONE 또는 FAILED로 추측하지 않는다. 확인되지 않은 결과를 표시하는 UI 별도 상태 추가 없이 TEXT와 reconciliationRequired 사용.
- 승인 실행 권한이 있는 경우에도 B가 task·user·device·최신 승인·권한·expiresAt·version 재검증. DB is_write CHECK는 planned_action_id 존재만 검증한다. 같은 plan에 승인 여러 번 와도 큐는 한 번. 승인 전 쓰기 불가능.

## 반영 여부를 모르는 쓰기 (1.3.0 후보, Q15)

취소, 만료, 재개, 늦은 결과에서 모두 이 기준을 쓴다. 명령에 저장한 errorCode가 아니라 전달 기록과 폰이 보낸 결과 원문(늦은 결과 포함)으로 판정한다.

| 전달한 쓰기의 결과 | 판정 |
|---|---|
| 결과 없음, 또는 RESULT_UNKNOWN | CLICK과 INPUT 모두 반영 여부를 모름 |
| CLICK의 DONE | 서버가 검증한 읽기로 확인할 때까지 반영 여부를 모름 |
| INPUT의 DONE | 제출하지 않음. 칸의 값은 바뀜 |
| 그 밖의 실패 | [미실행의 근거](02-browser.md#시작-기록과-미실행의-근거-130-후보-q15)가 있으면 제출하지 않음. 근거가 없으면 이 결과로 표시를 켜지도 끄지도 않음 |

- reconciliationRequired는 작업 전체의 값이다. 취소, 30초 만료, 24시간 만료, 재개, 끝난 작업에 결과가 도착할 때 그 작업의 모든 쓰기를 다시 판정하고, 하나라도 반영 여부를 모르면 true다.
- 진행 중인 작업에서 CLICK이 DONE이면 바로 true로 바꾸지 않고 이어서 읽는다. 읽기 전에 취소되거나 만료되면 그때 true가 된다.
- 진행 중인 작업에 늦은 결과가 오면 저장만 하고 재개할 때 다시 판정한다. 늦은 결과가 작업을 깨우지 않는다.
- 늦게 도착한 READ의 화면은 표시를 해제하는 근거로 쓰지 않는다. 언제의 화면인지 확인할 수 없기 때문이다.
- 표에서 "제출하지 않음"은 외부에 제출하지 않았다는 뜻일 뿐이다. 칸의 값이 일부 바뀌었을 수는 있다.
- 자동 판정은 반영 여부를 모르는 쓰기가 하나라도 남아 있으면 표시를 해제하지 않는다. 사용자가 답한 쓰기는 [사용자 확인](#사용자-확인으로-종료-130-후보-q15)의 규칙을 따른다.
- 끝난 작업의 표시는 true에서 false로만 바뀐다. 작업 상태와 저장한 최초 응답은 그대로다. 확인이 끝난 뒤 늦은 결과가 와도 다시 true로 바꾸지 않는다.
- 제출하지 않았다고 판정해도 자동으로 다시 실행하지 않는다. 승인을 다시 쓸 수 있는지는 아래의 이미 쓰인 승인 목록을 따른다.

## 취소와 재개 (1.3.0 후보, Q13)

본문, 상태 코드, 오류 코드는 Notion 원문 [작업 취소](https://app.notion.com/p/43f6caa1398381c4ba2df1ba22f984f4), [작업 이어서 하기](https://app.notion.com/p/43f6caa139838154afcadc40b66490c4)를 2026-12-25에 읽고 옮겼고 2026-12-28에 다시 대조했다. 새로 만든 필드나 코드는 없다.

| | 취소 | 재개 |
|---|---|---|
| 헤더 | Bearer, Idempotency-Key 필수. Device-Id 없음 | Bearer, Device-Id 필수. Idempotency-Key 없음 |
| 요청 본문 | 없음 | 없음 |
| 성공 | 200 취소 완료 | 202 재개함, 200 이미 진행 중(지금 상태를 돌려줌) |
| 성공 본문 | taskId, status=CANCELED, reconciliationRequired | taskId, status, reconciliationRequired |
| 400 | COMMON_INVALID_INPUT(키 누락) | COMMON_INVALID_INPUT(Device-Id 누락), DEVICE_NOT_REGISTERED |
| 401, 404 | COMMON_UNAUTHORIZED, COMMON_NOT_FOUND(다른 사용자의 작업 포함) | 같음 |
| 409 | INVALID_STATE(이미 끝난 작업), IDEMPOTENCY_CONFLICT | DEVICE_MISMATCH(다른 폰에서 시작한 작업), INVALID_STATE(답변·승인 대기, 이미 끝난 작업) |

**취소**

- 취소, 제안 취소, 명령 취소, 안내 메시지, receipt를 함께 커밋한다. PENDING 명령은 CANCELED로 바꾸고, SENT 명령은 확인 근거이므로 그대로 두되 다시 전달하지 않는다.
- reconciliationRequired는 전달한 쓰기의 반영 여부를 알 수 없으면 true다. claim과 동시에 오면 작업 행 잠금 순서대로 처리한다. 취소가 먼저면 전달하지 않고, claim이 먼저면 전달한 것으로 본다.
- 같은 키로 다시 보내면 그사이 확인이 끝났더라도 **처음 응답의 reconciliationRequired를 그대로** 돌려준다([최초 응답 저장](#최초-응답-저장-130-후보-q13)). 지금 상태는 대화 조회로 확인한다. 다른 키로 다시 취소하면 409 INVALID_STATE.

**재개**

- 지정 기기가 없는 작업이면 요청한 폰으로 정한다(Notion). 이미 지정된 기기는 바꾸지 않는다.
- 같은 재개가 여러 번 와도 큐 등록은 한 번이고, 나중 요청은 200을 받는다.
- 24시간 기한이 지났으면 만료 처리가 아직 돌지 않아 상태가 AWAITING_APP이어도 재개하지 않고 409 INVALID_STATE로 답한다. `now >= expiresAt`이면 지난 것이다. Notion에는 이 경우가 따로 없어, 이미 끝난 작업과 같은 코드를 쓴다.
- 다른 폰의 요청이면 기한이 지났더라도 409 DEVICE_MISMATCH가 먼저다.
- D는 EXECUTING과 reconciliationRequired=true를 함께 받으면 "실행 중"이 아니라 "확인 중"으로 표시한다.

재개한 뒤의 상태는 위에서부터 처음 맞는 줄을 따른다.

| 조건 | 다음 상태 | 쓰기 |
|---|---|---|
| [반영 여부를 모르는 쓰기](#반영-여부를-모르는-쓰기-130-후보-q15)가 있음. 또는 실패했지만 미실행의 근거가 없어 표시가 유지됨 | EXECUTING, reconciliationRequired=true | 금지. 읽기로 먼저 확인 |
| 승인이 유효함 | EXECUTING | 기존 승인으로 가능. 화면·대상 검사는 02 그대로 |
| 그 밖 | PLANNING | 새 승인 필요 |

첫째 줄의 EXECUTING은 **확인하려고 읽는 것**만 뜻하며 쓰기 권한이 아니다. 승인이 남아 있어도 reconciliationRequired=true인 동안에는 새 쓰기를 만들거나 전달하지 않는다. 재개 응답은 그 순간의 상태이고, 이후의 상태는 대화 조회로 확인한다.

이 표는 Notion과 다르다. Notion은 승인 후에 멈춘 작업을 모두 EXECUTING으로 돌려주지만, 후보는 승인이 이미 쓰였거나 폐기됐으면 PLANNING으로 돌려준다([Q13](open-questions.md#q13-취소재개의-응답)).

승인이 유효하다는 것은 최신 planVersion이 승인됐고, 그 뒤 다른 카드나 답변으로 폐기되지 않았으며, 아직 쓰이지 않았다는 뜻이다. 제안의 상태가 APPROVED라는 것만으로 판단하지 않는다. 그 승인으로 만든 명령 중 아래가 하나라도 있으면 이미 쓰인 승인이다.

- 제출 CLICK이 DONE
- 만료된 쓰기. 전달하지 않은 것도 포함
- ELEMENT_NOT_FOUND, PAGE_LOAD_FAILED가 아닌 코드로 실패한 쓰기. [미실행의 근거](02-browser.md#시작-기록과-미실행의-근거-130-후보-q15)가 없으면 이 두 코드도 포함. INPUT은 아래의 예외를 따름
- 전달했지만 아직 결과가 없는 쓰기, 전달한 뒤 취소된 쓰기
- 여러 칸을 채우다가 다음 칸으로 이어지지 못한 INPUT. 일부만 채운 화면에서 이어 쓰지 않음
- B가 보내지 않고 거절하면서 승인을 폐기한 기록

늦은 결과로 제출하지 않았음이 밝혀져도 만료된 쓰기의 승인은 되살아나지 않는다.

미실행의 근거는 서버가 센 전달 횟수로 판단한다([02](02-browser.md#시작-기록과-미실행의-근거-130-후보-q15)). 한 번만 전달한 쓰기가 ELEMENT_NOT_FOUND나 PAGE_LOAD_FAILED로 실패했으면 그 승인을 다시 쓸 수 있다. 이 규칙과 전달 횟수는 함께 적용한다.

**INPUT의 예외 (B 제안, C·D 동의(2027-01-01). A 확인 필요).** INPUT은 전달 횟수가 2 이상이거나 모르더라도 아래를 **모두** 지키면 기존 승인으로 이어서 쓸 수 있다. 팀이 확정한 규칙이 아니다.

- 제시간에 온 ELEMENT_NOT_FOUND나 PAGE_LOAD_FAILED의 실패다. 다른 코드이거나 늦게 온 실패면 새 승인이 필요하다.
- 작업에 반영 여부를 모르는 쓰기가 없다. 기존 승인만이 아니라 **작업 전체**를 본다. 미실행의 근거 없이 실패한 CLICK은 표시가 꺼져 있거나 앞선 승인의 쓰기여도 여기에 넣어, 하나라도 있으면 예외를 쓰지 않는다(B가 구체화, C는 금지에 동의하고 범위를 작업 전체로 제안(2027-01-02). D 확인 필요).
- 실패한 뒤 화면을 다시 읽었고, 그 화면의 주소와 칸 구성이 승인한 화면과 같다. 다시 읽지 않았거나 비교할 수 없으면 쓰지 않는다.
- 같은 승인에 이미 쓰인 것으로 판정되는 다른 쓰기가 없다.

**예외는 INPUT에만 해당하고 CLICK에는 적용하지 않는다**(C, D). CLICK은 앞선 전달에서 제출했을 수 있다. 새 쓰기도 지금처럼 서버가 승인과 화면을 다시 확인한 뒤에만 만들며, 제출 직전에 승인한 값을 화면의 값과 모두 비교한다. 이미 끝났거나 다른 카드와 답변으로 폐기된 승인은 되살리지 않는다. 재개할 때 이 예외를 쓸지는 정하지 않았다. 정하기 전에는 위의 재개 표대로 PLANNING이다. fixture의 `sameScreen`은 서버가 두 화면을 비교한 결과를 적은 것이며 요청의 필드가 아니다.

**예외를 켜는 때 (B 제안, C 동의(2027-01-02). A 확인 필요).** INPUT의 예외는 P2보다 먼저 켜지 않는다. P2는 근거 없이 실패한 CLICK의 중복 제출을 막는 별도 후보다(HEDGEV2-71). 예외로 INPUT을 다시 쓰면 CLICK까지 이어지는 경로가 늘기 때문이다. 위의 조건을 서버가 모두 확인할 때만 켠다(B가 구체화).

**develop의 지금 재사용은 이 예외가 아니다.** 셋을 구분한다(코드와 서버 후보의 시험으로 확인, 2027-01-02. 서버 후보는 병합되지 않음). 모두 제시간에 온 ELEMENT_NOT_FOUND나 PAGE_LOAD_FAILED의 실패다.

| | develop의 지금 동작 | P2를 켠 서버 후보 | 이 예외 |
|---|---|---|---|
| 기존 승인을 다시 쓰는 쓰기 | INPUT과 CLICK. 전달 횟수를 보지 않음 | INPUT은 횟수를 보지 않음. CLICK은 한 번 전달한 것만 | INPUT만 |
| 작업에 근거 없이 실패한 CLICK이 있을 때 | 막지 않음 | 작업 전체에서 막음 | 작업 전체에서 막음 |
| 주소나 칸 구성이 바뀌었을 때 | 막음 | 막음 | 막음 |
| 실패한 뒤 화면을 다시 읽었는지 | **확인하지 않음** | **확인하지 않음** | 필요함 |

따라서 P2를 켜도 예외의 조건을 모두 지킨 것이 아니다. 화면을 다시 읽었는지 확인하는 일은 HEDGEV2-40의 범위이며 아직 없다. 아래는 정하지 않았다(A 확인 필요).

- develop의 지금 동작을 P2 전까지 그대로 둘지 먼저 막을지(C의 질문). 예외를 켜지 않는다는 규칙만으로는 지금 동작이 바뀌지 않는다.
- 화면을 다시 읽는 확인이 없는 채로 P2를 켤 때, INPUT의 지금 재사용을 그대로 둘지.

**알려진 한계 (C, D 동의).** 입력하는 것만으로 외부에 저장하거나 항목을 추가하는 페이지는 미리 알아낼 수 없다. 페이지가 등록한 동작을 스크립트로 조회할 수 없기 때문이다(C, D). 같은 값을 덮어쓰는 페이지는 결과가 같지만, 입력할 때마다 항목이 쌓이는 페이지는 INPUT을 다시 실행하면 중복된다. 새 승인을 받아도 막지 못한다. 제출 버튼이 없어 대상을 확인할 수 없는 페이지는 지금도 PLAN 단계에서 HANDOFF가 된다(C). "제출하지 않음"이라는 INPUT의 판정은 제출 버튼을 누르지 않았다는 뜻이며, 이런 페이지에 저장되지 않았다는 보장이 아니다.

## 반영 확인 (1.3.0 후보, Q15)

반영 여부는 두 가지 근거로만 정한다. **서버가 검증한 읽기**와 **사용자의 명시적인 확인**이며, 둘을 구분해 기록한다. CLICK의 DONE, 늦은 결과, 모델의 말로는 완료하지 않는다. CLICK이 DONE이면 이어서 읽어 확인한다.

**서버가 검증한 읽기.** 병합된 HEDGEV2-18([PR #30](https://github.com/prgrms-be-devcourse/NBE14-16-2-TEAM2/pull/30))의 동작을 기준으로 한다.

| 사이트 | 판정 |
|---|---|
| 연습 사이트 | 제출로 열린 완료 화면과 이어서 읽은 화면이 모두 정해진 완료 주소와 제목일 때만 반영됨. 하나라도 없으면 알 수 없음 |
| 그 밖의 사이트 | 항상 알 수 없음. 이름이나 이메일 등 승인한 값이 화면에 보여도 완료로 보지 않음 |

비활성화된 폼, 인증 대기, 실패 안내 화면에도 승인한 값이 남기 때문이다. 일반 사이트의 완료 근거와 새 화면 필드는 1.3.0에 넣지 않고 [Q15](open-questions.md#q15-결과를-알-수-없을-때의-판정과-종료)에 별도 인터페이스 안건으로 둔다.

| 확인 결과 | 활성 작업 | CANCELED 작업 |
|---|---|---|
| 읽기로 반영을 확인했고, 반영 여부를 모르는 다른 쓰기가 없음 | RESULT(DONE), COMPLETED | TEXT로 알리고 표시만 해제. 상태는 그대로 |
| 제출하지 않았음이 입증되고, 반영 여부를 모르는 다른 쓰기가 없음 | 재개할 때 표시 해제. 자동 재실행 없음 | TEXT로 알리고 표시만 해제. 상태는 그대로 |
| 근거가 부족하거나 읽을 수 없음, 또는 다른 쓰기가 남음 | reconciliationRequired 유지, QUESTION으로 사용자에게 확인 요청(Jira 41). 불명 쓰기가 INPUT뿐이면 [카드 없이 끝냄](#사용자-확인으로-종료-130-후보-q15) | 표시를 유지하고 TEXT로 직접 확인 안내 |

- **끝난 작업의 화면:** 작업이 끝나면 화면을 지우는 규칙을 유지한다. 취소한 작업의 확인용 READ는 결과를 저장하는 트랜잭션에서 화면을 판정하고, 화면은 저장하지 않는다. 저장한 뒤 다시 읽어 판정하지 않는다.
- **지금의 한계:** 완료 판정에는 제출로 열린 화면도 필요한데, 취소하면 그 화면이 지워지고 만료된 제출은 처음부터 화면이 없다. 그래서 병합된 규칙을 그대로 쓰면 취소한 작업의 READ는 항상 "알 수 없음"이 되어 TEXT로 직접 확인을 안내한다. 41이 화면 대신 판정에 필요한 값만 남길지는 [Q15](open-questions.md#q15-결과를-알-수-없을-때의-판정과-종료)에 있다.
- 사이트 허용을 해제한 뒤에는 확인용 읽기도 하지 않고 TEXT로 직접 확인을 안내한다. 실행 중이거나 결과를 확인하는 작업이 있으면 해제를 409 EXECUTION_IN_PROGRESS로 막는 현행 동작은 바꾸지 않는다([Q16](open-questions.md#q16-결과를-확인하는-동안의-사이트-허용-해제)).

### 사용자 확인으로 종료 (1.3.0 후보, Q15)

서버가 확인하지 못한 활성 작업은 QUESTION 카드로 사용자에게 묻고, 답에 따라 서버가 끝낸다. A가 제안하고 D가 동의했다. AgentLoop를 다시 부르지 않으며, 새 쓰기를 만들거나 다시 제출하지 않는다.

| 사용자의 답 | 상태 | reconciliationRequired |
|---|---|---|
| 반영됐다고 명시 | COMPLETED | 해제 |
| 반영되지 않았다고 명시 | FAILED | 해제 |
| 잘 모르겠음, 또는 뜻이 분명하지 않은 답 | AWAITING_INPUT 그대로 | 유지 |

**답으로 인정하는 조건.** 모두 같은 트랜잭션에서 작업 행을 잠근 뒤 확인한다.

1. 본인의 작업이고 지정된 기기다. 아니면 404.
2. 작업이 AWAITING_INPUT이다. 아니면 409 INVALID_STATE.
3. 답한 카드가 지금 기다리는 카드(pendingMessageId)이고 24시간 기한 안이다. 다른 카드면 409 QUESTION_OUTDATED, 기한이 지났으면 409 INVALID_STATE.
4. 그 카드가 이 작업의 쓰기를 확인하려고 **서버가 만든 카드**다. 모델도 QUESTION을 만들므로 글이나 선택지 이름으로 구분하지 않고, 카드를 저장할 때 남긴 서버 내부 값으로 구분한다. 1~3을 지켰지만 서버가 만든 카드가 아니면 위 표를 적용하지 않고 일반 질문의 답으로 처리한다. fixture의 `card`는 이 서버 내부 값을 적은 것이며 요청의 필드가 아니다. `card`를 적지 않은 사례를 서버 확인 카드로 읽는 것은 기존 사례를 그대로 두려는 fixture의 줄임일 뿐이고, 실제 요청에서 카드 종류를 클라이언트가 정하거나 값이 없을 때 서버 확인 카드로 본다는 뜻이 아니다.

**모델이 고른 QUESTION (A 제안, D 동의).** 반영 여부를 모르는 쓰기가 있는 작업에서 모델이 QUESTION을 고르면, B는 모델의 카드를 저장하지 않고 위의 서버 확인 카드를 보낸다. 사용자가 같은 확인을 두 번 받지 않게 하려는 것이다. 여기서 반영 여부를 모르는 쓰기에는 [위의 표](#반영-여부를-모르는-쓰기-130-후보-q15)에 해당하는 쓰기와 함께, 실패했지만 미실행의 근거가 없어 표시가 유지된 쓰기도 포함한다([재개의 첫째 줄](#취소와-재개-130-후보-q13)과 같은 조건). 표시가 꺼진 작업에 근거 없이 실패한 쓰기만 있으면 해당하지 않는다. 그 실패는 표시를 켜지 않기 때문이다.

1. 반영 여부를 모르는 쓰기가 남아 있다. 또는 실패했지만 미실행의 근거가 없어 표시가 유지되고 있다.
2. 모델이 QUESTION을 고른다.
3. B가 서버의 확인 카드로 바꿔 저장한다. 기다리는 카드는 이것 하나다.
4. 사용자가 답한다.
5. 이 절의 표와 조건대로 서버가 상태를 정한다.

1에 해당하지 않으면 모델의 QUESTION을 지금처럼 그대로 보여 주고, 그 답은 PLANNING으로 간다. 바꿀지는 카드를 저장할 때 서버가 전달 기록과 결과, 표시로 판정하며 모델의 글이나 선택지를 보지 않는다. **모델의 카드에 온 답은 쓰기를 다시 판정하지 않는다(C 제안, A·D 동의).** 선택지의 ID나 글이 `APPLIED`와 같아도 확인으로 보지 않는다. 표시와 명령 기록, 이미 쓰인 승인은 그 답으로 바뀌지 않으며, 다시 전달된 뒤 실패해 표시 없이 남은 쓰기가 있어도 같고, 그 쓰기가 CLICK이든 INPUT이든 같다(A, 12/31). 다시 쓰려면 새 승인이 필요하다. 답한 뒤에는 PLANNING이므로 [INPUT의 예외](#취소와-재개-130-후보-q13)도 쓰지 않는다. A는 모델이 직접 묻지 않도록 지시문과 가짜 LLM을 HEDGEV2-41에 맞춰 고치고, B는 모델이 지시를 어겨도 위와 같이 처리한다. QUESTION이 아닌 도구는 이 규칙의 대상이 아니다. 불명 쓰기가 INPUT뿐이면 카드로 바꾸지 않고 아래의 "칸만 채운 작업"대로 끝낸다.

응답은 기존 답변 API와 같은 202와 `taskId`, `status`이고, 이 카드에서는 `status`가 COMPLETED, FAILED, AWAITING_INPUT, PLANNING일 수 있다. 오류 코드는 HEDGEV2-20의 구현과 같다. 같은 키의 재전송에는 최초 응답을 돌려준다. 새 키로 다시 답하면 작업이 이미 끝났으므로 409이고 상태는 바뀌지 않는다.

**카드와 기록 (B 기술 결정 제안).** HTTP 필드와 DB 컬럼은 늘리지 않는다.

- 카드는 기존 QUESTION이고 선택지는 `APPLIED`, `NOT_APPLIED`, `UNSURE` 세 개다(D 동의). 앱은 ID를 해석하지 않고 `{messageId, optionId}`로 돌려보낸다. **서버가 만든 선택지를 고른 것만** 명시적인 확인이다. 직접 적은 글은 내용과 관계없이 "분명하지 않은 답"으로 보고 대화에만 남긴다.
- 앱은 확인 카드와 일반 질문을 구분하지 못하고 둘 다 글로 답할 수 있다(D). 그래서 확인 카드에 글이 오면 서버가 버튼으로 골라 달라는 TEXT를 보낸다(D 제안, B가 구체화. A 확인 필요). 글에서 선택지를 추측하지 않으며 카드, 24시간 기한, 표시, 기록은 그대로다. 모델의 카드에 적은 글은 지금처럼 일반 질문의 답이다. 문구는 정하지 않았다.
- 어떤 쓰기를 묻는 카드인지(commandId 목록)는 `task_messages.payload`의 서버 내부 값으로 저장하고 HTTP에는 내보내지 않는다. PLAN의 승인 스냅샷과 같은 방식이다.
- 근거의 종류는 화면 판정과 섞지 않는다. 사용자의 답은 HEDGEV2-20이 답 메시지에 남기는 카드 번호와 선택지로 구분하고, 끝났다는 안내는 RESULT가 아니라 TEXT로 적어 사용자가 확인한 결과임을 밝힌다.
- 카드 하나에는 같은 제출 대상의 쓰기만 묶는다.

**여러 쓰기가 남은 경우**

- 답을 저장하는 순간 작업의 모든 쓰기를 다시 판정한다. 카드가 묻지 않은 쓰기가 남아 있으면 답은 기록하되 작업을 끝내지 않고 표시도 유지하며, 남은 쓰기를 묻는 새 카드를 보낸다.
- 모두 확인됐을 때만 끝낸다. 답이 서로 다르면 가장 나중에 승인한 계획의 쓰기로 상태를 정하고, 나머지 결과는 TEXT로 알린다. (B 제안. A, D 동의)
- 카드를 보낸 뒤 늦은 결과가 와서 답하는 순간 불명 쓰기가 하나도 없으면, 답은 대화에만 남기고 작업을 끝내지 않는다. 표시를 해제하고 현행 규칙대로 PLANNING으로 돌아가 루프를 다시 실행한다. 다시 쓰려면 새 승인이 필요하다. (B 제안. A, D 동의)

**칸만 채운 작업은 확인 카드 없이 FAILED로 끝낸다 (A 제안, B 지지, D 동의).** 불명 쓰기가 INPUT뿐이면 제출한 적이 없으므로 위의 COMPLETED와 FAILED를 적용하지 않는다. 입력값이 바뀐 것과 외부에 제출된 것은 다르기 때문이다. 확인 카드를 보낼 차례에 카드를 만들지 않고 서버가 FAILED로 끝내며, "칸의 값은 바뀌었을 수 있어요"라는 뜻의 안내를 TEXT로 남긴다. 앱은 그 글을 그대로 보여 준다(D). 모델이 QUESTION을 골랐을 때도 같으며, 이때 모델의 카드와 확인 카드를 모두 보내지 않는다(A, 12/31). AgentLoop를 다시 부르지 않고 새 쓰기도 만들지 않는다. 지금도 승인만 받고 제출하지 않은 작업은 FAILED로 끝나며, 현행 전이표의 "활성 상태 → FAILED"이므로 새 전이가 필요 없다([Q15](open-questions.md#q15-결과를-알-수-없을-때의-판정과-종료)).

| 구분 | 조건 | 처리 |
|---|---|---|
| 제출 CLICK의 결과를 모름 | 불명 쓰기에 CLICK이 하나라도 있음 | 확인 카드. 위의 규칙 |
| INPUT만 모름 | 불명 쓰기가 모두 INPUT이고, 제출 CLICK은 전달한 적이 없거나 제출하지 않았음이 입증됨 | 카드 없이 FAILED. TEXT로 안내 (A 제안, D 동의) |
| INPUT과 CLICK이 섞임 | 첫째 줄에 해당 | 확인 카드. 상태는 CLICK의 답으로 정하고 INPUT은 상태를 정하지 않음 (B 제안, A·D 동의) |

끝낼 때 reconciliationRequired는 해제한다(B 제안, A·D 동의). 제출한 적이 없기 때문이다. 확인용 READ는 취소한 작업에만 있어, 표시를 남기면 늦은 결과가 오지 않는 한 해제되지 않는다. 안내 문구는 정하지 않았다. 안내는 값이 바뀌었을 수 있다는 것만 알리며, 서버는 칸의 값을 되돌리지 않고 되돌렸다고 안내하지도 않는다. 끝낸 작업의 쓰기는 다시 전달하지 않고, 새 승인 없이 새 쓰기를 만들지도 않는다. 불명 쓰기에 CLICK이 섞였거나 제출 여부를 모르면 이 규칙을 적용하지 않는다. 확인 카드를 이미 보낸 뒤에 불명 쓰기가 INPUT만 남은 경우는 정하지 않았다.

**표시가 꺼진 작업의 실패한 INPUT (C 제안, D 동의(2027-01-01). A 확인 필요).** 표시가 꺼져 있고 남은 쓰기가 미실행의 근거 없이 실패한 INPUT뿐이면 위의 "칸만 채운 작업"을 적용하지 않는다. 그 실패는 표시를 켜지 않기 때문이며, 모델이 고른 QUESTION을 바꾸지 않는 조건과 같다. 화면을 다시 읽은 판정이 알 수 없음이어도 작업을 끝내지 않고 이어 간다. 기존 승인은 [INPUT의 예외](#취소와-재개-130-후보-q13)를 모두 지킬 때만 다시 쓰고, 아니면 새 승인이 필요하다. 결과가 없거나 RESULT_UNKNOWN인 INPUT은 여기에 해당하지 않고 위의 규칙대로 끝낸다. 근거 없이 실패한 쓰기에 CLICK이 있는 경우는 여기서 정하지 않는다. 제출했을 수 있으므로 HEDGEV2-41의 중복 제출 방지와 함께 정한다.

**분명하지 않은 답**

- 같은 카드를 그대로 두어 다시 답할 수 있게 한다. 24시간 기한은 늘리지 않는다. 남은 쓰기를 묻는 새 카드도 처음 기한을 이어받는다.
- 서버는 같은 것을 묻는 새 카드를 만들지 않는다. 앱은 답한 뒤 최신 대화를 받아, 같은 카드를 계속 기다리면 다시 답할 수 있게 한다(A, D 동의). 앱의 수정은 병합된 PR #39(`c6f66fb`)에 들어가지 않은 D의 후속이며, 그 전의 앱은 답한 카드를 잠근다.
- 기한이 지나면 EXPIRED로 끝나고 표시는 유지된다.

**이미 끝난 작업.** CANCELED와 EXPIRED는 과거의 결과가 확인돼도 그대로다. 끝난 작업에는 기다리는 카드가 없으므로 지금의 API로는 사용자의 확인을 받을 수 없다. 기록할 방법이 필요하면 상태 변경과 별개인 새 인터페이스 안건으로 다룬다.

#### 상태 전이표 변경 후보

위 규칙에는 [현행 전이표](#상태-전이-erd-12개)에 없는 전이가 필요하다. **현행 표는 고치지 않았고, 아래는 별도 변경 후보다.**

| 현재 | 사건 | 다음 | 현행과의 충돌 |
|---|---|---|---|
| AWAITING_INPUT | 사용자가 반영을 확인 | COMPLETED | 충돌. 현행 표는 유효한 답을 모두 PLANNING으로 보내고, 병합된 `TaskStatus`도 이 전이를 막음 |
| AWAITING_INPUT | 사용자가 미반영을 확인 | FAILED | 의미가 넓어짐. `TaskStatus`는 이미 허용하지만 현행 FAILED는 서버가 확인한 확실한 실패임 |
| AWAITING_INPUT | 분명하지 않은 답, 또는 다른 쓰기가 남음 | AWAITING_INPUT | 충돌. 현행 표는 PLANNING이고, 병합된 코드는 같은 상태로의 전이를 막음 |

A는 세 전이에 모두 동의했다(12/29). D는 앱이 처리할 수 있다고 답했다(12/31). 답한 뒤 대화를 다시 조회하므로 COMPLETED와 FAILED는 지금 앱 그대로 처리되고, AWAITING_INPUT을 유지하는 전이는 같은 카드에 다시 답하게 하는 앱 수정이 필요하다. 후보에 대한 답이며 현행 표와 제품 코드는 그대로다.

"알 수 없는 상태를 DONE 또는 FAILED로 추측하지 않는다"는 현행 규칙은 그대로다. 사용자가 명시적으로 확인한 경우만 추측이 아닌 것으로 본다. 일반 질문의 답은 지금처럼 PLANNING으로 간다. 병합된 `TaskStateService.answer()`는 모든 답을 PLANNING으로 보내고 루프를 등록하므로, 이 카드의 답은 40의 별도 메서드로 처리해야 한다([01](01-worker.md#앱이-응답하지-않을-때와-재개-130-후보-hedgev2-4041)).

### 취소한 작업을 activeTasks에 두는 기간 (1.3.0 후보, Q14)

- CANCELED이고 reconciliationRequired=true인 작업은 [확인 기간 24시간](02-browser.md#취소한-뒤-확인용-읽기-130-후보-q14) 동안만 activeTasks에 넣는다. 정각부터 뺀다.
- 목록에서 빠져도 reconciliationRequired, 명령 기록, 메시지는 지우거나 바꾸지 않는다. 확인됐다는 뜻이 아니다.
- EXPIRED는 지금처럼 넣지 않는다.

## 승인 스냅샷·카드

Notion 메시지: id, taskId, role=USER/AGENT, type=TEXT/QUESTION/SITE_PERMISSION/PLAN/HANDOFF/RESULT, content, payload(TEXT null), createdAt.
activeTasks: taskId,status,planVersion?,pendingMessageId?,expiresAt?,reconciliationRequired. nullable 값은 null.
D는 activeTasks 및 pendingMessageId/version으로 지난 버튼을 끄고, 409에서 재조회 후 사용자에게 다시 선택시키며 자동 승인 금지. 진행 중 2초 조회.

| type | 기존 payload |
|---|---|
| TEXT | null |
| QUESTION | options[{id,label}] (없으면 []) |
| SITE_PERMISSION | siteOrigin, options[{id:ALLOW/DENY,label}] |
| PLAN | planVersion, siteOrigin, targetUrl, title, fields[{label,value}], reason |
| HANDOFF | reason(LOGIN/VERIFICATION/CAPTCHA/PAYMENT/BLOCKED), siteOrigin, options[{id:CONTINUE,label}] |
| RESULT | planVersion, siteOrigin, targetUrl, status(DONE/FAILED), title, fields[{label,value}] |

D는 fields 순서대로 그린다. 모르는 type에는 content만. SITE_PERMISSION은 화면 글이 서버·AI 모델 공급자에 전달된다는 안내를 항상 표시. 비밀번호/쿠키/인증 토큰은 전송 금지.

D06 확장: PLAN payload에는 명확한 제출 대상 `target` 문자열을 서버가 제공, D는 title과 구분해 승인 전 표시한다. `fields`에는 실제 제출 값만; 대상 설명을 입력 값으로 혼입하지 않는다. A AskCall.target과 C 실제 대상 검증 결과를 연결. 승인 시 사용자에게 표시된 정확한 대상과 값의 불변 스냅샷을 보존한다.
PLAN을 저장할 때 `submitNo`가 최신 화면의 `submissionTargets`에 없으면 B는 PLAN 대신 HANDOFF를 저장한다(Q7). 실행할 수 없는 일을 사용자가 승인하지 않게 하려는 것이다. 이때 HANDOFF의 `reason`은 기존 값 `BLOCKED`를 쓴다. 입력할 칸의 이름이 같거나 없어 HANDOFF로 넘길 때도 같다(Q10).
B는 승인 당시의 구조/target(actionUrl,method,contextLabel) 및 PLAN reference를 `task_messages.payload`의 내부 immutable metadata에 저장하고 HTTP DTO에는 공개 카드 필드만 투영한다. taskId+planVersion의 단일 PLAN을 원자적으로 보장. 결과 화면은 작업 종료 후 삭제. 기존 테이블로 입증하지 못하면 별도 migration을 팀과 조정(기존 V1/V2 수정 금지).

## 멱등성 (D05)

B는 command_receipts에 userId+requestKey unique, method/endpoint/target/device(해당시)/정규화 body hash를 저장하고 상태 변경·메시지·queue 등록·receipt를 원자화한다. 같은 key로 retry하면 최초 HTTP status와 body를 그대로, 다른 hash는 409. 승인은 서로 다른 key로 중복돼도 상태 전이 한 번.
기존 receipt에 response body 컬럼이 없으므로 immutable DTO로 정확히 재구성할 수 있음을 테스트하고, 그렇지 않으면 다음 합의된 migration으로 response snapshot을 추가한다(이 계약 PR에는 DB 변경 없음). 보안 정보나 불필요한 화면 자료는 receipt에 넣지 않는다. 타 사용자 결과 노출 금지. 보존/정리 정책은 TTL과 앱 retry 범위를 고려해 구현 티켓에서 확인하고 합의.

### 최초 응답 저장 (1.3.0 후보, Q13)

같은 키에는 최초 응답을 그대로 돌려준다(Jira 22). 취소 응답의 reconciliationRequired는 나중에 바뀌므로 작업의 지금 상태에서 다시 만들지 않고, 처음 응답을 receipt에 저장한다. **B 내부 저장 방식의 후보이며 HTTP 형식은 바뀌지 않는다.**

- **저장 구조:** `command_receipts`에 `response_body JSON NULL` 하나를 새 migration으로 추가한다. `response_code`와 본문을 함께 돌려준다. 응답 정보를 `result_type`에 넣지 않는다. `result_type`과 `result_id`는 ERD대로 결과의 종류와 ID다.
- **같은 응답의 기준:** 상태 코드와 JSON의 값이 같으면 같은 응답이다. 키의 순서와 공백은 비교하지 않는다.
- **저장할 값:** 응답 DTO에 있는 `taskId`, `status`, `reconciliationRequired`만 넣는다. 다른 필드가 필요한 API가 생기면 그때 이 목록을 늘린다. 요청 원문, 입력값, 화면, 토큰, 메시지는 넣지 않는다.
- **바꾸지 않음:** 한 번 저장한 응답은 확인이 끝나거나 작업이 만료돼도 고치지 않는다.
- **오류 응답은 저장하지 않음:** D의 의견이고(A는 Q13 전체에 동의) B도 추천한다. D05는 상태 변경과 receipt를 함께 커밋하라고 하는데, 오류면 상태 변경이 rollback되므로 receipt도 남지 않는다. 같은 키로 다시 보내면 처음 요청으로 처리한다. Jira 22 원문의 "최초 응답"에 오류가 포함되는지는 원문을 열지 못해 확인하지 못했다(`UNKNOWN`).
- **동시 요청:** 같은 키가 함께 오면 한 요청만 커밋된다. 나머지는 rollback된 뒤 저장된 최초 응답을 읽는다. 내용이 다르면 409 IDEMPOTENCY_CONFLICT.
- **rollback:** 상태 변경, 메시지, 큐, receipt와 본문을 함께 커밋한다. 본문을 저장하지 못하면 모두 rollback하고, 다음 요청을 처음 요청으로 처리한다.
- **새 기록:** 작업 생성, 답변, 승인·거절, 취소 모두 본문을 반드시 저장한다. 요청 해시와 키의 의미는 바꾸지 않는다.
- **본문 없는 옛 기록:** 22번이 지금 형식(`result_type`에 작업 상태를 저장)으로 먼저 병합됐을 때만 생긴다. 그때 만들어진 작업 생성·답변·승인·거절 기록만 그 값으로 응답을 다시 만든다. 취소 기록에 본문이 없으면 추측해서 만들지 않는다. 22번을 병합하기 전에 이 컬럼을 넣으면 이 규칙은 필요 없다.
- **복원의 한계:** MySQL의 JSON은 키 순서를 바꾸므로 받은 바이트까지 같지는 않다. 상태 코드와 값, 타입, 필드의 유무가 같음을 보장한다. 응답 DTO의 필드를 바꾸면 옛 본문을 읽지 못해 500이 될 수 있다. 다른 응답을 몰래 돌려주지는 않지만, DTO를 바꿀 때 옛 기록을 함께 고려해야 한다.
- **진행 상태:** 22번의 `response_body` 보완은 병합되지 않았고 PR도 아직 없다. 22는 다음 migration 번호(`V3`)를 쓰겠다고 팀에 요청했으며 답을 받지 못했다. 거기 쓴 migration 번호는 임시다. migration 번호, ERD 반영, 보존 기간은 `미확정`이다. 계약 문서에는 migration이 없다.

## 테스트

- -19/20/22/30/32: 승인 전 write 거절, stale planVersion 409, 최초 응답 replay, 다른 body 충돌, 오래된 카드, 질문·거절·만료, 허용 안내.
- -40/41/49: timeout/resume, 취소 경합, 기기/권한 철회, 결과 불명 및 terminal 불변. 사용자 확인은 동시에 두 번 답하기, 답과 24시간 만료의 경합, 모델이 만든 QUESTION의 답이 작업을 끝내지 않는지도 확인. 모델이 QUESTION을 골랐을 때 카드가 하나만 저장되는지, 한 번 전달한 쓰기와 다시 전달한 쓰기의 실패가 다르게 판정되는지도 확인. 불명 쓰기가 INPUT뿐인 작업이 카드 없이 끝나는지, 제출 여부를 모르는 작업은 그렇게 끝나지 않는지, 확인 카드에 적은 글이 선택지로 읽히지 않는지도 확인. 모델의 카드에 온 답은 실패한 쓰기가 CLICK이든 INPUT이든 PLANNING으로 가는지도 확인. 다시 전달된 INPUT이 실패한 뒤 화면을 다시 읽지 않았거나 화면이 다르면 기존 승인을 쓰지 않는지, 같은 조건의 CLICK에는 예외가 적용되지 않는지도 확인.
- -33/55: 제출 후 완료 화면 확인, 동일 명령·승인 중복, 앱/워커 종료, 네트워크 끊김. 외부 부작용 불명 시 자동 재시도 금지.
