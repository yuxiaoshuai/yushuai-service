package com.yushuai.yushuai_service.emailcode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 本地开发不发信，也不向日志输出验证码。 */
@Component
@Profile("dev")
public class MockMailSender implements MailSender {
    private static final Logger log = LoggerFactory.getLogger(MockMailSender.class);

    @Override
    public void sendCode(String email, String code) {
        log.info("开发环境模拟发送验证码邮件，收件邮箱={}", email);
    }
}
