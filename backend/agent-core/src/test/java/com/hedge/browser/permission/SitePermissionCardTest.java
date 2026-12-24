package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class SitePermissionCardTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final SitePermissionCard card = SitePermissionCard.of(SiteOrigin.parse("https://example.com").orElseThrow());

    @Test
    @DisplayName("payload가 공통 계약의 예제와 같음")
    void matchesContractFixture() {
        JsonNode fixtures = json.readTree(Path.of("../../docs/contracts/fixtures.json").toFile());

        assertThat(json.<JsonNode>valueToTree(card)).isEqualTo(fixtures.at("/cards/SITE_PERMISSION"));
    }

    @Test
    @DisplayName("화면 글이 서버와 AI 모델 공급자에 전달된다고 안내함")
    void explainsDataSharing() {
        assertThat(card.content()).contains("https://example.com", "햇지 서버와 AI 모델 공급자에 전달");
    }
}
