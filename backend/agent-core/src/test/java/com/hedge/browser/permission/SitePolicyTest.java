package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SitePolicyTest {

    private static final String PRACTICE_SITES =
        "hedge.site-policy.practice-origins=http://192.168.0.10:8090,http://localhost:8090";

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(SitePolicyConfig.class, SitePolicy.class);

    @ParameterizedTest
    @CsvSource({
        "https://bank.com, true",
        "https://BANK.com:8443/login, true",
        "https://a.b.bank.com, true",
        "https://notbank.com, false",
        "https://bank.com.evil.com, false",
        "https://bank.co, false",
        "https://evil.com/bank.com, false",
        "https://pay.example.com, true",
        "https://example.com, false",
    })
    @DisplayName("금지 목록의 도메인과 하위 도메인만 차단함. 포트와 상관없음")
    void blocksListedHosts(String url, boolean blocked) {
        context.withPropertyValues("hedge.site-policy.blocked-hosts=bank.com,pay.example.com").run(app ->
            assertThat(app.getBean(SitePolicy.class).isBlocked(SiteOrigin.parse(url).orElseThrow())).isEqualTo(blocked));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://example.com", "https://127.0.0.1", "https://192.168.0.10:8090", "http://192.168.0.10:8090",
        "https://169.254.169.254", "https://8.8.8.8", "https://localhost", "https://a.localhost", "https://printer.local",
        "https://metadata.google.internal", "https://router",
    })
    @DisplayName("http, IP 주소, 내부 이름은 목록이 비어 있어도 차단함")
    void blocksInternalByDefault(String url) {
        context.run(app -> {
            assertThat(app.getBean(SitePolicyProperties.class).blockedHosts()).isEmpty();
            assertThat(app.getBean(SitePolicy.class).isBlocked(SiteOrigin.parse(url).orElseThrow())).isTrue();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://bank.com", "*.bank.com", "BANK.com", "bank.com:443", "bank.com.", "bank.com/a"})
    @DisplayName("금지 목록을 잘못 적으면 시작하지 않음")
    void rejectsInvalidEntries(String entry) {
        context.withPropertyValues("hedge.site-policy.blocked-hosts=" + entry)
            .run(app -> assertThat(app).hasFailed());
    }

    @ParameterizedTest
    @CsvSource({
        "http://192.168.0.10:8090, false",
        "HTTP://192.168.0.10:8090/apply?name=a#top, false",
        "http://localhost:8090, false",
        "http://192.168.0.10:8091, true",
        "http://192.168.0.10, true",
        "http://192.168.0.10:80, true",
        "https://192.168.0.10:8090, true",
        "http://192.168.0.11:8090, true",
        "http://10.0.2.2:8090, true",
        "http://localhost, true",
        "http://a.localhost:8090, true",
        "http://example.com:8090, true",
    })
    @DisplayName("local 프로필에서는 연습용 사이트와 scheme, host, 포트가 모두 같은 주소만 http와 IP 주소를 허용함")
    void allowsExactPracticeSitesInLocal(String url, boolean blocked) {
        context.withPropertyValues("spring.profiles.active=local", PRACTICE_SITES).run(app ->
            assertThat(app.getBean(SitePolicy.class).isBlocked(SiteOrigin.parse(url).orElseThrow())).isEqualTo(blocked));
    }

    @Test
    @DisplayName("성공 화면을 믿는 사이트는 local 프로필에서 설정에 적은 주소와 똑같은 사이트뿐임")
    void recognizesPracticeSite() {
        context.withPropertyValues("spring.profiles.active=local", PRACTICE_SITES).run(app -> {
            SitePolicy policy = app.getBean(SitePolicy.class);
            assertThat(policy.isPractice("http://localhost:8090")).isTrue();
            for (String other : List.of("http://localhost", "http://localhost:8091", "https://localhost:8090", "https://example.com")) {
                assertThat(policy.isPractice(other)).isFalse();
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prod", "dev,test", "localhost"})
    @DisplayName("다른 프로필에서는 연습용 사이트를 설정해도 차단함")
    void ignoresPracticeSitesOutsideLocal(String profiles) {
        context.withPropertyValues("spring.profiles.active=" + profiles, PRACTICE_SITES).run(app -> {
            assertThat(app.getBean(SitePolicyProperties.class).practiceOrigins()).hasSize(2);
            for (String url : List.of("http://192.168.0.10:8090", "http://localhost:8090")) {
                assertThat(app.getBean(SitePolicy.class).isBlocked(SiteOrigin.parse(url).orElseThrow())).isTrue();
                assertThat(app.getBean(SitePolicy.class).isPractice(url)).isFalse();
            }
        });
    }

    @Test
    @DisplayName(".env의 PRACTICE_SITE_ORIGINS로 연습용 사이트를 지정함")
    void readsPracticeSitesFromEnv() {
        context.withPropertyValues(
            "spring.profiles.active=local", "PRACTICE_SITE_ORIGINS=http://192.168.0.10:8090,http://10.0.2.2:8090"
        ).run(app -> {
            assertThat(app.getBean(SitePolicyProperties.class).practiceOrigins())
                .containsExactly("http://192.168.0.10:8090", "http://10.0.2.2:8090");
            assertThat(app.getBean(SitePolicy.class).isBlocked(SiteOrigin.parse("http://10.0.2.2:8090").orElseThrow()))
                .isFalse();
        });
    }

    @Test
    @DisplayName("연습용 사이트로 설정해도 금지 목록이 우선함")
    void blockedHostWinsOverPracticeSite() {
        context.withPropertyValues(
            "spring.profiles.active=local",
            "hedge.site-policy.blocked-hosts=example.com",
            "hedge.site-policy.practice-origins=http://practice.example.com:8090,https://example.com"
        ).run(app -> {
            SitePolicy policy = app.getBean(SitePolicy.class);
            assertThat(policy.isBlocked(SiteOrigin.parse("http://practice.example.com:8090").orElseThrow())).isTrue();
            assertThat(policy.isBlocked(SiteOrigin.parse("https://example.com").orElseThrow())).isTrue();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://192.168.0.10:8090/", "http://192.168.0.10:8090/apply", "HTTP://192.168.0.10:8090", "http://192.168.0.10:80",
        "192.168.0.10:8090", "http://*:8090", "http://192.168.0.*:8090", "http://192.168.0.0/16", "http://*.example.com",
        "http://[::1]:8090", "*",
    })
    @DisplayName("연습용 사이트를 정확한 주소로 적지 않으면 어느 프로필에서도 시작하지 않음")
    void rejectsInvalidPracticeSites(String entry) {
        for (String profiles : List.of("local", "prod")) {
            context.withPropertyValues("spring.profiles.active=" + profiles, "hedge.site-policy.practice-origins=" + entry)
                .run(app -> assertThat(app).hasFailed());
        }
    }

    @Test
    @DisplayName("금지 목록 설정이 없으면 시작하지 않음")
    void rejectsMissingList() {
        new ApplicationContextRunner().withUserConfiguration(WithoutFile.class)
            .run(app -> assertThat(app).getFailure().rootCause().hasMessageContaining("blocked-hosts is missing"));
    }

    @EnableConfigurationProperties(SitePolicyProperties.class)
    static class WithoutFile {
    }
}
