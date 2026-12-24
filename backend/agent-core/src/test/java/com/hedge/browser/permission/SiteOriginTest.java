package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SiteOriginTest {

    @ParameterizedTest
    @CsvSource({
        "https://example.com, https://example.com",
        "https://example.com/, https://example.com",
        "HTTPS://Example.COM:443/Meetup/apply?a=1#top, https://example.com",
        "https://example.com?next=https://evil.com, https://example.com",
        "https://example.com/신청?이름=김민수, https://example.com",
        "https://example.com/@user, https://example.com",
        "http://example.com:80, http://example.com",
        "https://example.com:80, https://example.com:80",
        "https://example.com:65535, https://example.com:65535",
        "https://xn--bj0bj06e.com, https://xn--bj0bj06e.com",
        "http://192.168.0.10:8090/apply, http://192.168.0.10:8090",
    })
    @DisplayName("대소문자, 기본 포트, 경로만 정리함")
    void normalizes(String url, String expected) {
        assertThat(SiteOrigin.parse(url)).map(SiteOrigin::value).contains(expected);
        assertThat(SiteOrigin.parse(expected)).map(SiteOrigin::value).contains(expected);
    }

    @Test
    @DisplayName("scheme, 하위 도메인, 포트가 다르면 다른 사이트")
    void distinguishesOrigins() {
        assertThat(Stream.of(
                "https://example.com", "http://example.com", "https://www.example.com", "https://example.com:8443")
            .map(url -> SiteOrigin.parse(url).orElseThrow()).distinct()).hasSize(4);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
        "", " ", "example.com", "//example.com", "https:example.com", "https:/example.com", "https://", "https:///a",
        "ftp://example.com", "javascript:alert(1)", "file:///etc/passwd", "about:blank", "null",
        // 사용자가 보는 주소와 실제 접속 주소가 다름
        "https://example.com@evil.com", "https://user:pw@example.com", "https://evil.com\\@example.com",
        "https://example.com\\.evil.com", "https://example.com%2eevil.com", "https://example%2ecom",
        // 브라우저가 조용히 지우거나 바꾸는 글자
        " https://example.com", "https://example.com ", "https://exam\tple.com", "https://example.com/\na",
        "https://example.com/\u0000", "https://exam\u00adple.com", "https://ｅxample.com", "https://example。com",
        "https://한글.kr",
        // 도메인과 포트의 다른 표기
        "https://example.com.", "https://.example.com", "https://a..example.com", "https://-a.com", "https://a-.com",
        "https://a_b.com", "https://example.com:", "https://example.com:0", "https://example.com:0443",
        "https://example.com:65536", "https://example.com:99999", "https://example.com:443:443", "https://example.com:+443",
        // IP의 다른 표기와 IPv6
        "http://127.1", "http://2130706433", "http://0x7f000001", "http://0x7f.1", "http://127.0.0.0x1",
        "http://0177.0.0.1", "http://127.0.0.01", "http://256.0.0.1", "http://1.2.3.4.5", "http://example.1",
        "http://[::1]", "http://[::ffff:127.0.0.1]:80",
    })
    @DisplayName("해석이 애매한 주소는 거절함")
    void rejectsAmbiguous(String url) {
        assertThat(SiteOrigin.parse(url)).isEmpty();
    }

    @Test
    @DisplayName("너무 긴 주소와 도메인은 거절함")
    void rejectsTooLong() {
        assertThat(SiteOrigin.parse("https://example.com/" + "a".repeat(2028))).isPresent();
        assertThat(SiteOrigin.parse("https://example.com/" + "a".repeat(2029))).isEmpty();
        assertThat(SiteOrigin.parse("https://" + "a".repeat(64) + ".com")).isEmpty();
        assertThat(SiteOrigin.parse("https://" + "a.".repeat(126) + "com")).isEmpty();
    }
}
