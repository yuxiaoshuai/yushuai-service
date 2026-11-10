package com.yushuai.yushuai_service.emailcode;

/** 验证码邮件发送抽象，业务层无需感知 SMTP。 */
public interface MailSender {
    void sendCode(String email, String code);
}
