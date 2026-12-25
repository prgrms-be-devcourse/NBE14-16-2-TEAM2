package com.hedge.browser.command;

import com.hedge.common.entity.BaseCreatedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 폰에 보낼 명령 하나. ID가 commandId이고 commandNo는 작업 안의 순서
@Entity
@Table(name = "browser_commands")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BrowserCommand extends BaseCreatedEntity {

    static final Duration TIME_TO_LIVE = Duration.ofSeconds(30);

    @Column(nullable = false, updatable = false)
    private Long taskId;

    @Column(updatable = false)
    private Long plannedActionId; // 쓰기와, 승인을 폐기하게 한 거절에만 있음

    @Column(nullable = false, updatable = false)
    private int commandNo;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 20)
    private CommandType type;

    @Column(name = "is_write", nullable = false, updatable = false)
    private boolean write;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private CommandPayload payload;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 10)
    private CommandStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    private StoredResult result;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 50)
    private ResultErrorCode errorCode;

    @Column(nullable = false, updatable = false)
    private Instant expiresAt;

    private Instant sentAt; // 처음 전달한 시각. 다시 전달해도 바뀌지 않음

    private Instant completedAt;

    BrowserCommand(
        Long taskId, Long plannedActionId, int commandNo, CommandType type, CommandPayload payload, Instant now
    ) {
        this.taskId = taskId;
        this.plannedActionId = plannedActionId;
        this.commandNo = commandNo;
        this.type = type;
        this.write = plannedActionId != null;
        this.payload = payload;
        this.status = CommandStatus.PENDING;
        this.expiresAt = now.plus(TIME_TO_LIVE);
    }

    // 보내지 않고 거절한 도구 호출. 쓰기로 고른 것도 실행하지 않았으므로 write는 false
    // discardedPlanId는 이 거절로 더는 쓸 수 없게 된 제안. 승인과 상관없는 거절이면 null
    static BrowserCommand denied(
        Long taskId, Long discardedPlanId, int commandNo, CommandType type, CommandPayload payload,
        ResultErrorCode errorCode, Instant now
    ) {
        BrowserCommand command = new BrowserCommand(taskId, null, commandNo, type, payload, now);
        command.plannedActionId = discardedPlanId;
        command.status = CommandStatus.FAILED;
        command.errorCode = errorCode;
        command.completedAt = now;
        return command;
    }

    // 사이트에 반영됐거나 반영됐는지 모르는 쓰기인지. 칸을 채운 것만으로는 제출이 아니고, 시작하지 않은 것이 확실한 실패는 제외
    // 늦게 온 결과도 확인의 근거로 씀 (계약 02의 만료·중복·취소)
    boolean mayHaveSubmitted() {
        if (!write) {
            return false;
        }
        if (result == null) {
            return sentAt != null;
        }
        return result.result().status() == CommandResult.Status.DONE
            ? type == CommandType.CLICK : result.result().errorCode() == ResultErrorCode.RESULT_UNKNOWN;
    }

    // 한 번에 고른 칸 중 이 명령이 채우지 않은 칸이 남았는지
    boolean hasMoreInputs() {
        return type == CommandType.INPUT && payload.inputs().size() > 1;
    }

    // previous에 이어서 남은 칸을 채우는 명령인지
    boolean continuesInputsOf(BrowserCommand previous) {
        return type == CommandType.INPUT && write && previous.getId().equals(payload.screenCommandId())
            && payload.inputs().size() == previous.payload.inputs().size() - 1;
    }

    // 성공한 화면. 금지된 사이트라 글을 지웠거나 늦게 온 결과면 빈 값
    Optional<CommandResult> findScreen() {
        return status == CommandStatus.DONE && result != null && result.result().screen().text() != null
            ? Optional.of(result.result()) : Optional.empty();
    }

    boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    void complete(String digest, CommandResult result, Instant now) {
        this.result = new StoredResult(digest, false, result);
        this.status = result.status() == CommandResult.Status.DONE ? CommandStatus.DONE : CommandStatus.FAILED;
        this.errorCode = result.errorCode();
        this.completedAt = now;
    }

    // 상태는 그대로 둠. SENT로 남은 만료 명령은 만료 처리하는 쪽이 작업과 함께 TIMEOUT으로 바꿈
    void keepLateResult(String digest, CommandResult result) {
        this.result = new StoredResult(digest, true, result);
    }

    // 작업이 끝나면 화면만 지움. 재전송과 반영 여부를 판단할 digest, late, 상태, 오류 코드, 사이트는 남김
    void removeScreen() {
        if (result != null) {
            this.result = new StoredResult(result.digest(), result.late(), result.result().withoutScreenContent());
        }
    }
}
