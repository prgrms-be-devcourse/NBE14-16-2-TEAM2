package com.hedge.agent.search;

import com.hedge.agent.tool.SearchResults;
import com.hedge.agent.tool.SearchResults.Item;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.WebSearcher;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Tavily로 검색. 한 번에 1크레딧이고, 비용이 늘지 않게 실패해도 다시 시도하지 않음
@Slf4j
class TavilySearcher implements WebSearcher {

    static final int MAX_SUMMARY_LENGTH = 500;
    private static final int MAX_RESULTS = 5;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final JsonMapper json = JsonMapper.builder().build();
    private final URI endpoint;
    private final String apiKey;
    private final Duration timeout;

    TavilySearcher(URI endpoint, String apiKey, Duration timeout) {
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.timeout = timeout;
    }

    @Override
    public ToolResult search(String query) {
        String body = json.writeValueAsString(
            Map.of("query", query, "search_depth", "basic", "max_results", MAX_RESULTS));
        HttpRequest request = HttpRequest.newBuilder(endpoint)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + apiKey)
            .POST(BodyPublishers.ofString(body))
            .build();

        // HttpRequest의 timeout은 본문을 받는 시간을 재지 않아 전체 시간을 직접 제한
        CompletableFuture<HttpResponse<String>> sending = http.sendAsync(request, BodyHandlers.ofString());
        try {
            HttpResponse<String> response = sending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response.statusCode() != 200) {
                return unavailable("status " + response.statusCode());
            }
            return ToolResult.success(new SearchResults(readItems(response.body())));
        } catch (InterruptedException e) {
            sending.cancel(true);
            Thread.currentThread().interrupt();
            return unavailable("interrupted");
        } catch (TimeoutException e) {
            sending.cancel(true);
            return unavailable("timeout");
        } catch (ExecutionException e) {
            return unavailable(e.getCause().getClass().getName());
        } catch (JacksonException e) {
            return unavailable("invalid response");
        }
    }

    private List<Item> readItems(String body) {
        JsonNode results = json.readTree(body).path("results");
        List<Item> items = new ArrayList<>();
        for (JsonNode result : results) {
            String url = result.path("url").asString("");
            if (!url.startsWith("https://")) { // http 주소는 폰에서 열 수 없음(SitePolicy)
                continue;
            }
            items.add(new Item(result.path("title").asString(""), url, shorten(result.path("content").asString(""))));
        }
        return items;
    }

    // 두 글자로 저장되는 이모지의 가운데를 자르지 않음
    private static String shorten(String summary) {
        if (summary.length() <= MAX_SUMMARY_LENGTH) {
            return summary;
        }
        boolean splitsEmoji = Character.isHighSurrogate(summary.charAt(MAX_SUMMARY_LENGTH - 1));
        return summary.substring(0, splitsEmoji ? MAX_SUMMARY_LENGTH - 1 : MAX_SUMMARY_LENGTH);
    }

    // 검색어와 응답에는 사용자의 글이 들어 있을 수 있어 이유만 남김
    private ToolResult unavailable(String reason) {
        log.warn("Web search failed. reason={}", reason);
        return ToolResult.failure(ToolErrorCode.SEARCH_UNAVAILABLE, null);
    }
}
