package com.yushuai.yushuai_service.emailcode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/** 编排限流、发信与一次性校验；接口和日志均不输出验证码。 */
@Service
public class EmailCodeService {
    public static final String EMAIL_PATTERN = "^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$";
    private static final Logger log = LoggerFactory.getLogger(EmailCodeService.class);
    private final CodeStore store;
    private final MailSender mailSender;
    private final SecureRandom random = new SecureRandom();

    public EmailCodeService(CodeStore store, MailSender mailSender) {
        this.store = store;
        this.mailSender = mailSender;
    }

    public void send(String email) {
        String recipient = normalize(email);
        String emailKey = digest(recipient);
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        String reservation = UUID.randomUUID().toString();
        CodeStore.SendResult decision;
        try {
            decision = store.reserve(emailKey, digest(recipient + ":" + code), reservation);
        } catch (RuntimeException ex) {
            throw storageFailure(recipient, ex);
        }
        if (decision == CodeStore.SendResult.TOO_FREQUENT) {
            throw new EmailCodeException(HttpStatus.TOO_MANY_REQUESTS, 42901, "发送过于频繁，请稍后再试");
        }
        if (decision == CodeStore.SendResult.DAILY_LIMIT) {
            throw new EmailCodeException(HttpStatus.TOO_MANY_REQUESTS, 42902, "今日验证码发送次数已达上限，请明天再试");
        }
        try {
            mailSender.sendCode(recipient, code);
        } catch (RuntimeException ex) {
            // MailException 可能携带整封邮件，禁止记录原始 message、异常对象或堆栈。
            String reason = ex instanceof MailAuthenticationException ? "SMTP认证失败"
                    : ex instanceof MailException ? "SMTP连接或邮件投递失败" : "邮件发送器异常";
            log.error("邮箱验证码发送失败 recipient={} errorType={} reason={}",
                    recipient, ex.getClass().getSimpleName(), reason);
            try {
                store.invalidate(emailKey, reservation);
            } catch (RuntimeException cleanupFailure) {
                log.error("邮箱验证码清理失败 recipient={} errorType={}",
                        recipient, cleanupFailure.getClass().getSimpleName());
            }
            throw new EmailCodeException(HttpStatus.SERVICE_UNAVAILABLE, 50301, "邮件发送失败，请稍后再试");
        }
    }

    public void verify(String email, String code) {
        String recipient = normalize(email);
        if (code == null || !code.matches("[0-9]{6}")) {
            throw new EmailCodeException(HttpStatus.BAD_REQUEST, 40001, "验证码必须为6位数字");
        }
        boolean matched;
        try {
            matched = store.consume(digest(recipient), digest(recipient + ":" + code));
        } catch (RuntimeException ex) {
            throw storageFailure(recipient, ex);
        }
        if (!matched) {
            throw new EmailCodeException(HttpStatus.BAD_REQUEST, 40002, "验证码错误或已过期");
        }
    }

    private EmailCodeException storageFailure(String recipient, RuntimeException ex) {
        log.error("邮箱验证码存储不可用 recipient={} errorType={}", recipient, ex.getClass().getSimpleName());
        return new EmailCodeException(HttpStatus.SERVICE_UNAVAILABLE, 50302, "验证码服务暂不可用，请稍后再试");
    }

    private String normalize(String email) {
        if (email == null || email.length() > 254 || email.indexOf('@') > 64
                || !email.matches(EMAIL_PATTERN)) {
            throw new EmailCodeException(HttpStatus.BAD_REQUEST, 40001, "邮箱格式不正确");
        }
        // 同一邮箱的大小写形式共享发送窗口与额度。
        return email.toLowerCase(Locale.ROOT);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
