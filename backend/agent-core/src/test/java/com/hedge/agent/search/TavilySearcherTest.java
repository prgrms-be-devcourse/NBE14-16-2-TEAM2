package com.hedge.agent.search;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.tool.SearchResults;
import com.hedge.agent.tool.SearchResults.Item;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 실제 Tavily 대신 이 컴퓨터에 띄운 서버로 확인. 크레딧을 쓰지 않음
class TavilySearcherTest {

    private static final ToolResult UNAVAILABLE = ToolResult.failure(ToolErrorCode.SEARCH_UNAVAILABLE, null);

    private final CountDownLatch finished = new CountDownLatch(1);
    private HttpServer server;
    private int requests;
    private String authorization;
    private String requestBody;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
    }

    @AfterEach
    void stopServer() {
        finished.countDown();
        server.stop(0);
    }

    @Test
    @DisplayName("검색어와 키를 보내고 제목, 주소, 요약을 받음. 열 수 없는 주소는 빼고 긴 요약은 자름")
    void returnsItems() {
        String longSummary = "가".repeat(TavilySearcher.MAX_SUMMARY_LENGTH + 1);
        respond(200, """
            {"query": "독서 모임", "results": [
              {"title": "독서 모임", "url": "https://example.com/a", "content": "%s", "score": 0.9},
              {"title": "파일", "url": "ftp://example.com/b", "content": "열 수 없음"},
              {"title": "http", "url": "http://example.com/c", "content": "열 수 없음"},
              {"title": "요약 없음", "url": "https://example.com/d", "content": null}
            ]}""".formatted(longSummary));

        ToolResult result = search();

        assertThat(result).isEqualTo(ToolResult.success(new SearchResults(List.of(
            new Item("독서 모임", "https://example.com/a", "가".repeat(TavilySearcher.MAX_SUMMARY_LENGTH)),
            new Item("요약 없음", "https://example.com/d", "")))));
        assertThat(authorization).isEqualTo("Bearer test-key");
        JsonNode sent = JsonMapper.builder().build().readTree(requestBody);
        assertThat(sent.path("query").asString()).isEqualTo("독서 모임");
        assertThat(sent.path("search_depth").asString()).isEqualTo("basic");
        assertThat(sent.path("max_results").asInt()).isEqualTo(5);
    }

    @Test
    @DisplayName("요약의 끝에 이모지가 걸리면 반으로 자르지 않고 통째로 뺌")
    void doesNotSplitEmoji() {
        String summary = "가".repeat(TavilySearcher.MAX_SUMMARY_LENGTH - 1);
        respond(200, """
            {"results": [{"title": "모임", "url": "https://example.com/a", "content": "%s😀"}]}""".formatted(summary));

        assertThat(search()).isEqualTo(ToolResult.success(new SearchResults(List.of(
            new Item("모임", "https://example.com/a", summary)))));
    }

    @Test
    @DisplayName("찾은 것이 없으면 실패가 아니라 빈 목록")
    void returnsEmptyList() {
        respond(200, "{\"results\": []}");

        assertThat(search()).isEqualTo(ToolResult.success(new SearchResults(List.of())));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 429, 432, 500})
    @DisplayName("키 오류, 한도 초과, 서버 오류는 SEARCH_UNAVAILABLE이고 다시 보내지 않음")
    void failsWithoutRetry(int status) {
        respond(status, "{\"detail\": {\"error\": \"오류\"}}");

        assertThat(search()).isEqualTo(UNAVAILABLE);
        assertThat(requests).isEqualTo(1);
    }

    @Test
    @DisplayName("응답을 읽을 수 없거나 연결되지 않아도 예외 대신 SEARCH_UNAVAILABLE")
    void failsWithoutException() {
        respond(200, "<html>점검 중</html>");
        assertThat(search()).isEqualTo(UNAVAILABLE);

        server.stop(0);
        assertThat(search()).isEqualTo(UNAVAILABLE);
    }

    @Test
    @DisplayName("응답이 시작된 뒤 본문이 오지 않아도 제한 시간에 끝남")
    void stopsWaitingForBody() {
        server.createContext("/search", exchange -> {
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().flush();
            try {
                finished.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });

        assertThat(searcher(Duration.ofMillis(300)).search("독서 모임")).isEqualTo(UNAVAILABLE);
    }

    @Test
    @DisplayName("키가 없으면 연결하지 않고 SEARCH_UNAVAILABLE")
    void unavailableWithoutKey() {
        assertThat(new WebSearchConfig().webSearcher(" ").search("독서 모임")).isEqualTo(UNAVAILABLE);
        assertThat(new WebSearchConfig().webSearcher("test-key")).isInstanceOf(TavilySearcher.class);
    }

    private ToolResult search() {
        return searcher(Duration.ofSeconds(5)).search("독서 모임");
    }

    private TavilySearcher searcher(Duration timeout) {
        URI endpoint = URI.create("http://localhost:" + server.getAddress().getPort() + "/search");
        return new TavilySearcher(endpoint, "test-key", timeout);
    }

    private void respond(int status, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext("/search", exchange -> {
            requests++;
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }
}
