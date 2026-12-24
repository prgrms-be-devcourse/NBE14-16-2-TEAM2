package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.agent.tool.ActCall;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Import;

// 계약 02의 화면 항목, 입력할 칸의 이름, 만료된 명령
@Import(TestPorts.class)
class ScreenCheckTest extends BrowserCommandTestSupport {

    // 3번이 폼의 버튼이 아니라 링크인 화면
    private static final String LINK_SCREEN = change(
        fixtureResult(502).replaceAll("\"submissionTargets\":\\[.*?]", "\"submissionTargets\":[]"),
        "\"kind\":\"버튼\"", "\"kind\":\"링크\"");

    // ───── 링크 ─────

    @Test
    @DisplayName("최근 화면에서 링크로 확인한 항목은 승인 없이 누름")
    void deliversLink() throws Exception {
        CommandPayload link = CommandPayload.link(SITE, insertScreen(1, LINK_SCREEN), 3);
        transactionTemplate.executeWithoutResult(tx -> service.issue(TASK, null, CommandType.CLICK, link));

        claim(DEVICE).andExpect(status().isOk()).andExpect(jsonPath("$.type").value("CLICK"))
            .andExpect(jsonPath("$.isWrite").value(false)).andExpect(jsonPath("$.planVersion").isEmpty())
            .andExpect(jsonPath("$.label").isEmpty()).andExpect(jsonPath("$.expectedTarget").isEmpty());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "\"kind\":\"링크\" | \"kind\":\"버튼\"",
        "\"items\":[ | \"items\":[{\"elementNo\":3,\"kind\":\"버튼\",\"label\":\"삭제\"},", // 번호가 겹침
        "\"items\":[ | \"unknown\":[", // 항목을 보내지 않는 앱. 화면 글만 보고 링크로 추정하지 않음
        "\"submissionTargets\":[ | \"submissionTargets\":[{\"elementNo\":3,\"actionUrl\":\"https://example.com/a\",\"method\":\"GET\",\"contextLabel\":\"모임\"}"
    })
    @DisplayName("링크인지 분명하지 않으면 승인 없는 클릭을 저장도 전달도 하지 않음")
    void rejectsAmbiguousLink(String from, String to) throws Exception {
        assertClickRejected(CommandPayload.link(SITE, insertScreen(1, change(LINK_SCREEN, from, to)), 3));
    }

    @Test
    @DisplayName("지난 화면에서 고른 링크는 누르지 않음")
    void rejectsLinkOnOldScreen() throws Exception {
        long old = insertScreen(1, LINK_SCREEN);
        insertScreen(2, LINK_SCREEN);
        assertClickRejected(CommandPayload.link(SITE, old, 3));
    }

    private void assertClickRejected(CommandPayload link) throws Exception {
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(
            tx -> service.issue(TASK, null, CommandType.CLICK, link))).isInstanceOf(IllegalStateException.class);
        insertCommand(TASK, null, 9, CommandType.CLICK, link);
        claim(DEVICE).andExpect(status().isNoContent());
    }

    // ───── 승인한 화면과 비교 ─────

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "\"items\":[ | \"unknown\":[",
        "\"label\":\"이름\" | \"label\":\"이메일\"",
        "\"label\":\"참석 날짜\" | \"label\":\"이름\"",
        "\"kind\":\"입력칸\" | \"kind\":\"선택\"",
        "\"items\":[ | \"items\":[{\"elementNo\":9,\"kind\":\"입력칸\",\"label\":\"이메일\"},",
        "\"label\":\"신청하기\" | \"label\":\"신청 취소\"",
        "\"contextLabel\":\"백엔드 모임 신청\" | \"contextLabel\":\"다른 모임\"",
        "\"method\":\"POST\" | \"method\":\"GET\"",
        "\"submissionTargets\":[ | \"unknown\":[",
        "apply\",\"title\" | apply?step=2\",\"title\"",
        "\"truncated\":false | \"truncated\":true",
        "\"hasPasswordField\":false | \"hasPasswordField\":true"
    })
    @DisplayName("승인한 뒤 주소, 칸, 제출 버튼, 제출 대상이 달라졌으면 입력도 제출도 전달하지 않음")
    void rejectsChangedScreen(String from, String to) throws Exception {
        insertFormScreen(1);
        long latest = insertScreen(2, change(fixtureResult(502), from, to));
        approve();
        for (CommandType type : List.of(CommandType.INPUT, CommandType.CLICK)) {
            long id = insertCommand(TASK, PLAN, 3, type, type == CommandType.INPUT
                ? nameInput(1, latest) : submit(latest, TARGET, "이름", "참석 날짜"));
            claim(DEVICE).andExpect(status().isNoContent());
            jdbcTemplate.update("DELETE FROM browser_commands WHERE id = ?", id);
        }
    }

    @Test
    @DisplayName("칸에 든 값과 번호만 바뀌었으면 새 번호로만 전달")
    void acceptsMovedNumbers() throws Exception {
        insertFormScreen(1);
        long latest = insertScreen(2, moved(fixtureResult(503)));
        approve();
        long stale = insertCommand(TASK, PLAN, 3, CommandType.INPUT, nameInput(1, latest)); // 지금 1번은 링크
        claim(DEVICE).andExpect(status().isNoContent());
        jdbcTemplate.update("DELETE FROM browser_commands WHERE id = ?", stale);

        insertCommand(TASK, PLAN, 3, CommandType.INPUT,
            CommandPayload.input(SITE, 1, latest, List.of(new ActCall.Input(2, "이름"))));
        claim(DEVICE).andExpect(jsonPath("$.elementNo").value(2)).andExpect(jsonPath("$.label").value("이름"));
    }

    @Test
    @DisplayName("제출은 한 번만. 제출한 뒤 같은 폼이 다시 보여도 같은 승인으로 제출하지 않음")
    void submitsOnce() throws Exception {
        long screen = insertFormScreen(1);
        approve();
        long first = insertCommand(TASK, PLAN, 2, CommandType.CLICK, submit(screen, TARGET, "이름", "참석 날짜"));
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(first));
        sendResult(first, fixtureResult(504)).andExpect(status().isNoContent());

        insertCommand(TASK, PLAN, 3, CommandType.CLICK, submit(first, TARGET, "이름", "참석 날짜"));
        claim(DEVICE).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("읽기가 SCREEN_CHANGED로 실패한 것은 승인을 쓴 것이 아니므로 승인한 쓰기는 그대로 전달")
    void keepsApprovalAfterFailedRead() throws Exception {
        long screen = insertFormScreen(1);
        approve();
        long read = insertRead(TASK, 2);
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(read));
        sendResult(read, negativeResult("screenChanged")).andExpect(status().isNoContent());

        long input = insertCommand(TASK, PLAN, 3, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(status().isOk()).andExpect(jsonPath("$.commandId").value(input));
    }

    // ───── 여러 칸 입력 ─────

    @Test
    @DisplayName("한 칸의 결과를 받은 뒤 새 화면에서 번호를 다시 찾아 다음 칸을 전달하고, 다 채우면 작업을 이어서 진행")
    void fillsFieldsOneByOne() throws Exception {
        long first = claimBatch();
        assertThat(countCommands()).isEqualTo(2);
        String result = moved(fixtureResult(503));
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) { // 재전송이 겹쳐도 다음 칸은 하나
            Callable<Integer> send = () -> sendResult(first, result).andReturn().getResponse().getStatus();
            for (Future<Integer> sent : executor.invokeAll(Collections.nCopies(8, send))) {
                assertThat(sent.get()).isEqualTo(204);
            }
        }
        assertThat(countCommands()).isEqualTo(3);
        assertThat(queuedJobs()).isEqualTo(1); // 화면 읽기

        String next = claim(DEVICE).andExpect(jsonPath("$.elementNo").value(3))
            .andExpect(jsonPath("$.label").value("참석 날짜")).andExpect(jsonPath("$.value").value("1월 10일"))
            .andExpect(jsonPath("$.screenCommandId").value(first)).andExpect(jsonPath("$.commandNo").value(3))
            .andReturn().getResponse().getContentAsString();
        sendResult(JSON.readTree(next).get("commandId").asLong(), moved(fixtureResult(504)));
        assertThat(countCommands()).isEqualTo(3);
        assertThat(queuedJobs()).isEqualTo(2);
        assertThat(jdbcTemplate.queryForList("SELECT CAST(payload AS CHAR) FROM browser_commands", String.class))
            .noneMatch(payload -> payload.contains("김민수") || payload.contains("1월 10일"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CHANGED", "unknown", "valueMismatch", "screenChanged", "commandExpired", "SUPERSEDED", "LATE"})
    @DisplayName("한 칸이 실패하거나 화면, 승인이 바뀌면 다음 칸을 채우지 않음")
    void stopsBatch(String cause) throws Exception {
        long first = claimBatch();
        if (cause.equals("SUPERSEDED")) {
            jdbcTemplate.update("UPDATE planned_actions SET status = 'SUPERSEDED'");
        }
        if (cause.equals("LATE")) {
            expire(first);
        }
        String result = switch (cause) {
            case "CHANGED" -> change(fixtureResult(503), "\"label\":\"참석 날짜\"", "\"label\":\"생년월일\"");
            case "SUPERSEDED", "LATE" -> fixtureResult(503);
            default -> negativeResult(cause);
        };
        sendResult(first, result).andExpect(status().isNoContent());
        assertThat(countCommands()).isEqualTo(2);
        assertThat(queuedJobs()).isEqualTo(cause.equals("LATE") ? 1 : 2);
    }

    @Test
    @DisplayName("여러 칸을 채우다 화면이 바뀌어 멈췄으면, 화면이 돌아와도 같은 승인으로 쓰지 않음")
    void discardsApprovalWhenBatchStops() throws Exception {
        long first = claimBatch();
        sendResult(first, change(fixtureResult(503), "\"label\":\"참석 날짜\"", "\"label\":\"생년월일\""))
            .andExpect(status().isNoContent());
        long restored = insertScreen(3, fixtureResult(503));

        for (CommandType type : List.of(CommandType.INPUT, CommandType.CLICK)) {
            CommandPayload payload = type == CommandType.INPUT
                ? nameInput(1, restored) : submit(restored, TARGET, "이름", "참석 날짜");
            assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(
                tx -> service.issue(TASK, PLAN, type, payload))).isInstanceOf(IllegalStateException.class);
            long id = insertCommand(TASK, PLAN, 4, type, payload);
            claim(DEVICE).andExpect(status().isNoContent());
            jdbcTemplate.update("DELETE FROM browser_commands WHERE id = ?", id);
        }
    }

    @Test
    @DisplayName("여러 칸을 끝까지 채웠으면 같은 승인으로 제출함")
    void keepsApprovalAfterWholeBatch() throws Exception {
        String form = change(fixtureResult(502),
            "\"items\":[", "\"items\":[{\"elementNo\":4,\"kind\":\"입력칸\",\"label\":\"이메일\"},");
        long screen = insertScreen(1, form);
        approve();
        jdbcTemplate.update("""
            UPDATE planned_actions
            SET input_values = JSON_ARRAY_APPEND(input_values, '$', JSON_OBJECT('label', '이메일', 'value', 'a@example.com'))
            """);
        long last = transactionTemplate.execute(tx -> service.issue(TASK, PLAN, CommandType.INPUT, CommandPayload.input(
            SITE, 1, screen, List.of(new ActCall.Input(1, "이름"), new ActCall.Input(2, "참석 날짜"),
                new ActCall.Input(4, "이메일")))));
        for (String label : List.of("이름", "참석 날짜", "이메일")) {
            String next = claim(DEVICE).andExpect(jsonPath("$.label").value(label))
                .andReturn().getResponse().getContentAsString();
            last = JSON.readTree(next).get("commandId").asLong();
            sendResult(last, form).andExpect(status().isNoContent());
        }

        CommandPayload submit = CommandPayload.submit(SITE, 1, last, 3, List.of(new ActCall.Input(1, "이름"),
            new ActCall.Input(2, "참석 날짜"), new ActCall.Input(4, "이메일")), TARGET);
        long click = transactionTemplate.execute(tx -> service.issue(TASK, PLAN, CommandType.CLICK, submit));
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(click));
    }

    @Test
    @DisplayName("취소가 먼저 시작됐으면 결과는 기다렸다가 저장만 하고 다음 칸을 채우지 않음")
    void stopsBatchOnCancel() throws Exception {
        long first = claimBatch();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> sent = transactionTemplate.execute(tx -> {
                jdbcTemplate.update("UPDATE tasks SET status = 'CANCELED'");
                Future<Integer> future = executor.submit(
                    () -> sendResult(first, fixtureResult(503)).andReturn().getResponse().getStatus());
                assertThatThrownBy(() -> future.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assertThat(sent.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        }
        assertThat(countCommands()).isEqualTo(2);
        assertThat(queuedJobs()).isEqualTo(1);
        assertThat(storedResult(first)).doesNotContain("김민수", "신청하기", "/meetup");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM tasks", String.class)).isEqualTo("CANCELED");
        claim(DEVICE).andExpect(status().isNoContent());
    }

    // 두 칸을 한 번에 고른 뒤 첫 칸을 가져감
    private long claimBatch() throws Exception {
        long screen = insertFormScreen(1);
        approve();
        long first = transactionTemplate.execute(tx -> service.issue(TASK, PLAN, CommandType.INPUT, CommandPayload.input(
            SITE, 1, screen, List.of(new ActCall.Input(1, "이름"), new ActCall.Input(2, "참석 날짜")))));
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(first)).andExpect(jsonPath("$.label").value("이름"));
        return first;
    }

    // ───── 만료된 명령 ─────

    @Test
    @DisplayName("앱이 기한이 지나 실행하지 않았다고 알리면 실패로 끝내고, 다시 전달하거나 같은 승인으로 쓰지 않음")
    void finishesExpiredCommand() throws Exception {
        long screen = insertFormScreen(1);
        approve();
        long id = insertCommand(TASK, PLAN, 2, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(id));

        sendResult(id, negativeResult("commandExpired")).andExpect(status().isNoContent());
        sendResult(id, negativeResult("commandExpired")).andExpect(status().isNoContent());
        sendResult(id, negativeResult("unknown")).andExpect(status().isConflict());
        assertThat(jdbcTemplate.queryForObject("SELECT CONCAT(status, ' ', error_code) FROM browser_commands WHERE id = ?",
            String.class, id)).isEqualTo("FAILED COMMAND_EXPIRED");
        assertThat(queuedJobs()).isEqualTo(2);

        claim(DEVICE).andExpect(status().isNoContent());
        insertCommand(TASK, PLAN, 3, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("서버에서도 만료된 뒤 온 COMMAND_EXPIRED는 확인용으로만 저장")
    void keepsLateExpiredResult() throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE).andExpect(status().isOk());
        expire(id);
        sendResult(id, negativeResult("commandExpired")).andExpect(status().isNoContent());

        assertThat(commandStatus(id)).isEqualTo("SENT");
        assertThat(storedResult(id)).contains("COMMAND_EXPIRED");
        assertThat(queuedJobs()).isZero();
        claim(DEVICE).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("전달하지 못하고 만료된 쓰기가 있으면 같은 승인으로 쓰지 않음")
    void requiresNewApprovalAfterExpiry() throws Exception {
        long screen = insertFormScreen(1);
        approve();
        expire(insertCommand(TASK, PLAN, 2, CommandType.INPUT, nameInput(1, screen)));
        insertCommand(TASK, PLAN, 3, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(status().isNoContent());
    }

    private void approve() {
        insertPlan(PLAN, 1, "APPROVED");
        setTask("EXECUTING", false);
    }

    private long countCommands() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM browser_commands", Long.class);
    }

    private static String change(String json, String from, String to) {
        assertThat(json).contains(from);
        return json.replace(from, to);
    }

    // 맨 앞에 링크가 생겨 번호가 하나씩 밀린 화면
    private static String moved(String json) {
        return change(Pattern.compile("\"elementNo\":(\\d)").matcher(json)
                .replaceAll(match -> "\"elementNo\":" + (Integer.parseInt(match.group(1)) + 1)),
            "\"items\":[", "\"items\":[{\"elementNo\":1,\"kind\":\"링크\",\"label\":\"처음으로\"},");
    }
}
