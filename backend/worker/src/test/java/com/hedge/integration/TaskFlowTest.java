package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.browser.command.BrowserCommandErrorCode;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.ClaimedCommand.ExpectedValue;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.CommandType;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.browser.command.SubmissionTarget;
import com.hedge.browser.permission.SitePermissionCard;
import com.hedge.common.error.BusinessException;
import com.hedge.task.Conversation;
import com.hedge.task.Conversation.Message;
import com.hedge.task.EventOutcome;
import com.hedge.task.MessageType;
import com.hedge.task.TaskStatus;
import com.hedge.task.approval.ApprovalErrorCode;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.AopTestUtils;

// 요청부터 결과까지 실제 구현을 모두 연결한 흐름
class TaskFlowTest extends IntegrationTestSupport {

    PracticePhone phone;

    @BeforeEach
    void createPhone() {
        phone = newPhone();
    }

    @Test
    @DisplayName("요청 → 사이트 허용 → 읽기 → 제안 → 승인 → 입력 → 제출 → 다시 읽기 → 결과까지 이어짐")
    void completesRequest() {
        long taskId = request(phone);
        drive(phone, taskId);
        assertThat(conversation(phone).messages().getLast()).satisfies(card -> {
            assertThat(card.type()).isEqualTo(MessageType.SITE_PERMISSION);
            assertThat(card.payload()).containsOnlyKeys("siteOrigin", "options"); // 서버가 쓰는 주소는 공개하지 않음
        });
        assertThat(commands(taskId)).isEmpty();

        assertThat(answer(phone, taskId, SitePermissionCard.ALLOW)).isEqualTo(EventOutcome.ACCEPTED);
        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(commands(taskId)).containsExactly("OPEN DONE -");
        assertThat(conversation(phone).messages().getLast()).satisfies(card -> {
            assertThat(card.type()).isEqualTo(MessageType.PLAN);
            assertThat(card.payload()).containsEntry("planVersion", 1).containsEntry("siteOrigin", PracticePhone.SITE);
        });

        approve(phone, taskId, 1);
        drive(phone, taskId);

        assertThat(phone.submitted).containsExactly(Map.of("이름", "김민수"));
        assertThat(commands(taskId)).containsExactly("OPEN DONE -", "INPUT DONE -", "CLICK DONE -", "READ DONE -");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(plans(taskId)).containsExactly("DONE");
        assertThat(queued(taskId)).isEmpty();
        Conversation conversation = conversation(phone);
        assertThat(conversation.activeTasks()).isEmpty();
        assertThat(conversation.messages()).extracting(Message::type).containsExactly(
            MessageType.TEXT, MessageType.SITE_PERMISSION, MessageType.TEXT, MessageType.PLAN, MessageType.RESULT);
    }

    @Test
    @DisplayName("사이트를 허용하지 않으면 명령을 보내지 않고, 루프가 거절된 것을 알고 끝냄")
    void stopsWhenSiteDenied() {
        long taskId = request(phone);
        drive(phone, taskId);

        answer(phone, taskId, SitePermissionCard.DENY);
        drive(phone, taskId);

        assertThat(phone.url).isNull();
        assertThat(commands(taskId)).containsExactly("OPEN FAILED SITE_NOT_ALLOWED");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(number("SELECT COUNT(*) FROM site_permissions WHERE user_id = ?", phone.userId)).isZero();
    }

    @Test
    @DisplayName("제출 명령이 성공해도 다시 읽은 화면에서 확인되지 않으면 완료로 끝내지 않고, 다시 제출하지도 않음")
    void doesNotTrustClickAlone() {
        long taskId = submitting();
        phone.showsSubmittedValues = false;

        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(status(taskId)).isEqualTo("EXECUTING");
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(plans(taskId)).containsExactly("APPROVED");
        assertThat(conversation(phone).messages()).extracting(Message::type).doesNotContain(MessageType.RESULT);
    }

