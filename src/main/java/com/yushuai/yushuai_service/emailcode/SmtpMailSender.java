package com.yushuai.yushuai_service.emailcode;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.springframework.context.annotation.Profile;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

/** 非 dev 环境通过配置好的 DirectMail SSL SMTP 通道发信。 */
@Component
@Profile("!dev")
public class SmtpMailSender implements MailSender {
    private final JavaMailSender javaMailSender;
    private final EmailCodeProperties properties;

    public SmtpMailSender(JavaMailSender javaMailSender, EmailCodeProperties properties) {
        this.javaMailSender = javaMailSender;
        this.properties = properties;
    }

    @Override
    public void sendCode(String email, String code) {
        MimeMessage message = javaMailSender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            helper.setFrom(new InternetAddress(properties.getFromAddress(),
                    EmailCodeMailTemplate.SITE_NAME, StandardCharsets.UTF_8.name()));
            helper.setTo(email);
            int expireMinutes = Math.toIntExact(properties.getTtl().toMinutes());
            helper.setSubject(EmailCodeMailTemplate.buildVerifyCodeSubject(expireMinutes));
            helper.setText(EmailCodeMailTemplate.buildVerifyCodeHtml(code, expireMinutes), true);
        } catch (MessagingException | UnsupportedEncodingException ex) {
            throw new MailPreparationException("验证码邮件构建失败", ex);
        }
        // 统一由业务层处理发送失败，避免原始邮件异常中的正文进入日志。
        javaMailSender.send(message);
    }
}
