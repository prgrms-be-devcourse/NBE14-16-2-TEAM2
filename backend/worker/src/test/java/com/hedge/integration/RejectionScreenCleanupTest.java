package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hedge.browser.command.BrowserCommandErrorCode;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.common.error.BusinessException;
import com.hedge.task.TaskExpiryService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// 거절과 만료로 끝난 작업의 화면도 지우고, 재전송을 구분할 정보는 남기는지. 화면이 남지 않는지는 IntegrationTestSupport가 확인
class RejectionScreenCleanupTest extends IntegrationTestSupport {

    @Autowired
    TaskExpiryService expiryService;

    PracticePhone phone;
    long taskId;
    List<String> before;

    @BeforeEach
    void requestPlan() {
        phone = newPhone();
        allowSite(phone.userId);
        taskId = requestUntilPlan(phone);
        before = digests();
        assertThat(before).hasSize(1);
        assertThat(screens()).isEqualTo(1);
    }

    @Test
    @DisplayName("거절하면 읽은 화면을 지우고, 같은 결과는 받아들이고 다른 결과는 거절함")
    void clearsWhenRejected() {
        approvalService.reject(phone.userId, phone.deviceId, taskId, 1, "다음에 할게요");

        assertThat(status(taskId)).isEqualTo("REJECTED");
        assertCleared();
    }

    @Test
    @DisplayName("만료 처리로 끝나도 화면을 지움")
    void clearsWhenExpired() {
        assertThat(expiryService.expire(taskId, Instant.now().plus(Duration.ofHours(25)))).isTrue();

        assertThat(status(taskId)).isEqualTo("EXPIRED");
        assertCleared();
    }

    @Test
    @DisplayName("거절이 취소되면 화면과 제안이 그대로 남음")
    void rollsBackRejection() {
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            approvalService.reject(phone.userId, phone.deviceId, taskId, 1, "다음에 할게요");
            throw new IllegalStateException("rolled back");
        })).hasMessage("rolled back");

        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(plans(taskId)).containsExactly("PENDING");
        assertThat(digests()).isEqualTo(before);
        assertThat(screens()).isEqualTo(1);
    }

    @RepeatedTest(20)
    @DisplayName("거절, 만료, 결과의 재전송, 해제가 겹쳐도 교착이 없고 한 번만 끝남")
    void endsOnce() throws Exception {
        ClaimedCommand open = phone.sent.keySet().iterator().next();
        CommandResult result = phone.sent.get(open);

        List<String> results = together(List.of(
            () -> outcomeOf(() -> approvalService.reject(phone.userId, phone.deviceId, taskId, 1, "다음에")),
            () -> outcomeOf(() -> expiryService.expire(taskId, Instant.now().plus(Duration.ofHours(25)))),
            () -> outcomeOf(() -> commandService.saveResult(phone.userId, phone.deviceId, open.commandId(), result)),
            () -> outcomeOf(() -> revocationService.revoke(phone.userId, siteId(phone.userId)))));

        assertThat(results.getFirst()).isIn("OK", "INVALID_STATE", "PLAN_EXPIRED");
        assertThat(results.subList(1, 4)).containsOnly("OK");
        assertThat(status(taskId)).isIn("REJECTED", "EXPIRED", "CANCELED");
        assertThat(plans(taskId)).containsExactly("CANCELED");
        assertCleared();
    }

    private static String outcomeOf(Runnable action) {
        try {
            action.run();
            return "OK";
        } catch (BusinessException e) {
            return e.getErrorCode().getCode();
        }
    }

    private void assertCleared() {
        assertThat(screens()).isZero();
        phone.sent.forEach((command, result) -> {
            commandService.saveResult(phone.userId, phone.deviceId, command.commandId(), result);
            assertThatThrownBy(() -> commandService.saveResult(phone.userId, phone.deviceId, command.commandId(),
                PracticePhone.failed(ResultErrorCode.PAGE_LOAD_FAILED)))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(BrowserCommandErrorCode.BROWSER_RESULT_CONFLICT));
        });
        assertThat(digests()).isEqualTo(before);
        assertThat(queued(taskId)).isEmpty();
    }

    private long screens() {
        return number("SELECT COUNT(*) FROM browser_commands c WHERE c.task_id = ? AND " + HAS_SCREEN, taskId);
    }

    private List<String> digests() {
        return jdbcClient.sql("""
            SELECT CONCAT_WS(' ', status, error_code, sent_at, result ->> '$.digest', result ->> '$.late')
            FROM browser_commands WHERE task_id = ? AND result IS NOT NULL ORDER BY command_no
            """).param(taskId).query(String.class).list();
    }
}
