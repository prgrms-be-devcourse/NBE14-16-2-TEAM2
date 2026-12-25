package com.hedge.browser.command;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface BrowserCommandRepository extends JpaRepository<BrowserCommand, Long> {

    // 이 폰이 실행할 명령이 있는 작업. 여러 작업을 잠그는 순서인 ID 순서
    @Query(nativeQuery = true, value = """
        SELECT DISTINCT t.id FROM browser_commands c
        JOIN tasks t ON t.id = c.task_id
        WHERE t.user_id = :userId AND t.device_id = :deviceId
          AND c.status IN ('PENDING', 'SENT') AND c.expires_at > :now
        ORDER BY t.id
        """)
    List<Long> findUnfinishedTaskIds(Long userId, Long deviceId, Instant now);

    // 이미 전달한 명령이 먼저, 나머지는 만든 순서
    @Query(nativeQuery = true, value = """
        SELECT c.* FROM browser_commands c
        JOIN tasks t ON t.id = c.task_id
        WHERE t.user_id = :userId AND t.device_id = :deviceId
          AND c.status IN ('PENDING', 'SENT') AND c.expires_at > :now
        ORDER BY c.status = 'SENT' DESC, c.id
        """)
    List<BrowserCommand> findUnfinished(Long userId, Long deviceId, Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM BrowserCommand c WHERE c.id = :id")
    Optional<BrowserCommand> findByIdForUpdate(Long id);

    Optional<BrowserCommand> findFirstByTaskIdAndStatusOrderByCommandNoDesc(Long taskId, CommandStatus status);

    Optional<BrowserCommand> findFirstByTaskIdOrderByCommandNoDesc(Long taskId);

    List<BrowserCommand> findByPlannedActionId(Long plannedActionId);

    List<BrowserCommand> findByTaskIdOrderByCommandNo(Long taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM BrowserCommand c WHERE c.taskId = :taskId ORDER BY c.commandNo")
    List<BrowserCommand> findByTaskIdForUpdate(Long taskId);

    @Query("SELECT COALESCE(MAX(c.commandNo), 0) FROM BrowserCommand c WHERE c.taskId = :taskId")
    int findLastCommandNo(Long taskId);

    // 조회한 뒤 취소되거나 만료됐으면 0
    @Modifying
    @Query("""
        UPDATE BrowserCommand c SET c.status = CommandStatus.SENT, c.sentAt = COALESCE(c.sentAt, :now)
        WHERE c.id = :id AND c.status IN (CommandStatus.PENDING, CommandStatus.SENT) AND c.expiresAt > :now
        """)
    int markSent(Long id, Instant now);

    @Modifying
    @Query("""
        UPDATE BrowserCommand c SET c.status = CommandStatus.CANCELED, c.completedAt = :now,
               c.errorCode = ResultErrorCode.NOT_APPROVED
        WHERE c.id = :id AND c.status = CommandStatus.PENDING
        """)
    int cancelNotApproved(Long id, Instant now);

    // 허용을 해제한 사이트에 아직 보내지 않은 명령. 작업 행을 잠그지 못했어도 전달과 겹치지 않게 상태를 조건으로 바꿈
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
        UPDATE browser_commands SET status = 'CANCELED', completed_at = :now, error_code = 'SITE_NOT_ALLOWED'
        WHERE task_id IN (:taskIds) AND status = 'PENDING' AND payload ->> '$.siteOrigin' = :siteOrigin
        """)
    int cancelBySite(Collection<Long> taskIds, String siteOrigin, Instant now);
}
