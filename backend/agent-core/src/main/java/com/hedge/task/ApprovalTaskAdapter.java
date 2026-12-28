package com.hedge.task;

import com.hedge.agent.tool.AskCall;
import com.hedge.task.approval.ApprovalTasks;
import com.hedge.task.approval.PlanCard;
import com.hedge.task.approval.ResultCard;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 승인 서비스가 작업 상태, 메시지, 큐를 바꾸는 통로. 바꾼 내용은 바로 DB에 보내 같은 트랜잭션의 SQL로도 보임
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class ApprovalTaskAdapter implements ApprovalTasks {

    private final TaskRepository taskRepository;
    private final TaskMessageRepository messageRepository;
    private final MessageWriter messageWriter;
    private final TaskQueue taskQueue;
    private final TaskScreens taskScreens;

    @Override
    public boolean lockDevice(long userId, long deviceId) {
        return taskRepository.lockDevice(userId, deviceId).isPresent();
    }

    @Override
    public Optional<LockedTask> lock(long taskId) {
        return taskRepository.findByIdForUpdate(taskId).map(task -> new LockedTask(
            task.getId(), task.getUserId(), task.getDeviceId(), task.getStatus().name(), task.getVersion(),
            task.getExpiresAt(), task.isReconciliationRequired()));
    }

    @Override
    public List<String> findUserTexts(long taskId) {
        return messageRepository.findByTaskIdAndRole(taskId, MessageRole.USER).stream()
            // 고른 선택지의 글은 모델이 지은 것. 넣으면 모델이 선택지에 적은 주소를 사용자가 적은 주소로 믿게 됨
            .filter(message -> CardReply.of(message).filter(reply -> reply.optionId() != null).isEmpty())
            .map(TaskMessage::getContent).toList();
    }

    @Override
    public void awaitApproval(long taskId, String content, PlanCard card, Instant expiresAt) {
        Task task = find(taskId);
        messageWriter.write(task, MessageRole.AGENT, MessageType.PLAN, content, toPayload(card));
        task.waitForUser(TaskStatus.AWAITING_APPROVAL, null, expiresAt);
        taskRepository.flush();
    }

    @Override
    public void handOff(long taskId, String content, AskCall.HandoffReason reason, String siteOrigin) {
        messageWriter.showCard(find(taskId), Card.handoff(content, reason, siteOrigin));
        taskRepository.flush();
    }

    @Override
    public void approve(long taskId, long deviceId) {
        Task task = find(taskId);
        task.assignDevice(deviceId);
        task.moveTo(TaskStatus.APPROVED);
        taskRepository.flush();
        taskQueue.enqueue(new TaskRun(taskId, task.getVersion()));
    }

    @Override
    public void startExecution(long taskId) {
        find(taskId).startExecution();
        taskRepository.flush();
    }

    @Override
    public void finish(long taskId, String content, ResultCard card) {
        Task task = find(taskId);
        task.settle();
        if (card.status() == AskCall.Status.DONE) {
            task.moveTo(TaskStatus.COMPLETED);
        } else {
            task.end(TaskStatus.FAILED, "RESULT_FAILED");
        }
        taskScreens.clear(taskId);
        messageWriter.write(task, MessageRole.AGENT, MessageType.RESULT, content, toPayload(card));
        taskRepository.flush();
    }

    @Override
    public void holdForReconciliation(long taskId, String text) {
        Task task = find(taskId);
        messageWriter.writeAgentText(task, text);
        task.hold();
        taskRepository.flush();
    }

    private Task find(long taskId) {
        return taskRepository.findByIdForUpdate(taskId).orElseThrow();
    }

    // snapshot은 서버 내부용. MessageType.PLAN의 공개 항목에 없어 앱에는 보내지 않음
    private static Map<String, Object> toPayload(PlanCard card) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("planVersion", card.planVersion());
        payload.put("siteOrigin", card.siteOrigin());
        payload.put("targetUrl", card.targetUrl());
        payload.put("title", card.title());
        payload.put("fields", card.fields());
        payload.put("reason", card.reason());
        payload.put("target", card.target());
        payload.put("snapshot", card.snapshot());
        return payload;
    }

    private static Map<String, Object> toPayload(ResultCard card) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("planVersion", card.planVersion());
        payload.put("siteOrigin", card.siteOrigin());
        payload.put("targetUrl", card.targetUrl());
        payload.put("status", card.status());
        payload.put("title", card.title());
        payload.put("fields", card.fields());
        return payload;
    }
}
