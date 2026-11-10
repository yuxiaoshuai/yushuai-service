package com.yushuai.yushuai_service.emailcode;

/** 接口统一响应，任何场景均不返回验证码。 */
public record EmailCodeResponse(int code, String msg) {
    public static EmailCodeResponse ok() {
        return new EmailCodeResponse(0, "ok");
    }
}
