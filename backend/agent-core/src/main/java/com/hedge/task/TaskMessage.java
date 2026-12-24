package com.hedge.task;

import com.hedge.common.entity.BaseCreatedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 대화의 메시지 하나. 저장한 뒤에는 바뀌지 않음
@Entity
@Table(name = "task_messages")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class TaskMessage extends BaseCreatedEntity {

    @Column(nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false)
    private Long taskId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 10)
    private MessageRole role;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 30)
    private MessageType type;

    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    @Column(nullable = false, updatable = false)
    private String content;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(updatable = false)
    private Map<String, Object> payload;

    TaskMessage(Task task, MessageRole role, MessageType type, String content, Map<String, Object> payload) {
        this.userId = task.getUserId();
        this.taskId = task.getId();
        this.role = role;
        this.type = type;
        this.content = content;
        this.payload = payload;
    }

    Map<String, Object> publicPayload() {
        if (payload == null || type == MessageType.TEXT) {
            return null;
        }
        Map<String, Object> visible = new LinkedHashMap<>();
        type.publicKeys().forEach(key -> visible.put(key, payload.get(key)));
        return visible;
    }
}
