package com.hedge.agent.model;

import com.hedge.agent.model.FakeScreen.Input;
import com.hedge.agent.model.FakeScreen.Submit;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.AskCall.Field;
import com.hedge.agent.tool.AskCall.HandoffReason;
import com.hedge.agent.tool.AskCall.Status;
import com.hedge.agent.tool.Page;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolSpecs;
import com.hedge.agent.tool.UserReply;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 비용이 들지 않는 가짜 모델. 도구를 받으면 읽기 → 제안 → 입력 → 제출 → 확인 순서로 고르고, 없으면 마지막 메시지를 되돌려 줌
// 주소 없이 "아까"가 들어간 요청이면 이전 대화에서 사용자가 적었거나 카드에 있는 마지막 주소를 엶
// 특정 페이지의 내용은 모르고 화면 글의 형식만 봄. 값은 요청에 "이름: 김민수"처럼 적힌 것을 쓰고, 없으면 시험용 값을 넣음
public class FakeChatModel implements ChatModel {

    static final String PREFIX = "[가짜 응답] ";

    private static final Pattern URL = Pattern.compile("https?://[^\\s,]+");
    private static final String UNCHECKED = "선택 안 함";

    private final JsonMapper json = JsonMapper.builder().build();

    @Override
    public ChatResponse call(Prompt prompt) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options) || options.getToolCallbacks().isEmpty()) {
            return respond(new AssistantMessage(PREFIX + prompt.getLastUserOrToolResponseMessage().getText()));
        }
        Progress progress = readProgress(prompt.getInstructions());
        String past = prompt.getUserMessages().size() > 1 ? prompt.getUserMessages().getFirst().getText() : "";
        Object next = decide(prompt.getUserMessage().getText(), past, progress);
        if (next instanceof ToolCall call) {
            return respond(AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                    "fake", "function", ToolSpecs.nameOf(call), ToolSpecs.toJson(call))))
                .build());
        }
        return respond(new AssistantMessage(PREFIX + next));
    }

    // 도구 호출이면 ToolCall, 글로 답하면 String
    private Object decide(String request, String past, Progress progress) {
        if (progress.error != null) {
            return switch (progress.error) {
                case ELEMENT_NOT_FOUND, SCREEN_CHANGED, VALUE_MISMATCH, NOT_APPROVED, RESULT_UNKNOWN,
                    COMMAND_EXPIRED -> new ReadCall(null);
                default -> "진행하지 못했어요. (" + progress.error + ")";
            };
        }
        if (progress.reply != null) {
            switch (progress.reply.type()) {
                case CONTINUED -> {
                    return new ReadCall(null);
                }
                case REJECTED -> {
                    return "알겠어요. 진행하지 않을게요.";
                }
                case ANSWERED -> {
                    return openOr(progress.reply.content(), "알겠어요.");
                }
                case APPROVED -> {
                    // 아래에서 입력을 시작
                }
            }
        }
        if (progress.screen == null) {
            AskCall question = AskCall.question("어느 페이지에서 할까요? 주소를 알려 주세요.", List.of());
            return openOr(request, request.contains("아까") ? openLast(past, question) : question);
        }
        if (progress.submitted) {
            return progress.last instanceof ReadCall ? report(progress) : new ReadCall(null);
        }
        return progress.plan == null ? propose(request, progress.screen) : execute(progress.plan, progress.screen);
    }

    private Object openOr(String text, Object otherwise) {
        Matcher url = URL.matcher(text);
        return url.find() ? ActCall.open(url.group()) : otherwise;
    }

    // 비서의 글에 있는 주소는 사이트 허용을 묻는 주소일 수 있어 쓰지 않음
    private Object openLast(String past, Object otherwise) {
        Object last = otherwise;
        if (!past.isEmpty()) {
            for (JsonNode message : json.readTree(past.substring(past.indexOf('[')))) {
                String text = message.path("from").asString().equals("USER") ? message.path("content").asString() : "";
                last = openOr(message.path("card").path("targetUrl").asString(text), last);
            }
        }
        return last;
    }

    private Object propose(String request, FakeScreen screen) {
        if (screen.page().hasPasswordField()) {
            return AskCall.handoff("직접 로그인한 뒤 계속을 눌러 주세요.", HandoffReason.LOGIN);
        }
        if (screen.submit().isEmpty() && screen.inputs().isEmpty()) {
            return "'" + screen.page().title() + "' 페이지를 읽었어요.";
        }
        if (screen.submit().isEmpty() || screen.hasUnclearLabel()) {
            return AskCall.handoff("칸이나 제출 대상을 확실히 알 수 없어요. 직접 작성해 주세요.", HandoffReason.BLOCKED);
        }
        Submit submit = screen.submit().get();
        List<Field> fields = screen.inputs().stream()
            .map(input -> new Field(input.label(), chooseValue(request, input)))
            .toList();
        return AskCall.plan(
            "이렇게 진행할까요?", submit.target(), fields, submit.target(), submit.elementNo(), "요청하신 일이에요.");
    }

    private String chooseValue(String request, Input input) {
        Matcher requested = Pattern.compile(Pattern.quote(input.label()) + "\\s*:\\s*([^,\\n]+)").matcher(request);
        if (input.readOnly()) {
            return input.value();
        }
        if (requested.find()) {
            return requested.group(1).trim();
        }
        if (!input.value().isEmpty() && !input.value().equals(UNCHECKED)) {
            return input.value();
        }
        if (!input.options().isEmpty()) {
            return input.options().getFirst();
        }
        return input.label().contains("메일") ? "test@example.com" : "테스트";
    }

    // 승인한 값과 다른 칸을 모두 채우고, 다 같으면 제출. 번호는 항상 지금 화면에서 다시 찾음
    private Object execute(AskCall plan, FakeScreen screen) {
        List<ActCall.Input> remaining = screen.inputs().stream()
            .filter(input -> plan.fields().stream().anyMatch(
                field -> field.label().equals(input.label()) && !field.value().equals(input.value())))
            .map(input -> new ActCall.Input(input.elementNo(), input.label()))
            .toList();
        if (!remaining.isEmpty()) {
            return ActCall.input(remaining);
        }
        return screen.submit()
            .<Object>map(submit -> ActCall.click(submit.elementNo()))
            .orElse("제출 버튼을 찾지 못했어요.");
    }

    // 제출 버튼이 사라졌으면 완료로 봄. 아니면 단정하지 않고 사용자에게 확인을 부탁함
    private Object report(Progress progress) {
        String title = progress.screen.page().title();
        if (progress.uncertain || progress.screen.submit().isPresent()) {
            return AskCall.question("제출됐는지 확인하지 못했어요. 사이트에서 직접 확인해 주세요.", List.of());
        }
        return AskCall.result("'" + title + "' 화면을 확인했어요.", progress.plan.title() + " 완료", Status.DONE);
    }

    // 대화에 쌓인 도구 호출과 결과를 차례로 보고 지금 어디까지 왔는지 계산
    private Progress readProgress(List<Message> messages) {
        Progress progress = new Progress();
        AssistantMessage.ToolCall chosen = null;
        for (Message message : messages) {
            if (message instanceof AssistantMessage assistant && assistant.hasToolCalls()) {
                chosen = assistant.getToolCalls().getFirst();
            } else if (message instanceof ToolResponseMessage response) {
                JsonNode result = json.readTree(response.getResponses().getFirst().responseData());
                progress.add(ToolSpecs.parse(chosen.name(), chosen.arguments()), result);
            }
        }
        return progress;
    }

    private ChatResponse respond(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }

    private final class Progress {

        private ToolCall last;
        private ToolErrorCode error; // 마지막 도구가 실패한 이유
        private UserReply reply; // 마지막 도구가 ask일 때 사용자의 답
        private FakeScreen screen; // 가장 최근 화면
        private AskCall plan; // 지금 유효한 승인. 화면이나 값이 달라지면 버림
        private boolean submitted;
        private boolean uncertain; // 제출이 반영됐는지 모름

        private void add(ToolCall call, JsonNode result) {
            JsonNode code = result.path("errorCode");
            JsonNode data = result.path("data");
            last = call;
            error = code.isString() ? ToolErrorCode.valueOf(code.asString()) : null;
            reply = call instanceof AskCall && error == null ? json.treeToValue(data, UserReply.class) : null;
            if (data.hasNonNull("text")) {
                screen = FakeScreen.of(json.treeToValue(data, Page.class));
            }
            if (reply != null && reply.type() == UserReply.Type.APPROVED) {
                plan = (AskCall) call;
                submitted = false;
                uncertain = false;
            }
            if (call instanceof ActCall act && act.type() == ActCall.Type.CLICK) {
                submitted = error == null || error == ToolErrorCode.RESULT_UNKNOWN;
            }
            if (error == ToolErrorCode.RESULT_UNKNOWN) {
                submitted = true;
                uncertain = true;
            }
            // 읽기의 기한만 지났으면 승인은 그대로 유효
            boolean writeExpired = error == ToolErrorCode.COMMAND_EXPIRED && call instanceof ActCall act
                && (act.type() == ActCall.Type.INPUT || act.type() == ActCall.Type.CLICK);
            if (error == ToolErrorCode.SCREEN_CHANGED || error == ToolErrorCode.VALUE_MISMATCH
                || error == ToolErrorCode.NOT_APPROVED || writeExpired) {
                plan = null;
            }
        }
    }
}
