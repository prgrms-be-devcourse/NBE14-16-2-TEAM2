package com.hedge.browser.command;

import com.hedge.task.EventOutcome;
import com.hedge.task.TaskStateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
class TaskFollowUpAdapter implements TaskFollowUp {

    private final TaskStateService taskStateService;
    private final BrowserCommandRepository commandRepository;

    // 끝났거나 이어서 진행할 수 없는 작업이어도 결과는 저장돼야 하므로 예외를 던지지 않음
    // 큐 등록 같은 실제 오류는 그대로 던져 결과 저장까지 취소하고, 폰이 다시 보내게 함
    @Override
    public void onCommandFinished(long taskId, long commandId) {
        BrowserCommand command = commandRepository.findById(commandId).orElseThrow();
        if (command.isWrite() && command.getErrorCode() == ResultErrorCode.RESULT_UNKNOWN) {
            taskStateService.requireReconciliation(taskId);
        }
        EventOutcome outcome = taskStateService.resume(taskId);
        if (outcome != EventOutcome.ACCEPTED) {
            log.info("Task {} not resumed by command {}: {}", taskId, commandId, outcome);
        }
    }
}
