package com.hedge.common.entity;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import java.time.Instant;
import lombok.Getter;
import org.springframework.data.annotation.LastModifiedDate;

// created_at과 updated_at이 모두 있는 테이블용. 예: users, tasks, watches
@Getter
@MappedSuperclass
public abstract class BaseEntity extends BaseCreatedEntity {

    @LastModifiedDate
    @Column(nullable = false)
    private Instant updatedAt;
}
