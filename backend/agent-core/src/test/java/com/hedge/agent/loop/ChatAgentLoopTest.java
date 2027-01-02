package com.hedge.agent.loop;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.loop.LoopResult.Stopped;
import com.hedge.agent.loop.LoopResult.Stopped.Reason;
import com.hedge.agent.model.FakeChatModel;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ActCall.Input;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.AskCall.Field;
import com.hedge.agent.tool.AskCall.Status;
import com.hedge.agent.tool.Page;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.SearchResults;
import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.UserReply;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

// 화면 글은 앱의 화면 스크립트(HEDGEV2-24)가 만드는 형식. 워커가 하는 일은 history에 결과를 더하는 것으로 대신함
class ChatAgentLoopTest {

    private static final String URL = "https://example.com/apply";
    private static final Page FORM = page("""
        모임 신청
        [1] 이름 입력칸: 비어 있음 (필수)
        [2] 참가 분야 선택: 비어 있음 (고를 수 있는 값: 백엔드 | 모바일) (필수)
        [3] 약관 동의 선택: 선택 안 함 (고를 수 있는 값: 선택함 | 선택 안 함)
        [4] 소식 받기 선택: 선택함 (고를 수 있는 값: 선택함 | 선택 안 함)
        [5] 신청하기 버튼 (제출 대상: 모임 신청)
        [6] 신청 내역 링크""");
    // 입력한 뒤 안내 링크가 생겨 번호가 하나씩 밀린 화면
    private static final Page FILLED = page("""
        모임 신청
        [1] 안내 링크
        [2] 이름 입력칸: 김민수 (필수)
        [3] 참가 분야 선택: 모바일 (고를 수 있는 값: 백엔드 | 모바일) (필수)
        [4] 약관 동의 선택: 선택함 (고를 수 있는 값: 선택함 | 선택 안 함)
        [5] 소식 받기 선택: 선택함 (고를 수 있는 값: 선택함 | 선택 안 함)
        [6] 신청하기 버튼 (제출 대상: 모임 신청)""");
    private static final Page COMPLETED = page("신청이 완료되었습니다\n이름 김민수");

    private final List<ToolStep> history = new ArrayList<>();
    private final List<String> searched = new ArrayList<>();
    private ToolResult searchResult = ToolResult.failure(ToolErrorCode.SEARCH_UNAVAILABLE, null);
    private int modelCalls;

    private final ModelCallCounter counter = (taskId, limit) -> {
        if (modelCalls >= limit) {
            return false;
        }
        modelCalls++;
        return true;
    };

    @Test
    @DisplayName("승인 전에는 화면을 읽고 승인 요청까지만 진행하고, 승인 뒤에 입력, 제출, 확인을 차례로 고름")
    void completesFormAfterApproval() {
        String request = URL + " 신청해 줘. 이름: 김민수, 참가 분야: 모바일";

        assertThat(runFake(request)).isEqualTo(new RunOnPhone(ActCall.open(URL)));

        finish(ActCall.open(URL), FORM);
        AskCall plan = (AskCall) ((AskUser) runFake(request)).call();
        assertThat(plan.type()).isEqualTo(AskCall.Type.PLAN);
        assertThat(plan.fields()).containsExactly(
            new Field("이름", "김민수"), new Field("참가 분야", "모바일"),
            new Field("약관 동의", "선택함"), new Field("소식 받기", "선택함"));
        assertThat(plan.target()).isEqualTo("모임 신청");
        assertThat(plan.submitNo()).isEqualTo(5);

        reply(plan, UserReply.Type.APPROVED, null);
        ActCall input = ActCall.input(
            List.of(new Input(1, "이름"), new Input(2, "참가 분야"), new Input(3, "약관 동의")));
        assertThat(runFake(request)).isEqualTo(new RunOnPhone(input));

        finish(input, FILLED);
        assertThat(runFake(request)).isEqualTo(new RunOnPhone(ActCall.click(6)));

        finish(ActCall.click(6), COMPLETED);
        assertThat(runFake(request)).isEqualTo(new RunOnPhone(new ReadCall(null)));

        finish(new ReadCall(null), COMPLETED);
        AskCall result = ((AskUser) runFake(request)).call();
        assertThat(result.type()).isEqualTo(AskCall.Type.RESULT);
        assertThat(result.status()).isEqualTo(Status.DONE);
        assertThat(modelCalls).isEqualTo(6);
    }

