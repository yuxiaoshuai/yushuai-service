package com.yushuai.yushuai_service.emailcode;

import org.springframework.http.HttpStatus;

/** 仅携带可安全返回前端的业务错误。 */
public class EmailCodeException extends RuntimeException {
    private final HttpStatus status;
    private final int code;

    public EmailCodeException(HttpStatus status, int code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public int getCode() {
        return code;
    }
}
