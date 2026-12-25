package com.hedge.api.browser;

import com.hedge.agent.tool.Page;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.browser.command.SubmissionTarget;
import com.hedge.browser.permission.SiteOrigin;
import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

// 화면 글이 들어 있으므로 로그에 남기지 않음
public record BrowserCommandResultRequest(
    @NotNull(message = "필수예요.") CommandResult.Status status,
    ResultErrorCode errorCode,
    @Valid Screen screen
) {

    public record Screen(
        @NotNull(message = "필수예요.") @Size(max = 2048, message = "2048자까지 보낼 수 있어요.") String url,
        @Size(max = 200, message = "200자까지 보낼 수 있어요.") String title,
        @Size(max = 20000, message = "20000자까지 보낼 수 있어요.") String text,
        @NotNull(message = "필수예요.") Boolean truncated,
        @NotNull(message = "필수예요.") Boolean hasPasswordField,
        List<@Valid @NotNull(message = "필수예요.") Target> submissionTargets, // 없으면 빈 배열로 봄
        List<@Valid @NotNull(message = "필수예요.") Item> items // 없으면 빈 배열로 봄. 그 화면에서는 쓰지 못함
    ) {
    }

    public record Target(
        @NotNull(message = "필수예요.") @Positive(message = "1 이상이어야 해요.") Integer elementNo,
        @NotBlank(message = "필수예요.") @Size(max = 2048, message = "2048자까지 보낼 수 있어요.") String actionUrl,
        @NotBlank(message = "필수예요.") String method,
        @NotBlank(message = "필수예요.") String contextLabel
    ) {
    }

    public record Item(
        @NotNull(message = "필수예요.") @Positive(message = "1 이상이어야 해요.") Integer elementNo,
        @NotNull(message = "필수예요.") CommandResult.ItemKind kind,
        @NotNull(message = "필수예요.") String label
    ) {
    }

    CommandResult toResult() {
        boolean valid = status == CommandResult.Status.DONE
            ? errorCode == null && screen != null
            : errorCode != null && (errorCode != ResultErrorCode.COMMAND_EXPIRED || screen == null);
        if (!valid || (screen != null && SiteOrigin.of(screen.url()) == null)) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        }
        if (screen == null) {
            return new CommandResult(status, errorCode, null, List.of(), List.of());
        }
        List<CommandResult.ScreenTarget> targets = screen.submissionTargets() == null ? List.of()
            : screen.submissionTargets().stream()
                .map(target -> new CommandResult.ScreenTarget(target.elementNo(),
                    new SubmissionTarget(target.actionUrl(), target.method(), target.contextLabel())))
                .toList();
        List<CommandResult.ScreenItem> items = screen.items() == null ? List.of()
            : screen.items().stream()
                .map(item -> new CommandResult.ScreenItem(item.elementNo(), item.kind(), item.label())).toList();
        return new CommandResult(status, errorCode,
            new Page(screen.url(), screen.title(), screen.text(), screen.truncated(), screen.hasPasswordField()),
            targets, items);
    }
}
