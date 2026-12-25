package com.hedge.browser.command;

import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.Page;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.task.ToolHistorySource;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 끝난 명령을 루프의 기록으로 되살림. 명령 한 줄이 도구 호출 하나이고, 끝나지 않았거나 늦게 온 결과만 있으면 넣지 않음
@Component
@RequiredArgsConstructor
class CommandHistory implements ToolHistorySource {

    private final BrowserCommandRepository commandRepository;

    @Override
    public List<CompletedStep> findCompleted(long taskId) {
        List<BrowserCommand> commands = commandRepository.findByTaskIdOrderByCommandNo(taskId);
        List<CompletedStep> steps = new ArrayList<>();
        for (int i = 0; i < commands.size(); i++) {
            BrowserCommand command = commands.get(i);
            BrowserCommand next = i + 1 < commands.size() ? commands.get(i + 1) : null;
            if (command.getCompletedAt() != null
                && (command.getStatus() == CommandStatus.DONE || command.getErrorCode() != null)) {
                steps.add(new CompletedStep(
                    command.getCompletedAt(), new ToolStep(toCall(command), toResult(command, next))));
            }
        }
        return steps;
    }

    private static ToolCall toCall(BrowserCommand command) {
        CommandPayload payload = command.getPayload();
        return switch (command.getType()) {
            case OPEN -> ActCall.open(payload.url());
            case READ -> new ReadCall(null);
            case SCROLL -> ActCall.scroll(payload.direction());
            case CLICK -> ActCall.click(payload.elementNo());
            // 보낸 명령은 첫 칸만 채움. 보내지 않고 거절한 호출은 고른 칸 전부
            case INPUT -> ActCall.input(command.isWrite() ? payload.inputs().subList(0, 1) : payload.inputs());
        };
    }

    private static ToolResult toResult(BrowserCommand command, BrowserCommand next) {
        Page page = command.getResult() == null ? null : command.getResult().result().screen();
        if (page != null && page.text() == null) { // 허용하지 않은 사이트라 글을 지운 화면
            page = null;
        }
        if (command.getStatus() != CommandStatus.DONE) {
            return ToolResult.failure(command.getErrorCode().toToolError(), page);
        }
        if (page == null) {
            // 실행은 했지만 결과를 볼 수 없음. 제출이었으면 반영 여부도 모름
            return ToolResult.failure(command.mayHaveSubmitted()
                ? ToolErrorCode.RESULT_UNKNOWN : ToolErrorCode.SITE_NOT_ALLOWED, null);
        }
        return stoppedBetweenInputs(command, next)
            ? ToolResult.failure(ToolErrorCode.SCREEN_CHANGED, page) : ToolResult.success(page);
    }

    // 채울 칸이 남았는데 다음 칸의 명령을 만들지 못했으면 화면이나 승인이 바뀐 것
    private static boolean stoppedBetweenInputs(BrowserCommand command, BrowserCommand next) {
        return command.hasMoreInputs() && (next == null || !next.continuesInputsOf(command));
    }
}
