package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.SearchResults;
import com.hedge.agent.tool.SearchResults.Item;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.WebSearcher;
import com.hedge.browser.permission.SitePermissionCard;
import com.hedge.task.queue.TaskRun;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class SearchPermissionTest extends IntegrationTestSupport {

    private static final String OTHER = "https://other.example/b";

    @MockitoBean
    WebSearcher webSearcher;

    private PracticePhone phone;
    private long taskId;

    // 처음 검색해서 고른 사이트의 허용 카드를 받은 작업. 다시 검색하면 다른 사이트가 나옴
    @BeforeEach
    void waitForPermission() {
        when(webSearcher.search(anyString())).thenReturn(found(PracticePhone.NOTICE), found(OTHER));
        phone = newPhone();
        taskId = taskService.create(phone.userId, phone.deviceId, "공지를 검색해 줘").taskId();
        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("AWAITING_INPUT");
    }

    @Test
    @DisplayName("검색해서 고른 사이트를 허용하면 다시 검색하지 않고 그 주소를 엶")
    void opensAllowedAddressWithoutSearchingAgain() {
        answer(phone, taskId, SitePermissionCard.ALLOW);
        drive(phone, taskId);

        assertThat(phone.url).isEqualTo(PracticePhone.NOTICE);
        assertThat(commands(taskId)).containsExactly("OPEN DONE -");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        verify(webSearcher, times(1)).search(anyString());
    }

    @Test
    @DisplayName("거절한 주소는 이어받지 않음")
    void ignoresDeniedAddress() {
        answer(phone, taskId, SitePermissionCard.DENY);

        assertThat(start(takeQueued(taskId)).allowedUrl()).isNull();
        assertThat(commands(taskId)).containsExactly("OPEN FAILED SITE_NOT_ALLOWED");
    }

    @Test
    @DisplayName("허용한 뒤 열기 전에 해제하면 열지 않고 다시 허용을 받음")
    void asksAgainAfterRevocation() {
        answer(phone, taskId, SitePermissionCard.ALLOW);
        long card = lastCard();
        revocationService.revoke(phone.userId, siteId(phone.userId));

        drive(phone, taskId);

        assertThat(phone.url).isNull();
        assertThat(commands(taskId)).isEmpty();
        assertThat(status(taskId)).isEqualTo("AWAITING_INPUT");
        assertThat(pendingMessageId(taskId)).isGreaterThan(card);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("답하기 전이나 후에 금지된 사이트면 허용했어도 열지 않음")
    void neverOpensBlockedSite(boolean beforeAnswer) {
        if (beforeAnswer) {
            blockCardSite();
        }
        answer(phone, taskId, SitePermissionCard.ALLOW);
        if (!beforeAnswer) {
            blockCardSite();
            agentRunner.run(takeQueued(taskId));
        }

        assertThat(commands(taskId)).containsExactly("OPEN FAILED SITE_NOT_ALLOWED");
        assertThat(start(takeQueued(taskId)).allowedUrl()).isNull();
        assertThat(phone.step()).isFalse();
    }

    @Test
    @DisplayName("같은 실행이 겹쳐도 명령은 하나만 만듦")
    void opensOnceWhenRunTwice() {
        answer(phone, taskId, SitePermissionCard.ALLOW);
        TaskRun run = takeQueued(taskId);
        RunOnPhone open = new RunOnPhone(ActCall.open(start(run).allowedUrl()));
        assertThat(start(run).allowedUrl()).isEqualTo(PracticePhone.NOTICE);

        assertThat(taskRunService.apply(run, open)).isTrue();
        assertThat(taskRunService.apply(run, open)).isFalse();

        assertThat(commands(taskId)).containsExactly("OPEN PENDING -");
    }

    // 카드는 워커가, 명령이 끝난 시각은 API가 적으므로 두 서버의 시계가 다를 수 있음
    @ParameterizedTest
    @ValueSource(ints = {-3600, 0, 3600})
    @DisplayName("명령이 끝난 시각이 카드보다 이르거나 같아도 이미 연 주소를 다시 열지 않음")
    void neverReopensWhateverTheClocks(int seconds) {
        answer(phone, taskId, SitePermissionCard.ALLOW);
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue();
        completedAfterCard(seconds);

        assertThat(start(takeQueued(taskId)).allowedUrl()).isNull();
    }

    @ParameterizedTest
    @ValueSource(ints = {-3600, 0, 3600})
    @DisplayName("앞에서 끝난 명령의 시각이 카드와 같거나 늦어도 새로 허용한 주소를 이어받음")
    void keepsNewAddressWhateverTheClocks(int seconds) {
        answer(phone, taskId, SitePermissionCard.ALLOW);
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue();
        TaskRun run = takeQueued(taskId);
        start(run);
        taskRunService.apply(run, new RunOnPhone(ActCall.open(OTHER))); // 모델이 다른 사이트로 이동
        completedAfterCard(seconds);

        answer(phone, taskId, SitePermissionCard.ALLOW);

        assertThat(start(takeQueued(taskId)).allowedUrl()).isEqualTo(OTHER);
    }

    private LoopInput start(TaskRun run) {
        return taskRunService.start(run).orElseThrow();
    }

    private long lastCard() {
        return number("SELECT MAX(id) FROM task_messages WHERE task_id = ? AND type = 'SITE_PERMISSION'", taskId);
    }

    // 금지 목록은 실행 중에 바꿀 수 없어, 카드의 주소를 항상 금지하는 내부 주소로 바꿈
    private void blockCardSite() {
        jdbcClient.sql("""
            UPDATE task_messages
            SET payload = JSON_SET(payload, '$.siteOrigin', 'http://169.254.169.254', '$.url', 'http://169.254.169.254/a')
            WHERE id = ?
            """).param(lastCard()).update();
    }

    private void completedAfterCard(int seconds) {
        assertThat(jdbcClient.sql("""
            UPDATE browser_commands SET completed_at =
              (SELECT created_at + INTERVAL ? SECOND FROM task_messages WHERE id = ?) WHERE task_id = ?
            """).params(seconds, lastCard(), taskId).update()).isEqualTo(1);
    }

    private static ToolResult found(String url) {
        return ToolResult.success(new SearchResults(List.of(new Item("공지", url, ""))));
    }
}
