package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.agent.tool.ActCall;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Import(TestPorts.class)
class BrowserCommandApiTest extends BrowserCommandTestSupport {

    @AfterEach
    void restoreQueue() {
        TestPorts.QUEUE_FAILS.set(false);
    }

    // ───── 공통 계약 ─────

    @Test
    @DisplayName("공통 fixture의 명령 6개를 차례로 저장, 전달하고 결과를 받음")
    void followsContractFixtures() throws Exception {
        jdbcTemplate.execute("ALTER TABLE browser_commands AUTO_INCREMENT = 501");
        insertPlan(PLAN, 1, "APPROVED");

        for (JsonNode expected : FIXTURES.get("commands")) {
            long id = expected.get("commandId").asLong();
            String taskStatus = expected.get("isWrite").asBoolean() ? "EXECUTING" : "PLANNING";
            setTask(taskStatus, false);
            if (id != 504) { // 두 번째 칸은 첫 칸의 결과를 받은 서버가 발행함
                issue(expected);
            }

            String body = claim(DEVICE).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            ObjectNode actual = (ObjectNode) JSON.readTree(body);
            assertThat(actual.get("expiresAt").asString()).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\+09:00");
            actual.set("expiresAt", expected.get("expiresAt"));
            assertThat((Object) actual).isEqualTo(expected);

            sendResult(id, fixtureResult((int) id)).andExpect(status().isNoContent()).andExpect(content().string(""));
            assertThat(commandStatus(id)).isEqualTo("DONE");
            assertThat(jdbcTemplate.queryForObject("SELECT status FROM tasks", String.class))
                .isEqualTo(taskStatus); // 제출이 DONE이어도 작업을 완료로 바꾸지 않음
        }
        assertThat(queuedJobs()).isEqualTo(5); // 첫 칸의 결과 뒤에는 루프를 다시 실행하지 않음
        assertThat(jdbcTemplate.queryForList("SELECT CAST(payload AS CHAR) FROM browser_commands", String.class))
            .noneMatch(payload -> payload.contains("김민수")); // 승인한 값은 명령에 저장하지 않음
    }

    private void issue(JsonNode command) {
        CommandType type = CommandType.valueOf(command.get("type").asString());
        boolean write = command.get("isWrite").asBoolean();
        CommandPayload payload = switch (type) {
            case OPEN -> CommandPayload.open(SITE, command.get("url").asString());
            case READ -> CommandPayload.read(SITE);
            case SCROLL -> CommandPayload.scroll(SITE, ActCall.Direction.DOWN);
            case INPUT -> CommandPayload.input(SITE, 1, command.get("screenCommandId").asLong(),
                List.of(new ActCall.Input(1, "이름"), new ActCall.Input(2, "참석 날짜")));
            case CLICK -> submit(command.get("screenCommandId").asLong(), TARGET, "이름", "참석 날짜");
        };
        transactionTemplate.executeWithoutResult(tx -> service.issue(TASK, write ? PLAN : null, type, payload));
    }

