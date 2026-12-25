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

상태는 40의 `TaskStateService`만 바꾼다. 반환 타입은 기존 `EventOutcome`(ACCEPTED, STALE, ENDED, NOT_ALLOWED)을 쓴다.

```java
EventOutcome awaitApp(long taskId, boolean outcomeUnknown);
EventOutcome resumeFromApp(long taskId, long deviceId);
EventOutcome confirmOutcome(long taskId);
```

| 메서드 | 호출자 | 바꾸는 것 | version | 큐 |
|---|---|---|---|---|
| awaitApp | 41 | PLANNING/APPROVED/EXECUTING → AWAITING_APP, 기한 24시간. reconciliationRequired를 outcomeUnknown으로 저장 | +1 | 없음 |
| resumeFromApp | 40 | 기한이 남은 AWAITING_APP → [03의 표](03-task-approval.md#취소와-재개-130-후보-q13)에 따른 상태 | +1 | 1회 |
| confirmOutcome | 41 | 끝난 작업의 reconciliationRequired만 해제 | 그대로 | 없음 |

- **트랜잭션:** 호출자의 트랜잭션에 참여하고 작업 행을 잠근 뒤 다시 읽는다. 잠금 순서는 기존대로 devices → tasks → 그 밖의 행 → users. ACCEPTED가 아니면 아무것도 바꾸지 않는다.
- **결과 불명의 판정:** `outcomeUnknown`은 만료된 명령 하나가 아니라 그 작업의 모든 쓰기를 [03의 기준](03-task-approval.md#반영-여부를-모르는-쓰기-130-후보-q15)으로 판정한 값이다. 서버가 전달 기록과 폰의 결과 원문으로 판정하며, 모델, 앱, 사용자의 답이 정하지 않는다. `resumeFromApp`은 재개하는 순간 다시 판정해 그사이 온 늦은 결과를 반영한다.
- **confirmOutcome:** [03의 반영 확인](03-task-approval.md#반영-확인-130-후보-q15)에서 정한 근거로 반영을 확인했거나, 늦은 결과로 [제출하지 않았음이 입증되고](02-browser.md#시작-기록과-미실행의-근거-130-후보-q15) 반영 여부를 모르는 다른 쓰기가 없을 때만 호출한다. 상태와 저장한 최초 응답은 바꾸지 않는다.
- **확인용 READ 만들기:** 취소된 작업의 READ는 미리 만들어 두지 않는다. 지정 기기의 claim을 처리하는 트랜잭션에서 [조건](02-browser.md#취소한-뒤-확인용-읽기-130-후보-q14)을 확인하고 만들어 바로 전달한 것으로 저장한다. 작업 행을 잠그므로 claim이 겹쳐도 하나만 만들어진다.
- **HTTP로 옮기기:** 소유자와 지정 기기는 40의 서비스가 먼저 확인한다. STALE만으로는 실행 중(200)과 답변 대기(409)를 구분할 수 없으므로 잠근 상태에서 읽은 상태로 나눈다.
- **기존 `resume()`의 조건은 넓히지 않는다.** 모든 명령 결과가 이 메서드를 부르므로, 넓히면 늦은 결과가 AWAITING_APP을 깨운다.
- **만료 한 건의 처리:** 41은 작업마다 트랜잭션 하나로 작업 잠금 → 명령 다시 읽기 → `timeout(id, errorCode, now)` → `awaitApp` → 알림 요청을 함께 커밋한다. `timeout`은 PENDING/SENT이고 기한이 지난 명령만 바꾸며, 바꾼 행이 없으면 아무것도 하지 않는다. 다음 입력 명령을 발행할 때 tasks.version이 오르지 않으므로 version만 비교해 판단하지 않는다.
- **늦은 결과와 history:** 만료된 명령의 늦은 화면은 확인 근거로만 남기고 `LoopInput.history`에 넣지 않는다.
- **정체 방지:** 결과 불명으로 멈춘 PLANNING/EXECUTING 작업에 미완료 명령, 큐, 기한이 모두 없으면 영원히 남는다. Jira 41의 "확인할 수 없으면 사용자에게 질문"에 따라, 새 상태를 만들지 않고 기존 QUESTION 카드로 AWAITING_INPUT(24시간)에 보내는 것을 후보로 둔다([Q15](open-questions.md#q15-결과를-알-수-없을-때의-판정과-종료)).

### 파일 소유권 계획

구현할 때의 계획이다. 18 → 20 → 22가 develop에 병합된 뒤 시작한다.

| 티켓 | 파일 |
|---|---|
| 40 | `Task`, `TaskStateService`, `TaskControlService`, 취소·재개 Controller와 DTO |
| 41 | `BrowserCommand`, `BrowserCommandRepository`, `CommandExpiryService`, `CommandRecoveryService`, `TaskExpiryService`, `TaskRunService`, `CommandHistory`, `BrowserCommandService`의 claim(18이 병합된 뒤) |
| 42 | briefing 패키지, `TaskType`, `TaskSource` |
| 43 | notification 패키지, `TaskNotificationPort` |
| 조율 | `QueueJobs`는 통합 담당, `DeviceRepository`는 A, receipt의 `CommandType`은 22가 병합된 뒤 |

관련 테스트: HEDGEV2-12/13/16: 도구·fake loop·20회 제한; -17/18/19: commit rollback, 동시 enqueue/claim, stale version, 루프 반환, 승인값만 사용, worker 재시작.
