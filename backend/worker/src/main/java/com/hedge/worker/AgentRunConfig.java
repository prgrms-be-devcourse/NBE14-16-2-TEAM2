package com.hedge.worker;

import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.ExecutionOperations;
import com.github.kagkarlsson.scheduler.task.FailureHandler;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.hedge.agent.loop.AgentLoop;
import com.hedge.agent.loop.ChatAgentLoop;
import com.hedge.agent.loop.ModelCallCounter;
import com.hedge.agent.loop.PastMessages;
import com.hedge.agent.tool.PageReader;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.task.TaskRunService;
import com.hedge.task.queue.QueueJobs;
import com.hedge.task.queue.TaskRun;
import java.time.Duration;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;

// 큐에 등록된 작업을 루프로 처리. 워커가 죽으면 heartbeat가 끊긴 뒤 같은 번호로 다시 실행됨
@Configuration
public class AgentRunConfig {

    static final int MAX_ATTEMPTS = 3;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(5);

    @Bean
    public OneTimeTask<Void> agentRunJob(AgentRunner agentRunner, TaskRunService taskRunService) {
        return Tasks.oneTime(QueueJobs.AGENT_RUN)
            .onFailure(new RetryThenGiveUp(taskRunService))
            .execute((instance, context) -> agentRunner.run(TaskRun.parse(instance.getId())));
    }

    // 다른 AgentLoop 빈이 있으면 그쪽을 사용. 테스트에서 루프를 바꿀 때 씀. 모델은 ChatModelConfig의 설정을 따름
    // 공개 페이지 읽기(PageReader)는 C가 구현하기 전까지 실패로 알림. 폰으로 읽는 것은 상관없음
    @Bean
    @Fallback
    public AgentLoop chatAgentLoop(
        ChatModel chatModel, ModelCallCounter modelCallCounter, ObjectProvider<PageReader> pageReader,
        PastMessages pastMessages
    ) {
        return new ChatAgentLoop(chatModel, modelCallCounter, pageReader.getIfAvailable(
            () -> url -> ToolResult.failure(ToolErrorCode.PAGE_LOAD_FAILED, null)), pastMessages);
    }

    private record RetryThenGiveUp(TaskRunService taskRunService) implements FailureHandler<Void> {

        @Override
        public void onFailure(ExecutionComplete complete, ExecutionOperations<Void> operations) {
            if (complete.getExecution().consecutiveFailures + 1 < MAX_ATTEMPTS) {
                operations.reschedule(complete, complete.getTimeDone().plus(RETRY_DELAY));
                return;
            }
            // 순서를 바꾸면 안 됨. 큐에서 먼저 지우고 저장에 실패하면 작업이 영영 끝나지 않음
            taskRunService.giveUp(TaskRun.parse(complete.getExecution().getId()));
            operations.remove();
        }
    }
}
