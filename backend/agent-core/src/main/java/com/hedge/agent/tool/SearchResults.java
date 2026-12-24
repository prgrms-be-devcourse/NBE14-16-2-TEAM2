package com.hedge.agent.tool;

import java.util.List;

// search의 결과
public record SearchResults(List<Item> items) implements ToolData {

    public record Item(String title, String url, String summary) {
    }

    public SearchResults {
        items = List.copyOf(items);
    }
}
