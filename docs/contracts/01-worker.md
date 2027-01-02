# I. A-B 워커·도구 계약

A는 의도를 결정하고 B는 권한·상태·DB·큐·실행을 통제한다. C는 공개 PageReader 및 화면 읽기를 제공한다. 내부 Java 호출이지 REST API가 아니다.

## 실제 A 인터페이스

PR #7에 추가된 타입/패키지를 재사용한다. PR #7 병합 전에는 변경 가능성이 있으므로 stub도 해당 타입의 모양만 모방한다. 이 문서가 새 Java 타입 선언을 요구하지 않는다.

- `com.hedge.agent.loop.AgentLoop.run(LoopInput input): LoopResult`
- `LoopInput(long taskId, String request, List<ToolStep> history)`: 완료된 도구와 결과를 오래된 순으로, 최초 빈 리스트.
- `ToolStep(ToolCall call, ToolResult result)`. 입력 여러 칸은 각 browser command로 나눌 수 있으나 원래 tool 호출/매핑과 실행 기록을 잃지 않는다.
- `ModelCallCounter.tryIncrease(long taskId, int limit): boolean`: B 구현. 모델 호출 직전 별도 짧은 트랜잭션에서 원자 증가, 작업당 최대 20회. worker 재시작/재개에도 보존. 실제 추론 비용 승인 전 FakeChatModel만 사용한다.
- B의 task version, 진행권, 큐 이벤트 key/상태, 최신 승인 및 화면 ID는 **B 내부 컨텍스트**이며 LoopInput에 새 필드를 넣지 않는다.

| LoopResult | B 처리 |
|---|---|
| RunOnPhone(ToolCall call) | ActCall 또는 url=null ReadCall. B가 검증 후 명령 저장하고 반환. 입력 batch는 한 명령씩 완료 뒤 다음 발행 |
| AskUser(AskCall call) | QUESTION/PLAN/HANDOFF 카드를 저장 후 대기. RESULT는 서버가 결과 확인한 경우에만 완료/실패 |
| Answered(String content) | TEXT 기록. 쓰기 요청을 처리 중이면 외부 반영의 근거 없이 COMPLETED로 전환 금지 |
| Stopped(Reason reason) | MODEL_CALL_LIMIT 또는 MODEL_ERROR. 반영 불명 쓰기는 별도 확인 모드 유지 |

### 도구 타입 (PR #7)

| 입력 | 속성 | 성공 data |
|---|---|---|
| SearchCall | query | SearchResults(items: title,url,summary) |
| ReadCall | url(없으면 폰) | Page(url,title,text,truncated,hasPasswordField) |
| ActCall | type OPEN/SCROLL/INPUT/CLICK, url, direction UP/DOWN, elementNo, inputs[{elementNo,field}] | Page |
| AskCall | type QUESTION/PLAN/HANDOFF/RESULT, content, options, title, fields[{label,value}], target, submitNo, reason, handoffReason, status DONE/FAILED | UserReply(type ANSWERED/APPROVED/REJECTED/CONTINUED, content). RESULT에는 답 없음 |

