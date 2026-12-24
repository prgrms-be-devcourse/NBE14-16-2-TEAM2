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

관련 테스트: HEDGEV2-12/13/16: 도구·fake loop·20회 제한; -17/18/19: commit rollback, 동시 enqueue/claim, stale version, 루프 반환, 승인값만 사용, worker 재시작.
