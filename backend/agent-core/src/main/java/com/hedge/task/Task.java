package com.hedge.task;

import com.hedge.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * 사용자가 맡긴 일 하나. 행을 잠근 상태에서만 변경.
 *
 * <p>version은 작업에 일어난 사건의 번호이면서 큐 작업의 번호. 상태가 바뀌거나 다음 실행을 등록할 때 1씩 커지고,
 * 번호가 다른 큐 작업과 실행 결과는 버림. 워커가 진행권을 얻을 때는 커지지 않음. 커지면 워커가 죽은 뒤 되살아난
 * 같은 번호의 큐 작업이 이어서 처리할 수 없음. JPA의 @Version은 모든 변경에 커지므로 사용하지 않음.
 */
@Entity
@Table(name = "tasks")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class Task extends BaseEntity {

    @Column(nullable = false, updatable = false)
    private Long userId;

    private Long deviceId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 30)
    private TaskType type;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 10)
    private TaskSource source;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private TaskStatus status;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(updatable = false)
    private String originalRequest;

    private Long pendingMessageId; // 답을 기다리는 카드. 승인 카드는 planVersion으로 찾으므로 null

    private Instant expiresAt;

    // JdbcModelCallCounter만 변경. 여기서 함께 저장하면 그 사이 늘어난 횟수를 되돌리게 됨
    @Column(nullable = false, updatable = false)
    private int modelCallCount;

    @Column(nullable = false)
    private boolean reconciliationRequired;

    private String failReason;

    @Column(nullable = false)
    private long version;

    static Task request(Long userId, Long deviceId, String request) {
        Task task = new Task();
        task.userId = userId;
        task.deviceId = deviceId;
        task.type = TaskType.CHAT;
        task.source = TaskSource.USER;
        task.status = TaskStatus.RECEIVED;
        task.originalRequest = request;
        return task;
    }

    // 워커가 처음 진행권을 얻음. 이미 진행 중이면 그대로
    void begin() {
        if (status == TaskStatus.RECEIVED) {
            status = TaskStatus.PLANNING;
        }
    }

    // 워커가 승인을 다시 확인하고 실행을 시작. begin과 같은 이유로 version은 그대로
    void startExecution() {
        if (status != TaskStatus.APPROVED) {
            throw new IllegalStateException("Task " + getId() + " is not approved: " + status);
        }
        status = TaskStatus.EXECUTING;
    }

    void moveTo(TaskStatus next) {
        if (!status.canMoveTo(next)) {
            throw new IllegalStateException("Task " + getId() + " cannot move from " + status + " to " + next);
        }
        status = next;
        pendingMessageId = null;
        expiresAt = null;
        version++;
    }

    // messageId는 답할 카드. 승인 카드면 null
    void waitForUser(TaskStatus next, Long messageId, Instant expiresAt) {
        moveTo(next);
        this.pendingMessageId = messageId;
        this.expiresAt = expiresAt;
    }

    void end(TaskStatus next, String failReason) {
        moveTo(next);
        this.failReason = failReason;
    }

    void requireReconciliation() {
        reconciliationRequired = true;
    }

    // 반영 여부를 확인할 때까지 상태를 그대로 두고 멈춤
    void hold() {
        requireReconciliation();
        moveTo(status);
    }

    // 반영 여부를 사이트에서 확인했음
    void settle() {
        reconciliationRequired = false;
    }

    // 이미 정해진 폰은 바꾸지 않음
    void assignDevice(Long deviceId) {
        if (this.deviceId == null) {
            this.deviceId = deviceId;
        }
    }

    TaskRef toRef() {
        return new TaskRef(getId(), userId, deviceId, status, pendingMessageId, version, reconciliationRequired);
    }
}
