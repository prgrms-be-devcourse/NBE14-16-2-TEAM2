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
| POST /api/tasks/{taskId}/cancel | 원자 취소, 동일 키 replay |
| POST /api/tasks/{taskId}/resume | 지정 기기에 대해 AWAITING_APP만 재개; 중복 이벤트 1회 |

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

## 테스트

- -19/20/22/30/32: 승인 전 write 거절, stale planVersion 409, 최초 응답 replay, 다른 body 충돌, 오래된 카드, 질문·거절·만료, 허용 안내.
- -40/41/49: timeout/resume, 취소 경합, 기기/권한 철회, 결과 불명 및 terminal 불변.
- -33/55: 제출 후 완료 화면 확인, 동일 명령·승인 중복, 앱/워커 종료, 네트워크 끊김. 외부 부작용 불명 시 자동 재시도 금지.
