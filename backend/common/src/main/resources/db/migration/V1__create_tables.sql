-- ERD v4 (기획서 v2 수정안). 컬럼 설명은 ERD 문서 참고
-- 병합된 뒤에는 이 파일을 고치지 않음. 변경은 V3__내용.sql 처럼 새 파일로 추가
-- 시각은 모두 UTC. briefing_time과 schedules.cron만 한국 시간 기준

-- ───── 계정과 대화 ─────

CREATE TABLE users (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    email              VARCHAR(254) NOT NULL,
    password_hash      VARCHAR(100) NOT NULL,
    briefing_enabled   BOOLEAN      NOT NULL DEFAULT TRUE,
    briefing_time      TIME         NOT NULL DEFAULT '08:00:00',
    suggestion_enabled BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at         DATETIME(6)  NOT NULL,
    updated_at         DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_users_email UNIQUE (email)
);

CREATE TABLE devices (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    user_id    BIGINT       NOT NULL,
    install_id CHAR(36)     NOT NULL,
    push_token VARCHAR(255) NULL,
    created_at DATETIME(6)  NOT NULL,
    updated_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_devices_user_install UNIQUE (user_id, install_id),
    CONSTRAINT uk_devices_push_token UNIQUE (push_token),
    CONSTRAINT fk_devices_user FOREIGN KEY (user_id) REFERENCES users (id)
);

-- pending_message_id는 task_messages와 서로 가리키게 되어 FK 없음
CREATE TABLE tasks (
    id                      BIGINT       NOT NULL AUTO_INCREMENT,
    user_id                 BIGINT       NOT NULL,
    device_id               BIGINT       NULL,
    type                    VARCHAR(30)  NOT NULL,
    source                  VARCHAR(10)  NOT NULL,
    status                  VARCHAR(30)  NOT NULL,
    original_request        TEXT         NULL,
    dedup_key               VARCHAR(50)  NULL,
    pending_message_id      BIGINT       NULL,
    expires_at              DATETIME(6)  NULL,
    model_call_count        INT          NOT NULL DEFAULT 0,
    reconciliation_required BOOLEAN      NOT NULL DEFAULT FALSE,
    notified_at             DATETIME(6)  NULL,
    fail_reason             VARCHAR(255) NULL,
    version                 BIGINT       NOT NULL DEFAULT 0,
    created_at              DATETIME(6)  NOT NULL,
    updated_at              DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_tasks_user_dedup UNIQUE (user_id, dedup_key),
    INDEX idx_tasks_user_created (user_id, created_at),
    INDEX idx_tasks_status_expires (status, expires_at),
    CONSTRAINT fk_tasks_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_tasks_device FOREIGN KEY (device_id) REFERENCES devices (id) ON DELETE SET NULL
);

CREATE TABLE task_messages (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    user_id    BIGINT      NOT NULL,
    task_id    BIGINT      NOT NULL,
    role       VARCHAR(10) NOT NULL,
    type       VARCHAR(30) NOT NULL,
    content    TEXT        NOT NULL,
    payload    JSON        NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_task_messages_task (task_id, id),
    INDEX idx_task_messages_user (user_id, id),
    CONSTRAINT fk_task_messages_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_task_messages_task FOREIGN KEY (task_id) REFERENCES tasks (id)
);

-- ───── 웹 읽기와 쓰기 ─────

