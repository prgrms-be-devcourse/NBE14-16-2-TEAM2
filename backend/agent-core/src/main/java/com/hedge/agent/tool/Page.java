package com.hedge.agent.tool;

/**
 * 읽은 페이지. 폰의 화면은 브라우저 명령 결과의 screen과 같은 모양.
 *
 * @param text      본문과 번호가 붙은 항목 목록. 공개 페이지는 본문만. 최대 20,000자
 * @param truncated 길어서 잘렸는지
 */
public record Page(String url, String title, String text, boolean truncated, boolean hasPasswordField)
        implements ToolData {
}
