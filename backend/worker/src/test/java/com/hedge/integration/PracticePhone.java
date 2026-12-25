package com.hedge.integration;

import com.hedge.agent.tool.Page;
import com.hedge.browser.command.BrowserCommandService;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.ClaimedCommand.ExpectedValue;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.CommandResult.ItemKind;
import com.hedge.browser.command.CommandResult.ScreenItem;
import com.hedge.browser.command.CommandResult.ScreenTarget;
import com.hedge.browser.command.CommandResult.Status;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.browser.command.SubmissionTarget;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// 신청서 한 장만 있는 사이트를 연 폰. 실제 앱(D)과 화면 스크립트(C)를 대신해 계약 02의 확인만 그대로 함
class PracticePhone {

    static final String SITE = "https://example.com";
    static final String FORM = SITE + "/meetup/apply";
    static final String NOTICE = SITE + "/notice";
    // practice/server.mjs가 신청을 저장한 뒤 보여 주는 주소와 제목
    static final String RESULT = SITE + "/meetup/applications/1";
    static final String RESULT_TITLE = "신청이 완료되었습니다";
    private static final String TARGET = "백엔드 모임 신청";

    private final BrowserCommandService commandService;
    final long userId;
    final long deviceId;

    final Map<String, String> values = new LinkedHashMap<>(Map.of("이름", ""));
    final List<Map<String, String>> submitted = new ArrayList<>(); // 사이트에 실제로 제출된 값
    final Map<ClaimedCommand, CommandResult> sent = new LinkedHashMap<>(); // 서버가 받은 결과
    String url;
    private Long screenCommandId; // 마지막으로 읽은 화면. 항목 번호는 이 화면에서만 유효
    String method = "POST"; // GET이면 값이 붙은 주소를 여는 것만으로 제출됨
    boolean showsSubmittedValues = true;
    Page resultPage = new Page(RESULT, RESULT_TITLE, null, false, false); // 제출하면 열리는 화면. 글이 null이면 제출한 값
    private boolean onResultPage;
    String fieldLabel = "이름";
    String submitLabel = "신청하기";
    boolean hasDraftButton; // 제출 대상은 같고 이름만 다른 버튼. 번호는 2이고 제출 버튼은 3이 됨

    PracticePhone(BrowserCommandService commandService, long userId, long deviceId) {
        this.commandService = commandService;
        this.userId = userId;
        this.deviceId = deviceId;
    }

    Optional<ClaimedCommand> claim() {
        return commandService.claim(userId, deviceId);
    }

    void send(ClaimedCommand command, CommandResult result) {
        commandService.saveResult(userId, deviceId, command.commandId(), result);
        sent.put(command, result);
    }

    // 명령 하나를 받아 실행하고 결과를 보냄. 받을 명령이 없으면 false
    boolean step() {
        Optional<ClaimedCommand> command = claim();
        command.ifPresent(found -> send(found, execute(found)));
        return command.isPresent();
    }

    CommandResult execute(ClaimedCommand command) {
        switch (command.type()) {
            case OPEN -> open(command.url());
            case READ, SCROLL -> {
            }
            case INPUT -> {
                if (!command.screenCommandId().equals(screenCommandId) || !values.containsKey(command.label())) {
                    return failed(ResultErrorCode.SCREEN_CHANGED);
                }
                if (command.elementNo() != 1) {
                    return failed(ResultErrorCode.ELEMENT_NOT_FOUND);
                }
                values.put(command.label(), command.value());
            }
            case CLICK -> {
                if (!command.screenCommandId().equals(screenCommandId)
                    || !new SubmissionTarget(FORM, method, TARGET).equals(command.expectedTarget())) {
                    return failed(ResultErrorCode.SCREEN_CHANGED);
                }
                for (ExpectedValue expected : command.expectedValues()) {
                    if (!expected.value().equals(values.get(expected.label()))) {
                        return failed(ResultErrorCode.VALUE_MISMATCH);
                    }
                }
                submitted.add(Map.copyOf(values));
                showResult(resultPage);
            }
        }
        screenCommandId = command.commandId();
        return new CommandResult(Status.DONE, null, page(), targets(), items());
    }

    static CommandResult failed(ResultErrorCode errorCode) {
        return new CommandResult(Status.FAILED, errorCode, null, List.of(), List.of());
    }

    // 제출한 뒤의 화면. 폼과 같은 주소여도 누를 수 있는 것은 링크뿐임
    void showResult(Page page) {
        resultPage = page;
        url = page.url();
        onResultPage = true;
    }

    private void open(String opened) {
        url = opened;
        onResultPage = false;
        if (method.equals("GET") && opened.startsWith(FORM + "?")) {
            submitted.add(Map.of("이름", opened.substring(opened.indexOf('=') + 1)));
        }
    }

    private Page page() {
        if (url.equals(NOTICE)) {
            return new Page(url, "공지", "이번 달 공지\n[1] 신청 내역 보기 링크", false, false);
        }
        if (!onForm()) {
            String text = resultPage.text() != null ? resultPage.text()
                : showsSubmittedValues && !submitted.isEmpty()
                    ? "신청 내역: " + submitted.getLast().get("이름") : "잠시 후 다시 확인해 주세요.";
            return new Page(
                url, resultPage.title(), text + "\n[1] 신청 내역 보기 링크", resultPage.truncated(), false);
        }
        String name = values.get("이름").isEmpty() ? "비어 있음" : values.get("이름");
        return new Page(url, TARGET,
            "[1] " + fieldLabel + " 입력칸: " + name + " (필수)"
                + (hasDraftButton ? "\n[2] 임시 저장 버튼 (제출 대상: " + TARGET + ")" : "")
                + "\n[" + submitNo() + "] " + submitLabel + " 버튼 (제출 대상: " + TARGET + ")", false, false);
    }

    private boolean onForm() {
        return FORM.equals(url) && !(onResultPage && FORM.equals(resultPage.url()));
    }

    private int submitNo() {
        return hasDraftButton ? 3 : 2;
    }

    private List<ScreenTarget> targets() {
        if (!onForm()) {
            return List.of();
        }
        SubmissionTarget target = new SubmissionTarget(FORM, method, TARGET);
        return hasDraftButton
            ? List.of(new ScreenTarget(2, target), new ScreenTarget(3, target)) : List.of(new ScreenTarget(2, target));
    }

    private List<ScreenItem> items() {
        if (!onForm()) {
            return List.of(new ScreenItem(1, ItemKind.LINK, "신청 내역 보기"));
        }
        ScreenItem field = new ScreenItem(1, ItemKind.TEXT, fieldLabel);
        ScreenItem submit = new ScreenItem(submitNo(), ItemKind.BUTTON, submitLabel);
        return hasDraftButton
            ? List.of(field, new ScreenItem(2, ItemKind.BUTTON, "임시 저장"), submit) : List.of(field, submit);
    }
}
