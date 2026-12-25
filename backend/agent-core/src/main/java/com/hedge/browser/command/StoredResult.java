package com.hedge.browser.command;

/**
 * browser_commands.result.
 *
 * @param digest 폰이 보낸 원문의 해시. 화면 글을 지운 뒤에도 같은 결과의 재전송인지 구분
 * @param late   만료, 취소된 뒤에 온 결과. 반영됐는지 확인할 때만 사용
 */
public record StoredResult(String digest, boolean late, CommandResult result) {
}
