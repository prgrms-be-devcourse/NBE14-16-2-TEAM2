package com.hedge.task;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface TaskRepository extends JpaRepository<Task, Long> {

    Optional<Task> findByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM Task t WHERE t.id = :id")
    Optional<Task> findByIdForUpdate(Long id);

    // 다른 요청이 잠갔으면 기다리지 않고 빈 값
    @Query(nativeQuery = true, value = "SELECT id FROM tasks WHERE id = :id FOR UPDATE SKIP LOCKED")
    Optional<Long> lockIfFree(Long id);

    // 잠그지 않고 읽은 번호
    @Query("SELECT t.version FROM Task t WHERE t.id = :id")
    Optional<Long> findVersion(Long id);

    // 끝나지 않은 작업과, 취소했지만 반영 여부를 확인하는 작업
    @Query("""
        SELECT t FROM Task t
        WHERE t.userId = :userId
          AND (t.status NOT IN (TaskStatus.COMPLETED, TaskStatus.REJECTED, TaskStatus.CANCELED,
                                TaskStatus.EXPIRED, TaskStatus.FAILED)
               OR (t.status = TaskStatus.CANCELED AND t.reconciliationRequired = TRUE))
        ORDER BY t.id
        """)
    List<Task> findActive(Long userId);

    // 끝나지 않은 작업과 반영 여부를 확인할 작업. 잠그지 않고 번호만 읽음
    @Query("""
        SELECT t.id FROM Task t
        WHERE t.userId = :userId
          AND (t.status NOT IN (TaskStatus.COMPLETED, TaskStatus.REJECTED, TaskStatus.CANCELED,
                                TaskStatus.EXPIRED, TaskStatus.FAILED)
               OR t.reconciliationRequired = TRUE)
        ORDER BY t.id
        """)
    List<Long> findUnsettledIds(Long userId);

    // 다른 사용자의 기기도 없는 기기와 같음. 확인한 뒤 작업을 저장할 때까지 지워지지 않게 잠금
    @Query(nativeQuery = true, value = "SELECT id FROM devices WHERE id = :deviceId AND user_id = :userId FOR SHARE")
    Optional<Long> lockDevice(Long userId, Long deviceId);

    // 사이트 허용의 답(HEDGEV2-18)과 명령 전달은 기기를 배타로 잠금. 공유로 먼저 잠그면 같은 폰의 두 요청이 서로 기다려 교착됨
    @Query(nativeQuery = true, value = "SELECT id FROM devices WHERE id = :deviceId AND user_id = :userId FOR UPDATE")
    Optional<Long> lockDeviceForUpdate(Long userId, Long deviceId);

    // 기다리는 기한이 지난 작업. 잠그지 않고 번호만 읽음
    @Query("SELECT t.id FROM Task t WHERE t.status IN :statuses AND t.expiresAt <= :now ORDER BY t.id")
    List<Long> findDueIds(Collection<TaskStatus> statuses, Instant now, Limit limit);

    // 끝낸 작업에 남은, 아직 보내지 않은 명령. 이미 보낸 명령은 실행됐을 수 있어 취소로 단정하지 않음
    @Modifying
    @Query(nativeQuery = true, value = """
        UPDATE browser_commands SET status = 'CANCELED', completed_at = :now
        WHERE task_id = :taskId AND status = 'PENDING'
        """)
    int cancelPendingCommands(Long taskId, Instant now);

    // 같은 사용자의 메시지가 ID 순서대로 커밋되게 함. 순서가 뒤바뀌면 after로 조회하는 앱이 앞 번호를 영영 놓침
    @Query(nativeQuery = true, value = "SELECT id FROM users WHERE id = :userId FOR UPDATE")
    Optional<Long> lockUser(Long userId);
}