    @Test
    @DisplayName("내용이 다른 페이지도 같은 코드로 승인 요청까지 진행함")
    void proposesForAnyForm() {
        finish(ActCall.open(URL), page("""
            [1] 제목 입력칸: 비어 있음
            [2] 내용 입력칸: 비어 있음
            [3] 등록 버튼 (제출 대상: 자유 게시판)"""));

        AskCall plan = ((AskUser) runFake("글 써 줘. 제목: 안녕하세요, 내용: 반가워요")).call();

        assertThat(plan.fields()).containsExactly(new Field("제목", "안녕하세요"), new Field("내용", "반가워요"));
        assertThat(plan.target()).isEqualTo("자유 게시판");
    }

    @Test
    @DisplayName("제출 직전에 화면이나 값이 달라졌거나 기한이 지났으면 다시 읽고 새로 승인받음")
    void asksAgainWhenScreenChanged() {
        for (ToolErrorCode error : List.of(
            ToolErrorCode.SCREEN_CHANGED, ToolErrorCode.VALUE_MISMATCH, ToolErrorCode.COMMAND_EXPIRED)) {
            history.clear();
            approvedAndFilled();
            fail(ActCall.click(6), error);
            assertThat(runFake("신청해 줘")).isEqualTo(new RunOnPhone(new ReadCall(null)));

            finish(new ReadCall(null), FILLED);
            assertThat(((AskUser) runFake("신청해 줘")).call().type()).isEqualTo(AskCall.Type.PLAN);
        }
    }

    @Test
    @DisplayName("읽기 명령의 기한만 지났으면 승인을 그대로 두고 다시 읽어 이어 감")
    void keepsApprovalWhenReadExpired() {
        approvedAndFilled();
        fail(new ReadCall(null), ToolErrorCode.COMMAND_EXPIRED);
        assertThat(runFake("신청해 줘")).isEqualTo(new RunOnPhone(new ReadCall(null)));
        finish(new ReadCall(null), FILLED);
        assertThat(runFake("신청해 줘")).isEqualTo(new RunOnPhone(ActCall.click(6)));

        // 제출한 뒤 확인하는 읽기
        finish(ActCall.click(6), COMPLETED);
        fail(new ReadCall(null), ToolErrorCode.COMMAND_EXPIRED);
        assertThat(runFake("신청해 줘")).isEqualTo(new RunOnPhone(new ReadCall(null)));
        finish(new ReadCall(null), COMPLETED);
        assertThat(((AskUser) runFake("신청해 줘")).call().status()).isEqualTo(Status.DONE);
    }

    @Test
    @DisplayName("제출이 반영됐는지 모르면 다시 누르지 않고, 읽은 뒤 사용자에게 확인을 부탁함")
    void neverResubmitsUnknownResult() {
        approvedAndFilled();
        fail(ActCall.click(6), ToolErrorCode.RESULT_UNKNOWN);
        assertThat(runFake("신청해 줘")).isEqualTo(new RunOnPhone(new ReadCall(null)));

        finish(new ReadCall(null), FILLED);
        assertThat(((AskUser) runFake("신청해 줘")).call().type()).isEqualTo(AskCall.Type.QUESTION);
    }

    @Test
    @DisplayName("칸의 이름이 겹치거나 없고, 제출 대상이 적혀 있지 않으면 승인을 요청하지 않고 사용자에게 넘김")
    void handsOffUnclearForm() {
        for (String form : List.of(
            "[1] 연락처 입력칸: 비어 있음\n[2] 연락처 입력칸: 비어 있음\n[3] 신청 버튼 (제출 대상: 모임 신청)",
            "[1] 이름 없음 입력칸: 비어 있음\n[2] 신청 버튼 (제출 대상: 모임 신청)",
            "[1] 이름 입력칸: 비어 있음\n[2] 신청 버튼")) {
            history.clear();
            finish(ActCall.open(URL), page(form));

            AskCall handoff = ((AskUser) runFake("신청해 줘")).call();
            assertThat(handoff.type()).isEqualTo(AskCall.Type.HANDOFF);
            assertThat(handoff.handoffReason()).isEqualTo(AskCall.HandoffReason.BLOCKED);
        }
    }

    @Test
    @DisplayName("로그인 화면이면 사용자에게 넘기고, 계속을 누르면 화면을 다시 읽음")
    void handsOffLogin() {
        finish(ActCall.open(URL), new Page(URL, "로그인", "[1] 로그인 버튼 (제출 대상: 로그인)", false, true));
        AskCall handoff = ((AskUser) runFake("신청해 줘")).call();
        assertThat(handoff.handoffReason()).isEqualTo(AskCall.HandoffReason.LOGIN);

        reply(handoff, UserReply.Type.CONTINUED, null);
        assertThat(runFake("신청해 줘")).isEqualTo(new RunOnPhone(new ReadCall(null)));
    }

