package com.hedge.task;

import com.hedge.task.approval.ResultCard;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface PlannedActionRepository extends JpaRepository<PlannedAction, Long> {

    boolean existsByTaskIdAndStatus(Long taskId, PlanStatus status);

    // 아직 유효한 제안. 버전이 작은 것부터
    @Query("""
        SELECT p FROM PlannedAction p
        WHERE p.taskId IN :taskIds AND p.status IN (PlanStatus.PENDING, PlanStatus.APPROVED)
        ORDER BY p.planVersion
        """)
    List<PlannedAction> findCurrent(Collection<Long> taskIds);

    @Modifying
    @Query("""
        UPDATE PlannedAction p SET p.status = PlanStatus.SUPERSEDED
        WHERE p.taskId = :taskId AND p.status IN (PlanStatus.PENDING, PlanStatus.APPROVED)
        """)
    void supersede(Long taskId);

    @Modifying
    @Query("""
        UPDATE PlannedAction p SET p.status = PlanStatus.APPROVED, p.approvedAt = :approvedAt
        WHERE p.id = :id AND p.status = PlanStatus.PENDING
        """)
    int approve(Long id, Instant approvedAt);

    @Modifying
    @Query("""
        UPDATE PlannedAction p SET p.status = PlanStatus.CANCELED
        WHERE p.id = :id AND p.status = PlanStatus.PENDING
        """)
    int reject(Long id);

    @Modifying
    @Query("""
        UPDATE PlannedAction p SET p.status = :status, p.result = :result, p.executedAt = :executedAt
        WHERE p.id = :id AND p.status = PlanStatus.APPROVED
        """)
    int finish(Long id, PlanStatus status, ResultCard result, Instant executedAt);

    @Modifying
    @Query("""
        UPDATE PlannedAction p SET p.status = PlanStatus.CANCELED
        WHERE p.taskId = :taskId AND p.status IN :statuses
        """)
    void cancel(Long taskId, Collection<PlanStatus> statuses);
}