ToolResult(errorCode, data)에서 성공이면 errorCode=null. 실패에도 안전한 화면 data가 있을 수 있다. ToolErrorCode의 브라우저 오류는 [02의 errorCode](02-browser.md#c-d-호출과-결과)와 같다(1.1.0에서 `COMMAND_EXPIRED`가 늘어 8종, 기존 Java enum에 추가 필요). INVALID_INPUT/SEARCH_UNAVAILABLE은 A 도구용. SITE_PERMISSION은 AskCall 타입이 아니라 B 서버가 만드는 카드다. C의 PageReader.read(String url): ToolResult는 내부 주소/금지 사이트를 차단하고 안전한 오류로 반환한다.

B가 browser result의 추가 제출 대상 metadata를 검증·저장한 후 기존 Page로 투영한다. A의 Page DTO를 확장하거나 모델에 action URL 등의 비밀 데이터를 전달하지 않는다. A의 AskCall.target은 화면 표시 대상이며 B가 실제 snapshot과 일치하는지 검증한다. 모델은 실행할 값을 직접 ActCall에 제공할 수 없다. INPUT의 field는 승인된 고유 label과 일치해야 한다.

- **제출 대상(Q5):** 화면 글의 제출 버튼 줄에 `(제출 대상: …)`이 적혀 있다. 모델은 이 글을 `AskCall.target`에 그대로 옮긴다. 제출 대상이 적혀 있지 않은 버튼의 대상을 추측해 넣지 않는다.
- **항목 목록(Q6):** `screen.items`도 `submissionTargets`처럼 B까지만 보내며 `Page`에 넣지 않는다.
- **이름이 같은 칸(Q10):** 입력할 칸의 이름이 화면의 다른 칸과 같거나 `이름 없음`이면 PLAN 대신 HANDOFF로 넘긴다. 항목별 키는 12/29 뒤에 A가 계약 변경으로 제안한다.

## 워커 재개와 동시성

1. B는 신규 task 및 enqueue를 같은 트랜잭션에서 처리한다. `api,worker → agent-core → common` 의존을 유지한다.
2. worker는 task별 진행권을 짧은 DB 트랜잭션으로 확보하고 version을 확인한다. 모델 호출 중 행 잠금/트랜잭션을 유지하지 않는다. 외부 결과를 기다리기 위한 sleep, Future.get, 무한 polling 금지.
3. B가 루프 결과를 반영할 때 상태/진행권/version을 다시 확인한다. 오래된 실행 결과는 폐기한다. 각 사용자 답·승인·browser result 저장과 후속 enqueue는 같은 트랜잭션. 큐는 at-least-once로 가정.
4. 실행할 queue key는 taskId+내부 실행 세대(event version/ID)로 구분한다. 동일 이벤트는 한 번만 진행. 실행 중 같은 job ID 재등록으로 다음 실행이 유실되지 않는지 실제 db-scheduler 테스트를 한다. 유한 lease 및 장애 회수 시 pending 명령·결과를 먼저 조회.
5. batch INPUT 명령 사이에는 새 screenCommandId 및 대상/구조를 다시 검증한다. 첫 실패에서 추가 쓰기 금지. 취소/거절 후 재개 없음. 완료되지 않은 tool을 성공한 history로 저장하지 않는다.

## 앱이 응답하지 않을 때와 재개 (1.3.0 후보, HEDGEV2-40·41)

**B 내부 구현 후보이며 HTTP 계약이 아니다.** 밖에서 보이는 규칙은 [02의 만료 처리](02-browser.md#서버의-30초-만료-처리-130-후보-q17)와 [03의 취소와 재개](03-task-approval.md#취소와-재개-130-후보-q13)에 있고, 여기에는 그것을 지키는 방법만 적는다.

상태는 40의 `TaskStateService`만 바꾼다. 반환 타입은 기존 `EventOutcome`(ACCEPTED, STALE, ENDED, NOT_ALLOWED)을 쓴다. 기존 메서드(`askUser`, `answer`, `finish`, `requireReconciliation`)로 되는 일에는 새 메서드를 만들지 않는다.

```java
EventOutcome awaitApp(long taskId, boolean outcomeUnknown);
EventOutcome resumeFromApp(long taskId, long deviceId);
EventOutcome confirmOutcome(long taskId);
EventOutcome answerOutcome(long taskId, long messageId, String optionId);
```

| 메서드 | 호출자 | 바꾸는 것 | version | 큐 |
|---|---|---|---|---|
| awaitApp | 41 | PLANNING/APPROVED/EXECUTING → AWAITING_APP, 기한 24시간. reconciliationRequired를 outcomeUnknown으로 저장 | +1 | 없음 |
| resumeFromApp | 40 | 기한이 남은 AWAITING_APP → [03의 표](03-task-approval.md#취소와-재개-130-후보-q13)에 따른 상태 | +1 | 1회 |
| confirmOutcome | 41 | 끝난 작업의 reconciliationRequired만 해제 | 그대로 | 없음 |
| answerOutcome | 20의 답변 서비스 | 서버가 만든 확인 카드의 답. [03의 규칙](03-task-approval.md#사용자-확인으로-종료-130-후보-q15)에 따라 COMPLETED, FAILED로 끝내거나 AWAITING_INPUT을 유지 | 끝나거나 새 카드를 보내면 +1 | 없음. 불명 쓰기가 없어 `answer()`로 넘기면 1회 |

- **트랜잭션:** 호출자의 트랜잭션에 참여하고 작업 행을 잠근 뒤 다시 읽는다. 잠금 순서는 기존대로 devices → tasks → 그 밖의 행 → users. ACCEPTED가 아니면 아무것도 바꾸지 않는다.
- **결과 불명의 판정:** `outcomeUnknown`은 만료된 명령 하나가 아니라 그 작업의 모든 쓰기를 [03의 기준](03-task-approval.md#반영-여부를-모르는-쓰기-130-후보-q15)으로 판정한 값이다. 서버가 전달 기록과 폰의 결과 원문으로 판정하며, 모델이나 앱이 정하지 않는다. 사용자의 확인은 `answerOutcome`으로만 반영한다. `resumeFromApp`은 재개하는 순간 다시 판정해 그사이 온 늦은 결과를 반영한다.
- **confirmOutcome:** [03의 반영 확인](03-task-approval.md#반영-확인-130-후보-q15)에서 정한 근거로 반영을 확인했거나, 늦은 결과로 [제출하지 않았음이 입증되고](02-browser.md#시작-기록과-미실행의-근거-130-후보-q15) 반영 여부를 모르는 다른 쓰기가 없을 때만 호출한다. 상태와 저장한 최초 응답은 바꾸지 않는다.
- **answerOutcome:** 카드가 서버가 만든 확인 카드일 때만 `answer()` 대신 부른다. 어떤 카드인지는 카드를 저장할 때 `task_messages.payload`에 남긴 서버 내부 값으로만 알며, 답의 선택지나 글로 정하지 않는다. 모델의 카드에 온 답은 쓰기를 다시 판정하지 않고 기존 `answer()`로 처리하며(PLANNING), 표시와 명령 기록, 이미 쓰인 승인은 그 답으로 바뀌지 않는다. `answerOutcome`은 루프를 등록하지 않고 쓰기도 만들지 않는다. 다시 판정해 불명 쓰기가 없으면 아무것도 끝내지 않고 기존 `answer()`로 처리한다. `AWAITING_INPUT → COMPLETED`는 현행 전이표에 없으므로 [변경 후보](03-task-approval.md#상태-전이표-변경-후보)가 승인된 뒤에만 구현한다.
- **확인용 READ 만들기:** 취소된 작업의 READ는 미리 만들어 두지 않는다. 지정 기기의 claim을 처리하는 트랜잭션에서 [조건](02-browser.md#취소한-뒤-확인용-읽기-130-후보-q14)을 확인하고 만들어 바로 전달한 것으로 저장한다. 작업 행을 잠그므로 claim이 겹쳐도 하나만 만들어진다. 확인용이라는 표시는 명령의 `payload`(JSON)에 서버 내부 값으로 넣으면 새 컬럼이 필요 없다. 앱에 보내는 필드는 늘리지 않는다.
- **허용 해제 이력:** `site_permissions.allowed_at`은 실제로 다시 허용할 때만 바뀐다. 허용이 유효하고 `allowed_at`이 쓰기를 전달한 시각보다 늦지 않으면 그사이 해제한 적이 없는 것이다. 새 컬럼은 필요 없다.
- **확인용 READ의 결과:** 끝난 작업이면 결과를 저장하는 트랜잭션에서 받은 화면을 바로 판정하고, `confirmOutcome`과 TEXT까지 함께 커밋한다. 화면은 저장하지 않으며 루프를 등록하지 않는다. 병합된 `saveResult`는 끝난 작업의 화면을 저장하지 않은 채 DB에서 다시 읽으므로 지금은 판정할 수 없다. 41이 고친다.
- **HTTP로 옮기기:** 소유자와 지정 기기는 40의 서비스가 먼저 확인한다. STALE만으로는 실행 중(200)과 답변 대기(409)를 구분할 수 없으므로 잠근 상태에서 읽은 상태로 나눈다.
- **기존 `resume()`의 조건은 넓히지 않는다.** 모든 명령 결과가 이 메서드를 부르므로, 넓히면 늦은 결과가 AWAITING_APP을 깨운다.
- **만료 한 건의 처리:** 41은 작업마다 트랜잭션 하나로 작업 잠금 → 명령 다시 읽기 → `timeout(id, errorCode, completedAt)` → `awaitApp` → 알림 요청을 함께 커밋한다. `timeout`은 PENDING/SENT이고 기한이 지난 명령만 바꾸며, 바꾼 행이 없으면 아무것도 하지 않는다. 다음 입력 명령을 발행할 때 tasks.version이 오르지 않으므로 version만 비교해 판단하지 않는다.
- **늦은 결과와 history:** TIMEOUT이 된 명령은 completedAt과 errorCode가 있으므로 `CommandHistory`에 실패한 단계로 나온다. errorCode만 전달하고 늦은 화면은 `LoopInput.history`에 넣지 않는다. 병합된 `CommandHistory`는 저장된 화면을 그대로 넣으므로, 41이 completedAt을 저장하기 전에 TIMEOUT의 화면을 빼야 한다.
- **다시 전달된 뒤 실패한 제출의 history (A 제안(2027-01-02), HEDGEV2-71):** P2를 켰을 때 제출됐을 수 있는 쓰기 CLICK의 실패는 `CommandHistory`가 RESULT_UNKNOWN으로 바꿔 `LoopInput.history`에 넣는다. 저장한 errorCode는 바꾸지 않는다. 그 밖의 코드는 그대로 준다([03의 규칙](03-task-approval.md#반영-여부를-모르는-쓰기-130-후보-q15)). A는 지시문을 따로 고치며, 둘 다 중복 제출을 막는 수단이 아니다.
- **전달 횟수(41):** 병합된 `markSent`는 처음 전달한 시각(`sent_at`)만 남긴다. 41이 전달을 기록하는 같은 UPDATE에서 횟수를 올린다. 저장할 곳은 `browser_commands`의 새 컬럼이 우선 후보다. `payload`는 만든 뒤 바꾸지 않는 값이어서 쓰지 않는다. 컬럼의 이름과 migration 번호는 정하지 않았다. 횟수가 없는 옛 명령은 근거가 없는 것으로 본다. 승인을 다시 쓰는 규칙(40)과 같은 배포에 넣는다.
  - **값의 뜻 (C 제안, B 수용):** 값이 없으면(NULL) 횟수를 확인할 수 없음, 0은 전달한 적 없음, 1은 한 번 전달, 2 이상은 다시 전달한 적이 있음이다. NULL을 0이나 1로 읽지 않는다.
  - **NULL 허용, 기본값 없음:** 컬럼을 더할 때 이미 있던 행은 NULL로 남긴다. 기본값을 0으로 두면 이미 전달한 옛 명령이 "전달한 적 없음"으로 판정된다. 새 명령은 만드는 코드가 0을 직접 넣는다.
  - **올리는 방법 (B 제안):** 전달을 기록하는 UPDATE 하나가 상태, `sent_at`, 횟수를 함께 바꾼다. 셋은 함께 커밋되거나 함께 rollback되고, rollback된 전달은 횟수에도 전달 기록에도 남지 않는다. 명령은 그 커밋이 끝난 뒤에 폰으로 나간다(병합된 claim의 순서 그대로). NULL인 행은 다시 전달해도 NULL로 둔다. 0으로 보고 올리면 앞서 전달한 옛 명령이 한 번만 전달한 것처럼 보인다.
  - **P2 후보와의 관계 (A 동의, 2027-01-02):** 횟수는 승인을 다시 쓰는 규칙과 함께 [근거 없이 실패한 CLICK의 판정](03-task-approval.md#반영-여부를-모르는-쓰기-130-후보-q15)에도 쓴다. 횟수를 저장하지 않고 P2만 넣으면 한 번 전달한 CLICK의 실패도 모두 확인을 기다리게 된다. 저장할 곳과 컬럼 이름, migration 번호는 HEDGEV2-71에서 정하고 이 계약에서는 정하지 않는다.
  - **판정:** [미실행의 근거](02-browser.md#시작-기록과-미실행의-근거-130-후보-q15)가 되는 값은 1뿐이다. 0인 명령에는 폰의 결과가 있을 수 없고, 전달한 기록이 없다는 것이 근거다. NULL과 2 이상은 근거가 아니다. NULL인 명령을 전달했는지는 기존 전달 기록(`sent_at`)으로 안다.
- **만료의 뜻(A 담당):** COMMAND_EXPIRED를 받으면 실행하지 않았다고 단정하지 말고 화면을 다시 읽도록 A가 HEDGEV2-41에 맞춰 AgentLoop의 지시문에 적는다. B는 코드만 전달한다.
- **늦은 워커:** 모델을 호출하는 동안 만료되면 tasks.version이 올라 있으므로 워커의 결과를 버린다.
- **정체 방지:** 결과 불명으로 멈춘 PLANNING/EXECUTING 작업에 미완료 명령, 큐, 기한이 모두 없으면 영원히 남는다. 그래서 41은 서버가 만든 QUESTION 카드로 AWAITING_INPUT(24시간)에 보낸다. 불명 쓰기가 INPUT뿐이면 카드를 만들지 않고 FAILED로 끝내며 TEXT로 안내한다([03](03-task-approval.md#사용자-확인으로-종료-130-후보-q15). A 제안, D 동의). 결과를 아직 기다리는 쓰기(SENT이고 기한 전)가 있으면 묻지 않는다. 답이 오면 `answerOutcome`이 끝내고, 답이 없으면 24시간 뒤 EXPIRED가 된다. 새 상태는 만들지 않는다. 병합된 `TaskRunService`는 이때 상태를 그대로 두고 큐도 등록하지 않으므로, 41이 병합되기 전에는 작업이 멈춰 있다.
- **모델의 QUESTION 바꾸기(A 제안, D 동의):** 루프가 QUESTION을 돌려줬을 때 그 작업에 반영 여부를 모르는 쓰기가 있거나, 실패했지만 미실행의 근거가 없어 표시가 유지되고 있으면 41이 모델의 카드 대신 서버의 확인 카드를 저장한다([03의 규칙](03-task-approval.md#사용자-확인으로-종료-130-후보-q15)). 어느 카드를 저장했는지를 카드와 함께 남기고, 답을 받을 때는 그 값으로 `answer()`와 `answerOutcome` 중 하나를 고른다. 병합된 `TaskRunService`는 모델의 QUESTION을 그대로 보여 주므로 41이 고친다. A는 지시문과 가짜 LLM을 41에 맞춰 고친다.

### 구현 순서와 파일 소유권 계획

구현할 때의 계획이다. HEDGEV2-18, 20, 64는 develop에 병합됐다. 남은 선행 병합은 **HEDGEV2-22**이며(병합 전, PR을 아직 올리지 않음) 그 뒤에 시작한다. 27은 1.3.0을 기다리지 않는다([Q16](open-questions.md#q16-결과를-확인하는-동안의-사이트-허용-해제)).

| 라인 | 순서 | 시작 조건 |
|---|---|---|
| 1 | 40 공통 상태 전이 → 41 만료·복구 | 22 병합. 전이표 변경 후보의 승인 |
| 2 | 42 브리핑 스케줄러 | A의 브리핑 전용 메서드(HEDGEV2-37)와 설정을 바꾼 시각의 컬럼. `새 내용`의 타입(HEDGEV2-47, A·C) |
| 3 | 43 푸시 | 포트 이름과 필드의 합의. A가 `DeviceRepository`에 기기 조회와 토큰을 비우는 메서드를 추가 |

| 티켓 | 파일 |
|---|---|
| 40 | `Task`, `TaskStatus`, `TaskStateService`, `TaskControlService`, 취소·재개 Controller와 DTO, 20의 `CardAnswerService`에서 확인 카드를 나누는 부분 |
| 41 | `BrowserCommand`, `BrowserCommandRepository`, `CommandExpiryService`, `CommandRecoveryService`, `TaskRunService`, `CommandHistory`, `DeliveryGuard`, `BrowserCommandService`의 claim과 결과 저장, 20의 `TaskExpiryService`에 AWAITING_APP을 더하는 부분 |
| 42 | briefing 패키지, `TaskType`, `TaskSource` |
| 43 | notification 패키지, `TaskNotificationPort` |
| 조율 | `QueueJobs`는 통합 담당, `DeviceRepository`와 `User`의 설정을 바꾼 시각 컬럼은 A, receipt의 `CommandType`은 22가 병합된 뒤 |

- 40이 메서드의 이름과 뜻을 먼저 병합하고 41은 호출만 한다. 41은 `TaskStateService`를 고치지 않는다.
- 41과 42는 43의 `TaskNotificationPort`를 상태를 바꾸는 트랜잭션 안에서 부르고, 외부 발송은 43의 워커가 트랜잭션 밖에서 한다. 43보다 먼저 병합하면 아무것도 보내지 않는 구현을 둔다.
- **겹치는 파일:** `TaskRepository`(40, 41, 42), `QueueJobs`(41, 42, 43), `BrowserCommandService`(41, 27의 뒤 후속 티켓).
- **migration 번호:** 22의 `response_body`, A가 올릴 설정 변경 시각, 41의 전달 횟수, 43의 알림 기록(필요할 때)이 같은 번호를 쓸 수 있다. develop에는 V1, V2만 있고 22는 V3을 쓰겠다고 요청했으나 답을 받지 못했다. 번호는 병합 직전에 통합 담당이 정하고, 이 계약에서는 정하지 않는다.

관련 테스트: HEDGEV2-12/13/16: 도구·fake loop·20회 제한; -17/18/19: commit rollback, 동시 enqueue/claim, stale version, 루프 반환, 승인값만 사용, worker 재시작.
