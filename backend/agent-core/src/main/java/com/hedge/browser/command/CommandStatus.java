package com.hedge.browser.command;

// DONE은 명령 수행 성공이지 작업 완료가 아님
public enum CommandStatus { PENDING, SENT, DONE, FAILED, TIMEOUT, CANCELED }