    @Test
    @DisplayName("승인되지 않은 쓰기는 저장부터 거절하고, 트랜잭션 없이는 저장할 수 없음")
    void refusesToIssue() throws Exception {
        long screen = insertFormScreen(1);
        insertPlan(PLAN, 1, "PENDING");
        setTask("EXECUTING", false);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(
            tx -> service.issue(TASK, PLAN, CommandType.INPUT, nameInput(1, screen))))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.issue(TASK, null, CommandType.READ, CommandPayload.read(SITE)))
            .hasMessageContaining("mandatory");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM browser_commands", Long.class)).isEqualTo(1);
    }

    // ───── 가져오기 ─────

    @Test
    @DisplayName("명령이 없으면 204. 결과를 보내기 전에는 같은 명령만 다시 전달")
    void redeliversSameCommand() throws Exception {
        claim(DEVICE).andExpect(status().isNoContent()).andExpect(content().string(""));

        long first = insertRead(TASK, 1);
        long second = insertRead(TASK, 2);
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(first));
        Timestamp sentAt = sentAt(first);
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(first));
        assertThat(sentAt(first)).isEqualTo(sentAt);

        sendResult(first, fixtureResult(502)).andExpect(status().isNoContent());
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(second));
    }

    @Test
    @DisplayName("동시에 여러 번 가져가도 작업이 달라도 한 명령만 전달")
    void deliversOneCommandConcurrently() throws Exception {
        insertTask(36, "PLANNING");
        long first = insertRead(TASK, 1);
        long other = insertRead(36, 1);

        List<MockHttpServletResponse> responses = runConcurrently(() -> claim(DEVICE).andReturn().getResponse());

        for (MockHttpServletResponse response : responses) {
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(JSON.readTree(response.getContentAsString()).get("commandId").asLong()).isEqualTo(first);
        }
        assertThat(commandStatus(other)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("만료된 명령은 전달하지 않고, 가져간 명령이 만료되면 다음 명령을 전달")
    void skipsExpiredCommand() throws Exception {
        long first = insertRead(TASK, 1);
        claim(DEVICE).andExpect(status().isOk());
        expire(first);
        claim(DEVICE).andExpect(status().isNoContent());

        long second = insertRead(TASK, 2);
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(second));
    }

    @Test
    @DisplayName("다른 폰에는 전달하지 않고, 등록하지 않았거나 남의 기기면 400")
    void checksDevice() throws Exception {
        long id = insertRead(TASK, 1);

        claim(12).andExpect(status().isNoContent());
        claim(21).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"));
        claimAs(2, DEVICE).andExpect(status().isBadRequest());
        claimAs(2, 21).andExpect(status().isNoContent());
        mockMvc.perform(post("/api/browser-commands/claim").with(authentication(user(USER))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        mockMvc.perform(post("/api/browser-commands/claim").header("Device-Id", DEVICE))
            .andExpect(status().isUnauthorized());
        assertThat(commandStatus(id)).isEqualTo("PENDING");
    }

    @ParameterizedTest
    @CsvSource({
        "PLANNING,false,200", "APPROVED,false,200", "EXECUTING,false,200", "CANCELED,true,200", "PLANNING,true,200",
        "RECEIVED,false,204", "AWAITING_INPUT,false,204", "AWAITING_APPROVAL,false,204", "AWAITING_APP,true,204",
        "CANCELED,false,204", "COMPLETED,false,204", "REJECTED,false,204", "FAILED,false,204", "EXPIRED,true,204"
    })
    @DisplayName("진행 중이거나 반영 여부를 확인하는 작업의 읽기만 전달")
    void checksTaskStatus(String taskStatus, boolean reconciliationRequired, int expected) throws Exception {
        insertRead(TASK, 1);
        setTask(taskStatus, reconciliationRequired);
        claim(DEVICE).andExpect(status().is(expected));
    }

    @Test
    @DisplayName("권한이 없는 사이트의 명령은 전달하지 않고, 가져간 뒤 철회돼도 다시 전달하지 않음")
    void checksSitePermission() throws Exception {
        insertRead(TASK, 1);
        claim(DEVICE).andExpect(status().isOk());
        jdbcTemplate.update("UPDATE site_permissions SET status = 'REVOKED'");
        claim(DEVICE).andExpect(status().isNoContent());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "UPDATE site_permissions SET status = 'REVOKED'", "UPDATE tasks SET status = 'CANCELED'"
    })
    @DisplayName("권한 철회나 취소가 먼저 시작됐으면 끝날 때까지 기다렸다가 전달하지 않음")
    void waitsForRevocation(String change) throws Exception {
        long id = insertRead(TASK, 1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> claimed = transactionTemplate.execute(tx -> {
                jdbcTemplate.update(change);
                Future<Integer> future = executor.submit(() -> claim(DEVICE).andReturn().getResponse().getStatus());
                assertThatThrownBy(() -> future.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assertThat(claimed.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        }
        assertThat(commandStatus(id)).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("전달이 먼저 시작됐으면 권한 철회가 기다리고, 철회된 뒤에는 다시 전달하지 않음")
    void blocksRevocationWhileDelivering() throws Exception {
        long id = insertRead(TASK, 1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Integer> revoked = transactionTemplate.execute(tx -> {
                assertThat(service.claim(USER, DEVICE)).isPresent();
                Future<Integer> future = executor.submit(
                    () -> jdbcTemplate.update("UPDATE site_permissions SET status = 'REVOKED'"));
                assertThatThrownBy(() -> future.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                return future;
            });
            assertThat(revoked.get(10, TimeUnit.SECONDS)).isEqualTo(1);
        }
        assertThat(commandStatus(id)).isEqualTo("SENT");
        claim(DEVICE).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("작업이 여러 개면 명령 순서와 상관없이 작업 ID 순서로 잠가 권한 철회, 취소와 교착이 없음")
    void locksTasksInIdOrder() throws Exception {
        insertTask(36, "PLANNING");
        long first = insertRead(36, 1);
        insertRead(TASK, 1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<String> claimed = transactionTemplate.execute(tx -> {
                jdbcTemplate.queryForList("SELECT id FROM tasks WHERE id = 35 FOR UPDATE");
                Future<String> future = executor.submit(
                    () -> claim(DEVICE).andReturn().getResponse().getContentAsString());
                assertThatThrownBy(() -> future.get(700, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                // 전달하는 쪽이 36번을 먼저 잠갔다면 바로 실패함
                jdbcTemplate.queryForList("SELECT id FROM tasks WHERE id = 36 FOR UPDATE NOWAIT");
                return future;
            });
            assertThat(JSON.readTree(claimed.get(10, TimeUnit.SECONDS)).get("commandId").asLong()).isEqualTo(first);
        }
    }

    // ───── 쓰기 승인 ─────

    @ParameterizedTest
    @CsvSource({"PENDING", "SUPERSEDED", "CANCELED", "DONE", "FAILED"})
    @DisplayName("승인 상태가 아닌 제안의 쓰기는 전달하지 않고 취소")
    void rejectsUnapprovedWrite(String planStatus) throws Exception {
        long screen = insertFormScreen(1);
        setTask("EXECUTING", false);
        insertPlan(PLAN, 1, planStatus);
        long id = insertCommand(TASK, PLAN, 2, CommandType.INPUT, nameInput(1, screen));

        claim(DEVICE).andExpect(status().isNoContent());
        assertThat(commandStatus(id)).isEqualTo("CANCELED");
        assertThat(sentAt(id)).isNull();
        assertThat(queuedJobs()).isEqualTo(2); // 화면 읽기와 취소. 작업이 멈춰 있지 않게 이어서 진행
    }

    @Test
    @DisplayName("더 새로운 제안이 있거나 planVersion이 다르면 이전 승인으로 쓰지 않음")
    void rejectsStalePlan() throws Exception {
        long screen = insertFormScreen(1);
        setTask("EXECUTING", false);
        insertPlan(PLAN, 1, "APPROVED");
        long wrongVersion = insertCommand(TASK, PLAN, 2, CommandType.INPUT, nameInput(2, screen));
        claim(DEVICE).andExpect(status().isNoContent());
        assertThat(commandStatus(wrongVersion)).isEqualTo("CANCELED");

        insertPlan(72, 2, "PENDING");
        long stale = insertCommand(TASK, PLAN, 3, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(status().isNoContent());
        assertThat(commandStatus(stale)).isEqualTo("CANCELED");
    }

    @Test
    @DisplayName("반영 여부를 확인하는 동안에는 승인된 쓰기도 전달하지 않음")
    void holdsWriteDuringReconciliation() throws Exception {
        long screen = insertFormScreen(1);
        insertPlan(PLAN, 1, "APPROVED");
        insertCommand(TASK, PLAN, 2, CommandType.INPUT, nameInput(1, screen));
        for (String taskStatus : List.of("EXECUTING", "CANCELED")) {
            setTask(taskStatus, true);
            claim(DEVICE).andExpect(status().isNoContent());
        }
    }

    @Test
    @DisplayName("최근 화면이 아니거나, 승인한 항목과 대상이 다른 쓰기는 전달하지 않음")
    void checksScreenAndTarget() throws Exception {
        long oldScreen = insertFormScreen(1);
        long screen = insertFormScreen(2);
        setTask("EXECUTING", false);
        insertPlan(PLAN, 1, "APPROVED");
        SubmissionTarget otherTarget = new SubmissionTarget(TARGET.actionUrl(), "POST", "다른 모임");

        assertHeld(CommandType.INPUT, nameInput(1, oldScreen));
        assertHeld(CommandType.INPUT, CommandPayload.input(SITE, 1, screen,
            List.of(new ActCall.Input(1, "이름"), new ActCall.Input(2, "승인 안 한 칸"))));
        assertHeld(CommandType.CLICK, submit(screen, otherTarget, "이름", "참석 날짜"));
        assertHeld(CommandType.CLICK, submit(screen, TARGET, "이름")); // 비교할 값이 빠짐
        assertHeld(CommandType.CLICK, submit(oldScreen, TARGET, "이름", "참석 날짜"));

        insertCommand(TASK, PLAN, 3, CommandType.CLICK, submit(screen, TARGET, "이름", "참석 날짜"));
        claim(DEVICE).andExpect(status().isOk()).andExpect(jsonPath("$.expectedTarget.contextLabel").value("백엔드 모임 신청"));
    }

    private void assertHeld(CommandType type, CommandPayload payload) throws Exception {
        long id = insertCommand(TASK, PLAN, 3, type, payload);
        claim(DEVICE).andExpect(status().isNoContent());
        assertThat(commandStatus(id)).isEqualTo("PENDING");
        jdbcTemplate.update("DELETE FROM browser_commands WHERE id = ?", id);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 4}) // 입력칸, 제출 버튼, 화면에 없는 번호
    @DisplayName("승인 없는 클릭은 단순 링크인지 확인할 수 없으므로 저장도 전달도 하지 않음")
    void rejectsUnapprovedClick(int elementNo) throws Exception {
        CommandPayload link = CommandPayload.link(SITE, insertFormScreen(1), elementNo);
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(
            tx -> service.issue(TASK, null, CommandType.CLICK, link))).isInstanceOf(IllegalStateException.class);

        insertCommand(TASK, null, 2, CommandType.CLICK, link);
        claim(DEVICE).andExpect(status().isNoContent());
    }

    @ParameterizedTest
    @CsvSource({"unknown,204", "valueMismatch,204", "screenChanged,204", "ELEMENT_NOT_FOUND,200", "NO_RESULT,204"})
    @DisplayName("결과를 모르거나 새 승인이 필요한 쓰기 뒤에는 같은 승인으로 쓰지 않음")
    void blocksWriteAfterUnresolvedWrite(String outcome, int expected) throws Exception {
        long screen = insertFormScreen(1);
        setTask("EXECUTING", false);
        insertPlan(PLAN, 1, "APPROVED");
        long first = insertCommand(TASK, PLAN, 2, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(jsonPath("$.commandId").value(first));
        switch (outcome) {
            case "NO_RESULT" -> expire(first);
            case "ELEMENT_NOT_FOUND" -> sendResult(first, """
                {"status": "FAILED", "errorCode": "ELEMENT_NOT_FOUND", "screen": null}""");
            default -> sendResult(first, negativeResult(outcome)).andExpect(status().isNoContent());
        }

        insertCommand(TASK, PLAN, 3, CommandType.INPUT, nameInput(1, screen));
        claim(DEVICE).andExpect(status().is(expected));
    }

    // ───── 결과 보내기 ─────

    @Test
    @DisplayName("같은 결과는 다시 보내도 204이고 한 번만 저장. 다른 결과는 409이고 처음 결과를 유지")
    void storesFirstResultOnly() throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE);
        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        String stored = storedResult(id);

        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        for (String other : List.of(fixtureResult(503), negativeResult("unknown"))) {
            sendResult(id, other).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BROWSER_RESULT_CONFLICT"))
                .andExpect(jsonPath("$.details").doesNotExist());
        }
        assertThat(storedResult(id)).isEqualTo(stored);
        assertThat(commandStatus(id)).isEqualTo("DONE");
        assertThat(queuedJobs()).isEqualTo(1);
    }

    @Test
    @DisplayName("다른 결과가 동시에 와도 하나만 저장하고 작업은 한 번만 이어서 진행")
    void storesOneResultConcurrently() throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE);
        List<Callable<Integer>> requests = IntStream.range(0, 8).<Callable<Integer>>mapToObj(i ->
            () -> sendResult(id, fixtureResult(i % 2 == 0 ? 502 : 503)).andReturn().getResponse().getStatus()).toList();

        assertThat(runAll(requests)).containsOnly(204, 409).filteredOn(code -> code == 204).hasSize(4);
        assertThat(queuedJobs()).isEqualTo(1);
    }

    @Test
    @DisplayName("작업을 큐에 등록하지 못하면 결과도 저장하지 않고, 다시 보내면 저장")
    void rollsBackResultWithQueue() throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE);
        TestPorts.QUEUE_FAILS.set(true);
        sendResult(id, fixtureResult(502)).andExpect(status().isInternalServerError());
        assertThat(commandStatus(id)).isEqualTo("SENT");
        assertThat(storedResult(id)).isNull();
        assertThat(queuedJobs()).isZero();

        TestPorts.QUEUE_FAILS.set(false);
        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        assertThat(commandStatus(id)).isEqualTo("DONE");
    }

    @Test
    @DisplayName("없거나 남의 명령, 다른 폰의 명령은 404. 가져가지 않은 명령은 409")
    void checksCommandOwner() throws Exception {
        long id = insertRead(TASK, 1);
        sendResult(id, fixtureResult(502)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INVALID_STATE"));

        claim(DEVICE);
        sendResultAs(2, 21, id, fixtureResult(502)).andExpect(status().isNotFound());
        sendResultAs(2, DEVICE, id, fixtureResult(502)).andExpect(status().isNotFound());
        sendResultAs(USER, 12, id, fixtureResult(502)).andExpect(status().isNotFound());
        sendResult(id + 100, fixtureResult(502)).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
        assertThat(commandStatus(id)).isEqualTo("SENT");
    }

    @Test
    @DisplayName("만료된 뒤 온 결과는 확인용으로만 저장하고 작업을 이어서 진행하지 않음")
    void keepsLateResultAsEvidence() throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE);
        expire(id);
        setTask("AWAITING_APP", false);

        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        sendResult(id, fixtureResult(503)).andExpect(status().isConflict());
        assertThat(commandStatus(id)).isEqualTo("SENT"); // 만료 처리하는 쪽이 작업과 함께 TIMEOUT으로 바꿈
        assertThat(JSON.readTree(storedResult(id)).get("late").asBoolean()).isTrue();
        assertThat(queuedJobs()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"CANCELED,CANCELED", "EXPIRED,TIMEOUT", "COMPLETED,SENT", "FAILED,SENT"})
    @DisplayName("끝난 작업에 온 결과는 작업을 되살리지 않고 화면 글을 남기지 않음")
    void doesNotReviveFinishedTask(String taskStatus, String storedStatus) throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE);
        setTask(taskStatus, false);
        jdbcTemplate.update("UPDATE browser_commands SET status = ? WHERE id = ?", storedStatus, id);

        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent()); // 글을 지웠어도 재전송을 알아봄
        assertThat(storedResult(id)).doesNotContain("이름 입력칸", "/meetup");
        assertThat(jdbcTemplate.queryForObject("SELECT CONCAT(status, version) FROM tasks", String.class))
            .isEqualTo(taskStatus + "0");
        assertThat(queuedJobs()).isZero();
        if (!storedStatus.equals("SENT")) {
            assertThat(commandStatus(id)).isEqualTo(storedStatus);
        }
    }

    @Test
    @DisplayName("허용하지 않은 사이트의 화면과 권한이 철회된 뒤의 화면은 주소의 사이트만 저장")
    void removesForbiddenScreen() throws Exception {
        List<String> bodies = new ArrayList<>();
        bodies.add(fixtureResult(502).replace("https://example.com/meetup", "https://other.test/secret"));
        bodies.add(fixtureResult(502).replace("\"DONE\"", "\"FAILED\"")
            .replace("\"errorCode\":null", "\"errorCode\":\"SITE_NOT_ALLOWED\""));
        for (int i = 0; i < bodies.size(); i++) {
            long id = insertRead(TASK, i + 1);
            claim(DEVICE).andExpect(status().isOk());
            sendResult(id, bodies.get(i)).andExpect(status().isNoContent());
            assertThat(storedResult(id)).doesNotContain("secret", "/meetup", "이름 입력칸", "백엔드", "신청하기");
        }
        long id = insertRead(TASK, 3);
        claim(DEVICE).andExpect(status().isOk());
        jdbcTemplate.update("UPDATE site_permissions SET status = 'REVOKED'");
        sendResult(id, fixtureResult(502)).andExpect(status().isNoContent());
        assertThat(storedResult(id)).doesNotContain("이름 입력칸", "/meetup", "신청하기");
    }

    @Test
    @DisplayName("규격에 맞지 않는 결과는 입력값을 드러내지 않는 400")
    void validatesResult() throws Exception {
        long id = insertRead(TASK, 1);
        claim(DEVICE);
        String done = fixtureResult(502);
        List<String> invalid = List.of(
            "{}", "secret", "{\"status\": \"DONE\", \"errorCode\": null, \"screen\": null}",
            "{\"status\": \"FAILED\", \"errorCode\": null, \"screen\": null}",
            "{\"status\": \"FAILED\", \"errorCode\": \"INVALID_INPUT\", \"screen\": null}",
            "{\"status\": \"FAILED\", \"errorCode\": \"SEARCH_UNAVAILABLE\", \"screen\": null}",
            FIXTURES.at("/pageResults/505").toString(), // 앱 안에서만 쓰는 형식
            done.replace("\"errorCode\":null", "\"errorCode\":\"COMMAND_EXPIRED\""),
            done.replace("\"DONE\",\"errorCode\":null", "\"FAILED\",\"errorCode\":\"COMMAND_EXPIRED\""),
            done.replace("\"kind\":\"선택\"", "\"kind\":\"체크박스\""),
            done.replace("\"label\":\"이름\"", "\"label\":null"),
            done.replace("\"errorCode\":null", "\"errorCode\":\"RESULT_UNKNOWN\""),
            done.replace("\"truncated\":false", "\"truncated\":null"),
            done.replace("https://example.com/meetup/apply\",\"title", "about:blank\",\"title"),
            done.replace("[1] 이름", "가".repeat(20000)),
            done.replace("\"title\":\"백엔드 모임 신청\"", "\"title\":\"" + "가".repeat(201) + "\""),
            done.replace("\"elementNo\":3", "\"elementNo\":0"));
        for (String body : invalid) {
            assertThat(body).isNotEqualTo(done);
            sendResult(id, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        assertThat(commandStatus(id)).isEqualTo("SENT");
        mockMvc.perform(post("/api/browser-commands/{id}/result", id).with(authentication(user(USER)))
            .contentType(MediaType.APPLICATION_JSON).content(done)).andExpect(status().isBadRequest());
    }

    private <T> List<T> runConcurrently(Callable<T> request) throws Exception {
        return runAll(Collections.nCopies(8, request));
    }

    private <T> List<T> runAll(List<Callable<T>> requests) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(requests.size())) {
            List<T> results = new ArrayList<>();
            for (Future<T> future : executor.invokeAll(requests)) {
                results.add(future.get());
            }
            return results;
        }
    }
}
