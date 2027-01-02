package com.hedge.agent.search;

import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.WebSearcher;
import java.net.URI;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 키가 없으면 검색하지 않고 SEARCH_UNAVAILABLE로 알림. 이때 비서는 사용자에게 주소를 물어봄
@Configuration
public class WebSearchConfig {

    private static final URI TAVILY = URI.create("https://api.tavily.com/search");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Bean
    public WebSearcher webSearcher(@Value("${hedge.search.tavily-api-key:}") String apiKey) {
        if (apiKey.isBlank()) {
            return query -> ToolResult.failure(ToolErrorCode.SEARCH_UNAVAILABLE, null);
        }
        return new TavilySearcher(TAVILY, apiKey.strip(), TIMEOUT);
    }
}
