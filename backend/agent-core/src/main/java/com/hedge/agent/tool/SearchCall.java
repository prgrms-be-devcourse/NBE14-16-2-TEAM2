package com.hedge.agent.tool;

import java.util.regex.Pattern;

// 웹에서 찾기. 검색어는 외부 서비스로 나가므로 모델이 지시를 어겨도 형식으로 알 수 있는 개인정보는 보내지 않음
public record SearchCall(String query) implements ToolCall {

    // 이메일, 휴대전화 번호, 주민등록번호, 카드 번호. 이름과 상세 주소는 형식이 없어 지시문으로만 막음
    private static final Pattern PERSONAL = Pattern.compile("""
        [^\\s@]+@[^\\s@]+\\.[^\\s@]+\
        |(?<!\\d)01\\d[-. ]?\\d{3,4}[-. ]?\\d{4}(?!\\d)\
        |(?<!\\d)\\d{6}-[1-8]\\d{6}(?!\\d)\
        |(?<!\\d)\\d{4}([- ])\\d{4}\\1\\d{4}\\1\\d{4}(?!\\d)""");

    public SearchCall {
        ToolCall.require(ToolCall.hasText(query), "query가 필요합니다.");
        ToolCall.require(!PERSONAL.matcher(query).find(),
            "검색어에 이메일, 전화번호, 주민등록번호, 카드 번호를 넣을 수 없습니다. 빼고 다시 찾으세요.");
    }
}