    @Test
    @DisplayName("실행한 쓰기의 결과를 모르면 확인이 필요한 작업으로 표시하고 다시 제출하지 않음")
    void neverResubmitsUnknownWrite() {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        phone.execute(click); // 사이트에는 제출됐지만 폰이 결과를 확인하지 못함
        phone.send(click, PracticePhone.failed(ResultErrorCode.RESULT_UNKNOWN));

        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(commands(taskId)).filteredOn(command -> command.startsWith("CLICK"))
            .containsExactly("CLICK FAILED RESULT_UNKNOWN");
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(status(taskId)).isNotIn("COMPLETED", "FAILED");
    }

    @ParameterizedTest
    @EnumSource(value = ResultErrorCode.class, names = {"COMMAND_EXPIRED", "VALUE_MISMATCH", "SCREEN_CHANGED"})
    @DisplayName("시작하지 않은 쓰기는 결과 불명이 아니므로 새 제안으로 다시 승인받고, 지난 승인으로는 진행하지 않음")
    void asksAgainWhenWriteNotStarted(ResultErrorCode errorCode) {
        long taskId = submitting();
        phone.send(phone.claim().orElseThrow(), PracticePhone.failed(errorCode));

        drive(phone, taskId);

        assertThat(phone.submitted).isEmpty();
        assertThat(needsReconciliation(taskId)).isFalse();
        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(plans(taskId)).containsExactly("SUPERSEDED", "PENDING");
        assertThatThrownBy(() -> approve(phone, taskId, 1)).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ApprovalErrorCode.PLAN_OUTDATED));

        approve(phone, taskId, 2);
        drive(phone, taskId);
        assertThat(phone.submitted).hasSize(1);
        assertThat(status(taskId)).isEqualTo("COMPLETED");
    }

    // ───── 실패 코드와 제출 대상 (계약 1.2.0의 Q11, Q12) ─────

    @Test
    @DisplayName("화면은 그대로인데 번호만 틀린 쓰기는 다시 읽고 같은 승인으로 한 번만 제출함")
    void retriesWrongNumberWithSameApproval() {
        long taskId = submitting();
        phone.send(phone.claim().orElseThrow(), PracticePhone.failed(ResultErrorCode.ELEMENT_NOT_FOUND));

        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(plans(taskId)).containsExactly("DONE");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("쓰기를 시작하기 전에 페이지를 열지 못했으면 결과 불명이 아니므로 제출하지 않은 실패로 끝냄")
    void failsWhenPageNotLoadedBeforeWrite() {
        long taskId = submitting();
        phone.send(phone.claim().orElseThrow(), PracticePhone.failed(ResultErrorCode.PAGE_LOAD_FAILED));

        drive(phone, taskId);

        assertThat(phone.submitted).isEmpty();
        assertThat(needsReconciliation(taskId)).isFalse();
        assertThat(status(taskId)).isEqualTo("FAILED");
        assertThat(plans(taskId)).containsExactly("CANCELED");
    }

    @Test
    @DisplayName("제출한 뒤 다시 읽지 못하면 완료나 실패로 단정하지 않고, 다시 제출하지도 않음")
    void keepsSubmittedWriteUnsettledWhenRereadFails() {
        long taskId = submitting();
        phone.step();
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand read = phone.claim().orElseThrow();
        assertThat(read.type()).isEqualTo(CommandType.READ);
        phone.send(read, PracticePhone.failed(ResultErrorCode.PAGE_LOAD_FAILED));

        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(status(taskId)).isEqualTo("EXECUTING");
        assertThat(plans(taskId)).containsExactly("APPROVED");
    }

    @Test
    @DisplayName("링크를 누르기 전에 화면이 바뀌었으면 승인 없이 다시 읽기만 함")
    void rereadsWhenScreenChangedBeforeLink() {
        allowSite(phone.userId);
        long taskId = request(phone);
        opens(taskId, PracticePhone.NOTICE);
        TaskRun run = takeQueued(taskId);
        taskRunService.start(run);
        taskRunService.apply(run, new RunOnPhone(ActCall.click(1)));
        ClaimedCommand link = phone.claim().orElseThrow();
        assertThat(link.isWrite()).isFalse();
        phone.send(link, PracticePhone.failed(ResultErrorCode.SCREEN_CHANGED));

        agentRunner.run(takeQueued(taskId));

        assertThat(commands(taskId)).containsExactly("OPEN DONE -", "CLICK FAILED SCREEN_CHANGED", "READ PENDING -");
        assertThat(needsReconciliation(taskId)).isFalse();
        assertThat(plans(taskId)).isEmpty();
    }

    @Test
    @DisplayName("GET으로 보내는 폼도 승인한 제출 대상과 값을 넣은 CLICK으로만 제출함")
    void submitsGetFormWithApprovedTarget() {
        phone.method = "GET";
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        assertThat(click.isWrite()).isTrue();
        assertThat(click.expectedTarget())
            .isEqualTo(new SubmissionTarget(PracticePhone.FORM, "GET", "백엔드 모임 신청"));
        assertThat(click.expectedValues()).containsExactly(new ExpectedValue(1, "이름", "김민수"));

        phone.send(click, phone.execute(click));
        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(status(taskId)).isEqualTo("COMPLETED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "GET"})
    @DisplayName("저장된 제출 명령에 제출 대상이 없으면 전달하지 않음. 폼을 보내는 방식과 상관없음")
    void neverDeliversSubmitWithoutTarget(String method) {
        phone.method = method;
        long taskId = submitting();
        String payload = text("SELECT payload FROM browser_commands WHERE task_id = ? AND type = 'CLICK'", taskId);
        jdbcClient.sql("UPDATE browser_commands SET payload = JSON_REMOVE(payload, '$.expectedTarget') WHERE task_id = ? AND type = 'CLICK'")
            .param(taskId).update();

        assertThat(phone.claim()).isEmpty();

        jdbcClient.sql("UPDATE browser_commands SET payload = ? WHERE task_id = ? AND type = 'CLICK'")
            .params(payload, taskId).update();
        assertThat(phone.claim()).isPresent(); // 막은 이유가 제출 대상뿐이었는지 확인
    }

    // ───── 폰에 보내기 전에 서버가 알아챈 변경 (계약 02의 승인 폐기) ─────

    @ParameterizedTest
    @CsvSource({"FIELD,SCREEN_CHANGED", "TARGET,SCREEN_CHANGED", "ADDRESS,SCREEN_CHANGED", "BUTTON,NOT_APPROVED"})
    @DisplayName("승인한 화면과 달라 막은 쓰기가 있으면, 화면이 돌아와도 그 승인으로 쓰지 않고 새로 승인받음")
    void discardsApprovalWhenWriteMeetsChangedScreen(String change, ToolErrorCode errorCode) {
        long taskId = approved();
        changeScreen(taskId, change);
        assertThat(chooses(taskId, ActCall.input(List.of(new ActCall.Input(1, "이름")))).errorCode()).isEqualTo(errorCode);
        // 보내지 않은 쓰기로 남기고 어느 승인을 폐기했는지 기록. 제안의 상태는 새 제안을 저장할 때 바뀜
        assertThat(text("""
            SELECT CONCAT_WS(' ', c.status, c.error_code, c.is_write, c.sent_at IS NULL, a.plan_version)
            FROM browser_commands c JOIN planned_actions a ON a.id = c.planned_action_id WHERE c.task_id = ?
            """, taskId)).isEqualTo("FAILED " + errorCode + " 0 1 1");
        assertThat(status(taskId)).isEqualTo("EXECUTING");
        assertThat(plans(taskId)).containsExactly("APPROVED");
        restoreScreen(taskId);

        assertThat(chooses(taskId, ActCall.input(List.of(new ActCall.Input(1, "이름")))).errorCode())
            .isEqualTo(ToolErrorCode.NOT_APPROVED);
        assertThat(chooses(taskId, ActCall.click(2)).errorCode()).isEqualTo(ToolErrorCode.NOT_APPROVED);
        assertThat(number("SELECT COUNT(*) FROM browser_commands WHERE task_id = ? AND is_write", taskId)).isZero();
        assertThat(needsReconciliation(taskId)).isFalse(); // 보내지 않았으므로 결과 불명이 아님

        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(plans(taskId)).containsExactly("SUPERSEDED", "PENDING");
        approve(phone, taskId, 2);
        drive(phone, taskId);
        assertThat(phone.submitted).containsExactly(Map.of("이름", "김민수"));
        assertThat(plans(taskId)).containsExactly("SUPERSEDED", "DONE");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FIELD", "TARGET", "ADDRESS", "BUTTON"})
    @DisplayName("달라진 화면을 읽기만 하고 쓰지 않았으면, 화면이 돌아온 뒤 승인을 그대로 사용함")
    void keepsApprovalWhenChangedScreenWasOnlyRead(String change) {
        long taskId = approved();
        changeScreen(taskId, change);
        restoreScreen(taskId);

        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(plans(taskId)).containsExactly("DONE");
    }

    @Test
    @DisplayName("읽기가 SCREEN_CHANGED로 실패한 것만으로는 승인을 폐기하지 않음")
    void keepsApprovalWhenReadFails() {
        long taskId = approved();
        TaskRun run = takeQueued(taskId);
        taskRunService.start(run);
        taskRunService.apply(run, new RunOnPhone(new ReadCall(null)));
        phone.send(phone.claim().orElseThrow(), PracticePhone.failed(ResultErrorCode.SCREEN_CHANGED));

        runs(taskId, ActCall.input(List.of(new ActCall.Input(1, "이름"))));

        assertThat(phone.values).containsEntry("이름", "김민수");
        assertThat(plans(taskId)).containsExactly("APPROVED");
    }

    @Test
    @DisplayName("화면은 그대로인데 루프가 번호나 버튼을 잘못 골라 막은 것으로는 승인을 폐기하지 않음")
    void keepsApprovalWhenLoopChoseWrongItem() {
        phone.hasDraftButton = true;
        long taskId = approved();
        assertThat(chooses(taskId, ActCall.input(List.of(new ActCall.Input(2, "이름")))).errorCode())
            .isEqualTo(ToolErrorCode.ELEMENT_NOT_FOUND);
        assertThat(chooses(taskId, ActCall.click(1)).errorCode()).isEqualTo(ToolErrorCode.NOT_APPROVED);
        assertThat(chooses(taskId, ActCall.click(2)).errorCode()).isEqualTo(ToolErrorCode.NOT_APPROVED); // 임시 저장
        assertThat(number("SELECT COUNT(planned_action_id) FROM browser_commands WHERE task_id = ?", taskId)).isZero();

        runs(taskId, ActCall.input(List.of(new ActCall.Input(1, "이름"))));

        assertThat(phone.values).containsEntry("이름", "김민수");
        assertThat(plans(taskId)).containsExactly("APPROVED");
    }

    @Test
    @DisplayName("막은 쓰기를 기록하다 큐 등록에 실패하면 기록과 작업이 모두 그대로 남고, 다시 처리하면 승인을 폐기함")
    void rollsBackDiscardWithQueue() {
        long taskId = approved();
        changeScreen(taskId, "FIELD");
        ActCall input = ActCall.input(List.of(new ActCall.Input(1, "이름")));
        List<String> before = commands(taskId);
        long version = number("SELECT version FROM tasks WHERE id = ?", taskId);
        TaskRun run = queued(taskId).getFirst();
        failQueue(true);

        assertThatThrownBy(() -> taskRunService.apply(run, new RunOnPhone(input))).hasMessage("queue down");

        assertThat(commands(taskId)).isEqualTo(before);
        assertThat(number("SELECT version FROM tasks WHERE id = ?", taskId)).isEqualTo(version);
        assertThat(plans(taskId)).containsExactly("APPROVED");

        failQueue(false);
        assertThat(chooses(taskId, input).errorCode()).isEqualTo(ToolErrorCode.SCREEN_CHANGED);
        restoreScreen(taskId);
        assertThat(chooses(taskId, input).errorCode()).isEqualTo(ToolErrorCode.NOT_APPROVED);
    }

    // 루프가 잘못 골라도 서버가 막는지. FakeChatModel은 이런 호출을 고르지 않으므로 결과를 직접 반영
    @Test
    @DisplayName("승인 전에 고른 쓰기는 폰에 보내지 않고 실패로 기록하며, 루프가 이유를 알고 이어 감")
    void deniesWriteBeforeApproval() {
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        phone.step();

        for (ActCall write : List.of(ActCall.click(2), ActCall.input(List.of(new ActCall.Input(1, "이름"))))) {
            assertThat(chooses(taskId, write).errorCode()).isEqualTo(ToolErrorCode.NOT_APPROVED);
        }

        assertThat(commands(taskId))
            .containsExactly("OPEN DONE -", "CLICK FAILED NOT_APPROVED", "INPUT FAILED NOT_APPROVED");
        assertThat(number("SELECT COUNT(*) FROM browser_commands WHERE task_id = ? AND is_write", taskId)).isZero();
        assertThat(phone.values).containsEntry("이름", "");
        assertThat(phone.submitted).isEmpty();
    }

    @Test
    @DisplayName("승인한 뒤에도 승인하지 않은 칸이나 버튼은 막음")
    void deniesWriteOutsideApproval() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);

        assertThat(chooses(taskId, ActCall.click(1)).errorCode()).isEqualTo(ToolErrorCode.NOT_APPROVED);
        assertThat(chooses(taskId, ActCall.input(List.of(new ActCall.Input(1, "이메일")))).errorCode())
            .isEqualTo(ToolErrorCode.NOT_APPROVED);

        assertThat(phone.submitted).isEmpty();
    }

    @Test
    @DisplayName("값이 붙은 주소는 GET 폼의 제출일 수 있어, 폼을 본 뒤 다른 화면으로 옮겨도 승인 없이 열지 않음")
    void deniesSubmitByAddressAfterMoving() {
        phone.method = "GET";
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        phone.step();
        opens(taskId, PracticePhone.NOTICE);

        assertThat(chooses(taskId, ActCall.open(PracticePhone.FORM + "?name=김민수")).errorCode())
            .isEqualTo(ToolErrorCode.NOT_APPROVED);

        assertThat(phone.submitted).isEmpty();
    }

    @Test
    @DisplayName("화면을 보기 전에도 사용자가 적지 않은 값이 붙은 주소는 열지 않음")
    void deniesInventedAddress() {
        phone.method = "GET";
        allowSite(phone.userId);
        long taskId = request(phone);

        assertThat(chooses(taskId, ActCall.open(PracticePhone.FORM + "?name=김민수")).errorCode())
            .isEqualTo(ToolErrorCode.NOT_APPROVED);

        assertThat(phone.submitted).isEmpty();
    }

    @Test
    @DisplayName("사용자가 요청에 그대로 적은 주소는 값이 붙어 있어도 열 수 있고, 일부만 옮긴 주소는 열지 않음")
    void opensAddressWrittenByUser() {
        allowSite(phone.userId);
        long taskId = taskService.create(phone.userId, phone.deviceId,
            "(" + PracticePhone.SITE + "/meetup?id=12) 에서 날짜를 알려 줘").taskId();

        assertThat(chooses(taskId, ActCall.open(PracticePhone.SITE + "/meetup?id=1")).errorCode())
            .isEqualTo(ToolErrorCode.NOT_APPROVED);
        opens(taskId, PracticePhone.SITE + "/meetup?id=12");

        assertThat(phone.url).isEqualTo(PracticePhone.SITE + "/meetup?id=12");
    }

    @Test
    @DisplayName("내부 주소는 허용을 묻지도 열지도 않고 실패로 기록")
    void deniesBlockedSite() {
        long taskId = request(phone);

        assertThat(chooses(taskId, ActCall.open("http://169.254.169.254/latest")).errorCode())
            .isEqualTo(ToolErrorCode.SITE_NOT_ALLOWED);

        assertThat(commands(taskId)).containsExactly("OPEN FAILED SITE_NOT_ALLOWED");
        assertThat(status(taskId)).isEqualTo("PLANNING");
    }

    @Test
    @DisplayName("같은 결과를 다시 보내면 한 번만 이어 가고, 다른 결과로는 바꾸지 못함")
    void appliesResultOnce() {
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand open = phone.claim().orElseThrow();
        assertThat(phone.claim()).contains(open); // 결과를 보내기 전에는 같은 명령만 다시 받음
        CommandResult result = phone.execute(open);

        phone.send(open, result);
        TaskRun next = takeQueued(taskId);
        phone.send(open, result);

        assertThat(queued(taskId)).isEmpty();
        assertThatThrownBy(() -> phone.send(open, PracticePhone.failed(ResultErrorCode.PAGE_LOAD_FAILED)))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(BrowserCommandErrorCode.BROWSER_RESULT_CONFLICT));
        agentRunner.run(next);
        agentRunner.run(next); // 큐가 같은 실행을 다시 전달해도 한 번만 반영
        assertThat(plans(taskId)).containsExactly("PENDING");
    }

    @Test
    @DisplayName("결과를 저장한 뒤 큐 등록에 실패하면 결과도 저장하지 않고, 폰이 다시 보내면 제출 없이 이어 감")
    void rollsBackResultWithQueue() {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        CommandResult result = phone.execute(click);
        long version = number("SELECT version FROM tasks WHERE id = ?", taskId);
        failQueue(true);

        assertThatThrownBy(() -> phone.send(click, result)).hasMessage("queue down");

        assertThat(commands(taskId).getLast()).isEqualTo("CLICK SENT -");
        assertThat(number("SELECT version FROM tasks WHERE id = ?", taskId)).isEqualTo(version);

        failQueue(false);
        phone.send(click, result);
        drive(phone, taskId);
        assertThat(phone.submitted).hasSize(1);
        assertThat(status(taskId)).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("승인을 저장하다 큐 등록에 실패하면 제안과 작업이 모두 승인 전으로 남음")
    void rollsBackApprovalWithQueue() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        failQueue(true);

        assertThatThrownBy(() -> approve(phone, taskId, 1)).hasMessage("queue down");

        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(plans(taskId)).containsExactly("PENDING");
        assertThat(queued(taskId)).isEmpty();
    }

    // 만료된 명령을 정리하고 작업을 이어 가는 것은 HEDGEV2-40, 41. 그 전에도 안전한지 확인
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("제출 명령이 만료되면 늦은 결과가 와도 다시 제출하지 않고, 같은 폰의 다른 작업은 끝까지 진행함")
    void neverResubmitsExpiredWrite(boolean delivered) {
        long taskId = submitting();
        ClaimedCommand click = delivered ? phone.claim().orElseThrow() : null;
        CommandResult result = delivered ? phone.execute(click) : null;
        // 만료는 서버의 시계로 판단함. MySQL 컨테이너의 시계와 조금 어긋나도 확실히 지난 시각이 되게 함
        jdbcClient.sql("""
            UPDATE browser_commands SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE WHERE task_id = ? AND type = 'CLICK'
            """).param(taskId).update();

        assertThat(phone.claim()).isEmpty();
        if (delivered) {
            phone.send(click, result);
        }
        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(delivered ? 1 : 0);
        assertThat(status(taskId)).isEqualTo("EXECUTING"); // 완료나 실패로 단정하지 않음
        assertThat(commands(taskId).getLast()).isEqualTo(delivered ? "CLICK SENT -" : "CLICK PENDING -");

        phone.values.put("이름", "");
        long next = requestUntilPlan(phone);
        approve(phone, next, 1);
        drive(phone, next);
        assertThat(status(next)).isEqualTo("COMPLETED");
        assertThat(phone.submitted).hasSize(delivered ? 2 : 1);
    }

    @Test
    @DisplayName("취소한 뒤 도착한 제출 결과는 기록만 하고, 작업을 되살리거나 다시 실행하지 않음")
    void keepsLateResultOfCanceledTask() {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        CommandResult result = phone.execute(click);
        transactionTemplate.executeWithoutResult(status ->
            taskStateService.finish(taskId, TaskStatus.CANCELED, null, "취소했어요.", true));

        phone.send(click, result);

        assertThat(status(taskId)).isEqualTo("CANCELED");
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(commands(taskId).getLast()).isEqualTo("CLICK DONE -");
        assertThat(queued(taskId)).isEmpty();
        assertThat(phone.claim()).isEmpty();
    }

    @Test
    @DisplayName("읽기 결과를 기다리다 끝난 작업의 결과는 화면 글 없이 저장하고 대화에 남기지 않음")
    void dropsScreenOfEndedTask() {
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand open = phone.claim().orElseThrow();
        transactionTemplate.executeWithoutResult(status ->
            taskStateService.finish(taskId, TaskStatus.CANCELED, null, null, false));
        List<Message> before = conversation(phone).messages();

        phone.send(open, phone.execute(open));

        assertThat(status(taskId)).isEqualTo("CANCELED");
        assertThat(queued(taskId)).isEmpty();
        assertThat(conversation(phone).messages()).isEqualTo(before);
        assertThat(number("SELECT COUNT(*) FROM browser_commands WHERE task_id = ? AND result LIKE '%신청하기%'", taskId))
            .isZero();
    }

    private void opens(long taskId, String url) {
        runs(taskId, ActCall.open(url));
    }

    // 루프가 고른 것을 폰이 실제로 실행해 결과까지 보냄
    private void runs(long taskId, ToolCall call) {
        TaskRun run = takeQueued(taskId);
        taskRunService.start(run);
        taskRunService.apply(run, new RunOnPhone(call));
        assertThat(phone.step()).isTrue();
    }

    // 승인받고 아직 아무것도 쓰지 않은 작업
    private long approved() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        return taskId;
    }

    // 승인한 뒤 화면이 바뀌었고, 서버도 바뀐 화면을 읽음
    private void changeScreen(long taskId, String change) {
        switch (change) {
            case "FIELD" -> phone.fieldLabel = "이메일";
            case "TARGET" -> phone.method = "GET";
            case "BUTTON" -> phone.submitLabel = "신청 취소";
            default -> { }
        }
        runs(taskId, change.equals("ADDRESS") ? ActCall.open(PracticePhone.NOTICE) : new ReadCall(null));
    }

    private void restoreScreen(long taskId) {
        phone.fieldLabel = "이름";
        phone.method = "POST";
        phone.submitLabel = "신청하기";
        runs(taskId, ActCall.open(PracticePhone.FORM));
    }

    // 루프가 call을 고른 것으로 반영한 뒤, 폰이 받을 명령이 없고 다음 실행의 기록에 그 실패가 있는지 확인
    private ToolResult chooses(long taskId, ActCall call) {
        TaskRun run = takeQueued(taskId);
        assertThat(taskRunService.start(run)).isPresent();
        assertThat(taskRunService.apply(run, new RunOnPhone(call))).isTrue();
        assertThat(phone.claim()).isEmpty();
        List<TaskRun> next = queued(taskId);
        assertThat(next).hasSize(1);
        ToolStep last = taskRunService.start(next.getFirst()).orElseThrow().history().getLast();
        assertThat(last.call()).isEqualTo(call);
        return last.result();
    }

    // 트랜잭션 검사를 거치지 않도록 프록시 안의 스파이를 바꿈. 테스트가 끝나면 원래대로 돌아감
    private void failQueue(boolean fail) {
        TaskQueue spy = AopTestUtils.getTargetObject(taskQueue);
        (fail ? doThrow(new IllegalStateException("queue down")) : doCallRealMethod()).when(spy).enqueue(any());
    }

    // 승인하고 입력까지 마쳐 다음 명령이 제출인 작업
    private long submitting() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand input = phone.claim().orElseThrow();
        assertThat(input.type()).isEqualTo(CommandType.INPUT);
        phone.send(input, phone.execute(input));
        agentRunner.run(takeQueued(taskId));
        assertThat(commands(taskId).getLast()).isEqualTo("CLICK PENDING -");
        return taskId;
    }
}
