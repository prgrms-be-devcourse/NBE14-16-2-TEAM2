package com.hedge.browser.command;

// 승인한 제출 대상. 폼의 전송 주소와 방식, 화면에 보이는 대상 이름
public record SubmissionTarget(String actionUrl, String method, String contextLabel) {
}