CREATE TABLE site_permissions (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL,
    site_origin VARCHAR(300) NOT NULL,
    status      VARCHAR(10)  NOT NULL,
    allowed_at  DATETIME(6)  NOT NULL,
    revoked_at  DATETIME(6)  NULL,
    created_at  DATETIME(6)  NOT NULL,
    updated_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_site_permissions_user_site UNIQUE (user_id, site_origin),
    CONSTRAINT fk_site_permissions_user FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE TABLE planned_actions (
    id                 BIGINT        NOT NULL AUTO_INCREMENT,
    task_id            BIGINT        NOT NULL,
    site_permission_id BIGINT        NOT NULL,
    plan_version       INT           NOT NULL,
    target_url         VARCHAR(2048) NOT NULL,
    title              VARCHAR(200)  NOT NULL,
    input_values       JSON          NOT NULL,
    reason             VARCHAR(500)  NULL,
    status             VARCHAR(12)   NOT NULL,
    result             JSON          NULL,
    approved_at        DATETIME(6)   NULL,
    executed_at        DATETIME(6)   NULL,
    created_at         DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_planned_actions_task_version UNIQUE (task_id, plan_version),
    CONSTRAINT fk_planned_actions_task FOREIGN KEY (task_id) REFERENCES tasks (id),
    CONSTRAINT fk_planned_actions_site FOREIGN KEY (site_permission_id) REFERENCES site_permissions (id)
);

-- is_write가 참이면 planned_action_id 필수. 승인 없는 쓰기 명령은 DB에서도 거절
CREATE TABLE browser_commands (
    id                BIGINT      NOT NULL AUTO_INCREMENT,
    task_id           BIGINT      NOT NULL,
    planned_action_id BIGINT      NULL,
    command_no        INT         NOT NULL,
    type              VARCHAR(20) NOT NULL,
    is_write          BOOLEAN     NOT NULL,
    payload           JSON        NOT NULL,
    status            VARCHAR(10) NOT NULL,
    result            JSON        NULL,
    error_code        VARCHAR(50) NULL,
    expires_at        DATETIME(6) NOT NULL,
    sent_at           DATETIME(6) NULL,
    completed_at      DATETIME(6) NULL,
    created_at        DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_browser_commands_task_no UNIQUE (task_id, command_no),
    CONSTRAINT ck_browser_commands_write CHECK (is_write = FALSE OR planned_action_id IS NOT NULL),
    CONSTRAINT fk_browser_commands_task FOREIGN KEY (task_id) REFERENCES tasks (id),
    CONSTRAINT fk_browser_commands_action FOREIGN KEY (planned_action_id) REFERENCES planned_actions (id)
);

CREATE TABLE watches (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    user_id         BIGINT        NOT NULL,
    url             VARCHAR(2048) NOT NULL,
    url_hash        CHAR(64)      NOT NULL,
    title           VARCHAR(200)  NULL,
    status          VARCHAR(10)   NOT NULL,
    last_content    MEDIUMTEXT    NULL,
    last_checked_at DATETIME(6)   NULL,
    last_changed_at DATETIME(6)   NULL,
    fail_reason     VARCHAR(255)  NULL,
    created_at      DATETIME(6)   NOT NULL,
    updated_at      DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_watches_user_url UNIQUE (user_id, url_hash),
    CONSTRAINT fk_watches_user FOREIGN KEY (user_id) REFERENCES users (id)
);

-- ───── 운영 ─────

-- target_id와 result_id는 가리키는 테이블이 요청마다 달라 FK 없음
CREATE TABLE command_receipts (
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    user_id       BIGINT      NOT NULL,
    request_key   VARCHAR(64) NOT NULL,
    command_type  VARCHAR(30) NOT NULL,
    target_id     BIGINT      NULL,
    request_hash  CHAR(64)    NOT NULL,
    response_code SMALLINT    NULL,
    result_type   VARCHAR(30) NULL,
    result_id     BIGINT      NULL,
    created_at    DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_command_receipts_user_key UNIQUE (user_id, request_key),
    INDEX idx_command_receipts_created (created_at),
    CONSTRAINT fk_command_receipts_user FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE TABLE llm_usage_logs (
    id            BIGINT         NOT NULL AUTO_INCREMENT,
    task_id       BIGINT         NULL,
    call_no       INT            NOT NULL,
    model         VARCHAR(50)    NOT NULL,
    status        VARCHAR(10)    NOT NULL,
    input_tokens  INT            NULL,
    output_tokens INT            NULL,
    reserved_cost DECIMAL(12, 6) NOT NULL,
    actual_cost   DECIMAL(12, 6) NULL,
    budget_month  CHAR(7)        NOT NULL,
    created_at    DATETIME(6)    NOT NULL,
    updated_at    DATETIME(6)    NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_llm_usage_logs_task_call UNIQUE (task_id, call_no),
    INDEX idx_llm_usage_logs_month_status (budget_month, status),
    CONSTRAINT fk_llm_usage_logs_task FOREIGN KEY (task_id) REFERENCES tasks (id) ON DELETE SET NULL
);

-- ───── 선택 기능 ─────

CREATE TABLE schedules (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL,
    request     TEXT         NOT NULL,
    cron        VARCHAR(100) NOT NULL,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    next_run_at DATETIME(6)  NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    updated_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_schedules_enabled_next (enabled, next_run_at),
    CONSTRAINT fk_schedules_user FOREIGN KEY (user_id) REFERENCES users (id)
);
