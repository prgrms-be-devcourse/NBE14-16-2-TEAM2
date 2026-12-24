package com.hedge.task;

import com.hedge.common.error.BusinessException;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TaskService {

    private final TaskRepository taskRepository;
    private final MessageWriter messageWriter;
    private final TaskQueue taskQueue;

    // 작업, 사용자의 메시지, 큐 등록은 모두 저장되거나 모두 취소됨
    @Transactional
    public TaskRef create(Long userId, Long deviceId, String request) {
        taskRepository.lockDevice(userId, deviceId)
            .orElseThrow(() -> new BusinessException(TaskErrorCode.DEVICE_NOT_REGISTERED));
        // 작업을 저장하면 외래 키 때문에 사용자 행에 공유 잠금이 걸림. 그 뒤에 잠그면 동시 요청끼리 교착
        taskRepository.lockUser(userId);
        Task task = taskRepository.save(Task.request(userId, deviceId, request));
        messageWriter.write(task, MessageRole.USER, MessageType.TEXT, request, null);
        taskQueue.enqueue(new TaskRun(task.getId(), task.getVersion()));
        return task.toRef();
    }
}