    @Test
    @DisplayName("모델 호출은 재개해도 이어서 세고 20회에서 멈춤")
    void stopsAtModelCallLimit() {
        modelCalls = 18;
        ScriptedModel model = new ScriptedModel(
            tool("search", "{\"query\":\"모임\"}"), tool("search", "{\"query\":\"모임\"}"), text("쓰이지 않음"));

        assertThat(run(model)).isEqualTo(new Stopped(Reason.MODEL_CALL_LIMIT));
        assertThat(model.prompts).hasSize(2);
    }

    @Test
    @DisplayName("규격에 맞지 않는 도구를 고르면 이유를 알려 주고 다시 고르게 함")
    void letsModelFixInvalidCall() {
        ScriptedModel model = new ScriptedModel(
            tool("act", "{\"type\":\"OPEN\"}"), tool("act", "JSON 아님"), tool("없는 도구", "{}"),
            // 쓰지 않는 항목을 빈 문자열로 채워도 받아들임
            tool("act", "{\"type\":\"CLICK\",\"url\":\"\",\"direction\":\"\",\"elementNo\":3}"));

        assertThat(run(model)).isEqualTo(new RunOnPhone(ActCall.click(3)));
        assertThat(model.lastToolResponse(1)).contains("INVALID_INPUT", "url은 OPEN에만 필요합니다.");
        assertThat(model.lastToolResponse(2)).contains("INVALID_INPUT", "입력이 도구의 형식과 다릅니다.");
        assertThat(model.lastToolResponse(3)).contains("INVALID_INPUT", "없는 도구입니다.");
    }

    @Test
    @DisplayName("공개 페이지는 서버에서 읽고 멈추지 않고 이어서 진행함")
    void readsPublicPageOnServer() {
        ScriptedModel model = new ScriptedModel(tool("read", "{\"url\":\"" + URL + "\"}"), text("찾았어요."));

        assertThat(run(model)).isEqualTo(new Answered("찾았어요."));
        assertThat(model.lastToolResponse(1)).contains("서버에서 읽은 글");
    }

    @Test
    @DisplayName("한 번에 여러 도구를 고르면 첫 번째만 실행함")
    void runsOnlyFirstTool() {
        ScriptedModel model = new ScriptedModel(AssistantMessage.builder().content("").toolCalls(List.of(
            new AssistantMessage.ToolCall("1", "function", "read", "{}"),
            new AssistantMessage.ToolCall("2", "function", "act", "{\"type\":\"CLICK\",\"elementNo\":3}"))).build());

        assertThat(run(model)).isEqualTo(new RunOnPhone(new ReadCall(null)));
    }

    @Test
    @DisplayName("모델이 실패하거나 빈 답을 주면 멈춤")
    void stopsOnModelError() {
        assertThat(run(prompt -> {
            throw new IllegalStateException("연결 실패");
        })).isEqualTo(new Stopped(Reason.MODEL_ERROR));
        assertThat(run(new ScriptedModel(text(" ")))).isEqualTo(new Stopped(Reason.MODEL_ERROR));
    }

