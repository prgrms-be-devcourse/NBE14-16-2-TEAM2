package com.hedge.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ToolSpecsTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @DisplayName("모델에게 도구 네 개를 알려 주고, 늘 쓰는 항목만 필수로 표시함")
    void describesFourTools() {
        assertThat(ToolSpecs.callbacks()).extracting(tool -> tool.getToolDefinition().name())
            .containsExactly("search", "read", "act", "ask");
        assertThat(required("read")).isEmpty();
        assertThat(required("act")).containsExactly("type");
        assertThat(required("ask")).containsExactlyInAnyOrder("type", "content");
    }

    private Iterable<String> required(String toolName) {
        ToolCallback callback = ToolSpecs.callbacks().stream()
            .filter(tool -> tool.getToolDefinition().name().equals(toolName)).findFirst().orElseThrow();
        JsonNode schema = json.readTree(callback.getToolDefinition().inputSchema());
        return schema.path("required").valueStream().map(JsonNode::asString).toList();
    }
}
