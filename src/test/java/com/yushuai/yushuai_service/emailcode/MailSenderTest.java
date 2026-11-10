package com.yushuai.yushuai_service.emailcode;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MailSenderTest {
    @Test
    void smtpBuildsUtf8HtmlWithConfiguredSenderAndExpiry() throws Exception {
        JavaMailSender smtp = mock(JavaMailSender.class);
        Session session = Session.getInstance(new Properties());
        MimeMessage message = new MimeMessage(session);
        when(smtp.createMimeMessage()).thenReturn(message);

        EmailCodeProperties properties = new EmailCodeProperties();
        properties.setTtl(Duration.ofMinutes(7));
        new SmtpMailSender(smtp, properties).sendCode("user@example.com", "012345");

        verify(smtp).send(message);
        // 按真实 MIME 邮件编码、序列化并重新解析，验证中文 personal 和主题不会乱码。
        message.saveChanges();
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        message.writeTo(wire);
        MimeMessage received = new MimeMessage(session, new ByteArrayInputStream(wire.toByteArray()));
        InternetAddress from = (InternetAddress) received.getFrom()[0];
        assertEquals("verify@chat.yushuai.online", from.getAddress());
        assertEquals("于舒爱", from.getPersonal());
        assertEquals("【于舒爱】您的注册验证码，7 分钟内有效", received.getSubject());
        assertEquals("user@example.com", ((InternetAddress) received.getRecipients(Message.RecipientType.TO)[0]).getAddress());
        String html = (String) received.getContent();
        assertTrue(html.contains("012345"));
        assertTrue(html.contains("7 分钟"));
        assertFalse(html.contains("5 分钟"));
        assertTrue(html.contains("于舒爱"));
        assertTrue(html.contains("yushuai.online"));
        assertTrue(html.contains("href=\"https://yushuai.online\""));
        assertFalse(html.contains("chat.yushuai.online"));
        assertTrue(html.contains("如非本人操作请忽略本邮件"));
        assertFalse(html.contains("<img"));
        assertFalse(html.contains("<link"));
        assertTrue(received.getDataHandler().getContentType().contains("text/html"));
        assertTrue(received.getDataHandler().getContentType().contains("UTF-8"));
    }

    @Test
    void devProfileSelectsOnlyMockAndLogsNoCode() {
        JavaMailSender smtp = mock(JavaMailSender.class);
        Logger logger = (Logger) LoggerFactory.getLogger(MockMailSender.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (AnnotationConfigApplicationContext context = context("dev", smtp)) {
            assertEquals(1, context.getBeansOfType(MailSender.class).size());
            assertInstanceOf(MockMailSender.class, context.getBean(MailSender.class));
            context.getBean(MailSender.class).sendCode("user@example.com", "012345");
            assertTrue(appender.list.stream().anyMatch(event -> event.getFormattedMessage().contains("user@example.com")));
            assertTrue(appender.list.stream().noneMatch(event -> event.getFormattedMessage().contains("012345")));
            verifyNoInteractions(smtp);
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void productionProfileSelectsOnlySmtp() {
        try (AnnotationConfigApplicationContext context = context("prod", mock(JavaMailSender.class))) {
            assertEquals(1, context.getBeansOfType(MailSender.class).size());
            assertInstanceOf(SmtpMailSender.class, context.getBean(MailSender.class));
        }
    }

    private AnnotationConfigApplicationContext context(String profile, JavaMailSender smtp) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles(profile);
        context.registerBean(EmailCodeProperties.class, EmailCodeProperties::new);
        context.registerBean(JavaMailSender.class, () -> smtp);
        context.register(SmtpMailSender.class, MockMailSender.class);
        context.refresh();
        return context;
    }
}
