package com.yushuai.yushuai_service.emailcode;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.yushuai.yushuai_service.config.GlobalExceptionHandler;
import com.yushuai.yushuai_service.config.JwtAuthFilter;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 真实 Controller → Service → 内存存储 + JWT 过滤器，邮件边界捕获验证码而不真实发信。 */
class EmailCodeFlowTest {
    private EmailCodeTestClock clock;
    private MemoryCodeStore store;
    private MailSender sender;
    private EmailCodeService service;
    private AtomicReference<String> receivedCode;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        clock = new EmailCodeTestClock("2026-11-10T04:00:00Z");
        store = new MemoryCodeStore(new EmailCodeProperties(), clock);
        sender = mock(MailSender.class);
        receivedCode = new AtomicReference<>();
        doAnswer(invocation -> { receivedCode.set(invocation.getArgument(1)); return null; })
                .when(sender).sendCode(anyString(), anyString());
        service = new EmailCodeService(store, sender);
        mvc = MockMvcBuilders.standaloneSetup(new EmailCodeController(service))
                .setControllerAdvice(new EmailCodeExceptionHandler(), new GlobalExceptionHandler())
                .addFilters(new JwtAuthFilter(mock(JwtService.class), mock(SysUserService.class)))
                .build();
    }

    @Test
    void anonymousSendAndOneTimeVerificationHaveUniformResponses() throws Exception {
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"User@Example.COM\"}"))
                .andExpect(status().isOk()).andExpect(content().json("{\"code\":0,\"msg\":\"ok\"}", true));
        assertTrue(receivedCode.get().matches("[0-9]{6}"));
        verify(sender).sendCode(eq("user@example.com"), eq(receivedCode.get()));
        String body = "{\"email\":\"user@example.com\",\"code\":\"" + receivedCode.get() + "\"}";
        mvc.perform(post("/api/auth/email-code/verify").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(content().json("{\"code\":0,\"msg\":\"ok\"}", true));
        mvc.perform(post("/api/auth/email-code/verify").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("msg").value("验证码错误或已过期"));
    }

    @Test
    void aliasesShareCooldownAndDailyLimitAndExpiredCodeFails() throws Exception {
        service.send("User@Example.com");
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.COM\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("code").value(42901))
                .andExpect(jsonPath("msg").value("发送过于频繁，请稍后再试"));
        for (int i = 0; i < 4; i++) {
            clock.advance(Duration.ofMinutes(1));
            service.send("user@example.com");
        }
        clock.advance(Duration.ofMinutes(5));
        EmailCodeException expired = assertThrows(EmailCodeException.class,
                () -> service.verify("user@example.com", receivedCode.get()));
        assertEquals(40002, expired.getCode());
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\"}"))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("code").value(42902));
    }

    @Test
    void smtpFailureDoesNotExposeSecretsAndInvalidatesCodeWhileKeepingCooldown() throws Exception {
        String smtpSecret = "test-smtp-password-never-log";
        doAnswer(invocation -> {
            receivedCode.set(invocation.getArgument(1));
            throw new MailSendException("unsafe message: " + receivedCode.get() + " " + smtpSecret);
        }).when(sender).sendCode(anyString(), anyString());
        Logger logger = (Logger) LoggerFactory.getLogger(EmailCodeService.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"user@example.com\"}"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().json("{\"code\":50301,\"msg\":\"邮件发送失败，请稍后再试\"}", true));
            assertFalse(logs.list.isEmpty());
            assertTrue(logs.list.get(0).getFormattedMessage().contains("user@example.com"));
            for (ILoggingEvent event : logs.list) {
                assertFalse(event.getFormattedMessage().contains(smtpSecret));
                assertFalse(event.getFormattedMessage().contains(receivedCode.get()));
                assertNull(event.getThrowableProxy());
            }
            assertEquals(40002, assertThrows(EmailCodeException.class,
                    () -> service.verify("user@example.com", receivedCode.get())).getCode());
            assertEquals(42901, assertThrows(EmailCodeException.class,
                    () -> service.send("USER@example.com")).getCode());
        } finally {
            logger.detachAppender(logs);
            logs.stop();
        }
    }

    @Test
    void redisFailureRejectsOperationWithoutSendingOrFallingBack() {
        CodeStore brokenStore = mock(CodeStore.class);
        when(brokenStore.reserve(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("unsafe storage details"));
        when(brokenStore.consume(anyString(), anyString()))
                .thenThrow(new IllegalStateException("unsafe storage details"));
        EmailCodeService broken = new EmailCodeService(brokenStore, sender);
        assertEquals(50302, assertThrows(EmailCodeException.class, () -> broken.send("user@example.com")).getCode());
        assertEquals(50302, assertThrows(EmailCodeException.class,
                () -> broken.verify("user@example.com", "123456")).getCode());
        verifyNoInteractions(sender);
    }
}
