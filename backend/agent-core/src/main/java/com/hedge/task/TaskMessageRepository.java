package com.hedge.task;

import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

interface TaskMessageRepository extends JpaRepository<TaskMessage, Long> {

    List<TaskMessage> findByUserIdOrderByIdDesc(Long userId, Limit limit);

    List<TaskMessage> findByUserIdAndIdLessThanOrderByIdDesc(Long userId, Long before, Limit limit);

    List<TaskMessage> findByUserIdAndIdGreaterThanOrderByIdAsc(Long userId, Long after, Limit limit);

    List<TaskMessage> findByTaskIdAndIdGreaterThanOrderById(Long taskId, Long after);

    List<TaskMessage> findByTaskIdAndRole(Long taskId, MessageRole role);
}