    @Test
    @DisplayName("검색 결과의 제목과 주소를 모델에 돌려주고, 모델이 고른 주소를 폰에서 엶")
    void opensAddressFromSearchResults() {
        searchResult = ToolResult.success(new SearchResults(List.of(
            new SearchResults.Item("다른 모임", "https://example.com/other", "요약"),
            new SearchResults.Item("백엔드 모임", URL, "신청 받는 중"))));
        ScriptedModel model = new ScriptedModel(
            tool("search", "{\"query\":\"백엔드 모임\"}"), tool("act", "{\"type\":\"OPEN\",\"url\":\"" + URL + "\"}"));

        assertThat(run(model)).isEqualTo(new RunOnPhone(ActCall.open(URL)));
        assertThat(searched).containsExactly("백엔드 모임");
        assertThat(model.lastToolResponse(1)).contains("백엔드 모임", URL, "신청 받는 중", "https://example.com/other");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "hong@example.com 모임", "010-1234-5678 모임", "01012345678", "+82 10-1234-5678",
        "900101-1234567", "9001011234567", "900101 1234567", "900101 - 1234567",
        "1234 5678 1234 5678 결제", "1234567812345678", "1234.5678.1234.5678", "1234-5678-1234-5678"
    })
    @DisplayName("모델이 검색어에 연락처나 번호를 넣으면 보내지 않고, 빼고 다시 찾게 함")
    void neverSendsPersonalData(String query) {
        searchResult = ToolResult.success(new SearchResults(List.of()));
        ScriptedModel model = new ScriptedModel(
            tool("search", "{\"query\":\"" + query + "\"}"),
            tool("search", "{\"query\":\"2027-01-15 종로구 02-120 책 9788966262281\"}"), text("찾지 못했어요"));

        run(model);

        assertThat(model.lastToolResponse(1)).contains("INVALID_INPUT").doesNotContain(query);
        assertThat(searched).containsExactly("2027-01-15 종로구 02-120 책 9788966262281");
    }

    @Test
    @DisplayName("가짜 모델도 주소가 없으면 검색해서 엶. 첫 문장만 검색어로 보내고, 결과가 없거나 실패하면 글로 알림")
    void fakeModelSearches() {
        String request = "백엔드 모임을 검색해서 신청해 줘. 이름: 김민수";
        assertThat(((Answered) runFake(request)).content()).contains("SEARCH_UNAVAILABLE");

        searchResult = ToolResult.success(new SearchResults(List.of()));
        assertThat(((Answered) runFake(request)).content()).contains("찾은 페이지가 없어요");

        searchResult = ToolResult.success(new SearchResults(List.of(new SearchResults.Item("모임", URL, ""))));
        assertThat(runFake(request)).isEqualTo(new RunOnPhone(ActCall.open(URL)));
        assertThat(searched).hasSize(3).containsOnly("백엔드 모임을 검색해서 신청해 줘");
    }

    @Test
    @DisplayName("방금 허용한 주소는 모델을 부르지 않고 바로 엶")
    void opensAllowedUrlWithoutModel() {
        ScriptedModel model = new ScriptedModel();

        assertThat(loop(model).run(new LoopInput(1L, "부탁해", history, URL))).isEqualTo(new RunOnPhone(ActCall.open(URL)));
        assertThat(model.prompts).isEmpty();
    }

    private void approvedAndFilled() {
        finish(ActCall.open(URL), FORM);
        reply(((AskUser) runFake("신청해 줘. 이름: 김민수, 참가 분야: 모바일")).call(), UserReply.Type.APPROVED, null);
        finish(ActCall.input(List.of(new Input(1, "이름"))), FILLED);
    }

    private LoopResult runFake(String request) {
        return loop(new FakeChatModel()).run(new LoopInput(1L, request, history, null));
    }

    private LoopResult run(ChatModel model) {
        return loop(model).run(new LoopInput(1L, "부탁해", history, null));
    }

    private ChatAgentLoop loop(ChatModel model) {
        return new ChatAgentLoop(model, counter,
            url -> ToolResult.success(new Page(url, "공개 페이지", "서버에서 읽은 글", false, false)),
            query -> {
                searched.add(query);
                return searchResult;
            });
    }

    private void finish(ToolCall call, Page page) {
        history.add(new ToolStep(call, ToolResult.success(page)));
    }

    private void fail(ToolCall call, ToolErrorCode error) {
        history.add(new ToolStep(call, ToolResult.failure(error, null)));
    }

    private void reply(AskCall call, UserReply.Type type, String content) {
        history.add(new ToolStep(call, ToolResult.success(new UserReply(type, content))));
    }

    private static Page page(String text) {
        return new Page(URL, "모임", text, false, false);
    }

    private static AssistantMessage tool(String name, String arguments) {
        return AssistantMessage.builder().content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("1", "function", name, arguments))).build();
    }

    private static AssistantMessage text(String content) {
        return new AssistantMessage(content);
    }

    // 정해 둔 답을 차례로 돌려주고 받은 대화를 기록하는 모델
    private static final class ScriptedModel implements ChatModel {

        private final Deque<AssistantMessage> answers;
        private final List<Prompt> prompts = new ArrayList<>();

        private ScriptedModel(AssistantMessage... answers) {
            this.answers = new ArrayDeque<>(Arrays.asList(answers));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return new ChatResponse(List.of(new Generation(answers.removeFirst())));
        }

        private String lastToolResponse(int promptIndex) {
            return prompts.get(promptIndex).getInstructions().getLast().toString();
        }
    }
}
