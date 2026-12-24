package com.hedge.task;

import com.hedge.agent.tool.AskCall;
import com.hedge.common.entity.BaseCreatedEntity;
import com.hedge.task.approval.PlanSnapshot;
import com.hedge.task.approval.ResultCard;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 사용자에게 승인받을 제안 하나. 저장한 뒤에는 PlannedActionRepository의 조건부 UPDATE로만 바꿈
@Entity
@Table(name = "planned_actions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class PlannedAction extends BaseCreatedEntity {

    @Column(nullable = false, updatable = false)
    private Long taskId;

    @Column(nullable = false, updatable = false)
    private Long sitePermissionId;

    @Column(nullable = false, updatable = false)
    private int planVersion;

    @Column(nullable = false, updatable = false, length = 2048)
    private String targetUrl;

    @Column(nullable = false, updatable = false, length = 200)
    private String title;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private List<AskCall.Field> inputValues;

    @Column(updatable = false, length = 500)
    private String reason;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 12)
    private PlanStatus status;

    private Instant approvedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    private ResultCard result; // 반영 여부를 확인한 뒤 사용자에게 알린 결과

    private Instant executedAt;

    PlannedAction(
        Long taskId, int planVersion, PlanSnapshot snapshot, String title, List<AskCall.Field> inputValues, String reason
    ) {
        this.taskId = taskId;
        this.sitePermissionId = snapshot.sitePermissionId();
        this.planVersion = planVersion;
        this.targetUrl = snapshot.targetUrl();
        this.title = title;
        this.inputValues = inputValues;
        this.reason = reason;
        this.status = PlanStatus.PENDING;
    }
}
