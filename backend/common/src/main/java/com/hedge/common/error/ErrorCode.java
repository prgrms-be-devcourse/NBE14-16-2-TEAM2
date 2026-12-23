package com.hedge.common.error;

// 기능별 enum으로 구현. 예: TaskErrorCode, AuthErrorCode
public interface ErrorCode {

    int getStatus(); // HttpStatus 대신 int. common이 웹 라이브러리에 의존하지 않게 하기 위함

    String getCode();

    String getMessage();
}
