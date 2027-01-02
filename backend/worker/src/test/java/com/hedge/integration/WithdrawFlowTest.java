package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.common.error.BusinessException;
import com.hedge.task.queue.TaskRun;
import com.hedge.user.UserDeletionService;
import com.hedge.user.UserErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// 실제 루프가 만든 작업, 제안, 명령이 있는 사용자의 탈퇴
class WithdrawFlowTest extends IntegrationTestSupport {

    @Autowired
    UserDeletionService userDeletionService;

    @Test
    @DisplayName("승인한 신청을 제출하는 동안은 탈퇴할 수 없고, 끝나면 제안과 명령까지 모두 지워짐")
    void withdrawsAfterExecution() {
        PracticePhone phone = newPhone();
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        agentRunner.run(takeQueued(taskId));
        assertThat(status(taskId)).isEqualTo("EXECUTING");

        assertThatThrownBy(() -> userDeletionService.delete(phone.userId))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(UserErrorCode.EXECUTION_IN_PROGRESS));

        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(phone.submitted).hasSize(1);
        userDeletionService.delete(phone.userId);
        assertThat(number("SELECT COUNT(*) FROM users WHERE id = ?", phone.userId)).isZero();
        assertThat(commands(taskId)).isEmpty();
    }

    @Test
    @DisplayName("루프가 도는 동안 탈퇴하면 루프의 결과는 버려지고, 큐에 남은 실행은 아무 일도 하지 않음")
    void dropsRunningLoop() {
        PracticePhone phone = newPhone();
        long taskId = request(phone);
        TaskRun run = takeQueued(taskId);
        assertThat(taskRunService.start(run)).isPresent();

        userDeletionService.delete(phone.userId);

        assertThat(taskRunService.apply(run, new Answered("늦은 답"))).isFalse();
        agentRunner.run(run);
        assertThat(number("SELECT COUNT(*) FROM task_messages WHERE task_id = ?", taskId)).isZero();
    }
}
