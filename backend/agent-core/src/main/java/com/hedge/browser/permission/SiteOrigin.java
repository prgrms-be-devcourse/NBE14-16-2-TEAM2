package com.hedge.browser.permission;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 사이트 허용의 단위. scheme, host, port가 모두 같아야 같은 사이트.
 *
 * <p>대소문자와 기본 포트만 맞추고 나머지는 고치지 않고 거절함. 브라우저와 서버가 다르게 읽을 수 있는 주소
 * (user@, 역슬래시, 공백, 한글 도메인, 끝에 점이 붙은 도메인, 10진수·16진수로 줄여 쓴 IP, IPv6)는 허용 판단에 쓸 수 없음.
 */
public record SiteOrigin(String scheme, String host, int port) {

    private static final int MAX_URL = 2048;
    private static final int MAX_HOST = 253;

    private static final Pattern URL = Pattern.compile(
        "(https?)://([a-z0-9.-]+)(?::([1-9][0-9]{0,4}))?(?:[/?#][^\\s\\\\\\p{Cntrl}]*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOMAIN = Pattern.compile(
        "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*");
    private static final Pattern IPV4 = Pattern.compile(
        "(?:(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(?:\\.(?!$)|$)){4}");
    // 브라우저는 마지막 칸이 숫자면 전체를 IP로 읽음. 예: 127.1, 2130706433, 0x7f.1
    private static final Pattern NUMERIC_END = Pattern.compile("(?:.*\\.)?(?:[0-9]+|0x[0-9a-f]*)");

    // 주소 전체나 origin을 받음. 해석이 애매하면 비어 있음
    public static Optional<SiteOrigin> parse(String url) {
        if (url == null || url.length() > MAX_URL) {
            return Optional.empty();
        }
        Matcher matcher = URL.matcher(url);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        String scheme = matcher.group(1).toLowerCase(Locale.ROOT);
        String host = matcher.group(2).toLowerCase(Locale.ROOT);
        int port = matcher.group(3) == null ? defaultPort(scheme) : Integer.parseInt(matcher.group(3));
        if (port > 65535 || !isHost(host)) {
            return Optional.empty();
        }
        return Optional.of(new SiteOrigin(scheme, host, port));
    }

    // 사이트의 글자만 필요할 때. 해석이 애매하면 null
    public static String of(String url) {
        return parse(url).map(SiteOrigin::value).orElse(null);
    }

    static boolean isHost(String host) {
        return host.length() <= MAX_HOST && DOMAIN.matcher(host).matches()
            && (!NUMERIC_END.matcher(host).matches() || IPV4.matcher(host).matches());
    }

    boolean isIpAddress() {
        return IPV4.matcher(host).matches();
    }

    // site_permissions.site_origin에 저장하고 비교하는 글자. 기본 포트는 생략
    public String value() {
        return scheme + "://" + host + (port == defaultPort(scheme) ? "" : ":" + port);
    }

    private static int defaultPort(String scheme) {
        return scheme.equals("https") ? 443 : 80;
    }
}
