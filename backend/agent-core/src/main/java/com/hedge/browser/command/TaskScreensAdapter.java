package com.hedge.browser.command;

import com.hedge.task.TaskScreens;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class TaskScreensAdapter implements TaskScreens {

    private final BrowserCommandRepository commandRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void clear(long taskId) {
        commandRepository.findByTaskIdForUpdate(taskId).forEach(BrowserCommand::removeScreen);
        commandRepository.flush(); // 뒤에서 users를 잠그기 전에 끝냄
    }
}
