package com.yushuai.yushuai_service.emailcode;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class EmailCodeMailTemplateTest {
    @Test
    void brandContextAndFooterAreReadableWithoutExternalResources() {
        assertEquals("【于舒爱】您的注册验证码，5 分钟内有效",
                EmailCodeMailTemplate.buildVerifyCodeSubject(5));
        String html = EmailCodeMailTemplate.buildVerifyCodeHtml("000187", 5);
        String text = html.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ");
        assertTrue(html.contains("您正在注册/验证 于舒爱（yushuai.online）账号"));
        assertTrue(text.contains("000187"));
        assertTrue(text.contains("5 分钟内有效"));
        assertTrue(text.contains("请勿透露"));
        assertTrue(text.contains("如非本人操作请忽略本邮件"));
        assertTrue(text.contains("自动发送"));
        assertTrue(text.contains("请勿回复"));
        assertTrue(text.contains("© 2026"));
        assertTrue(text.contains("于舒爱"));
        assertTrue(html.contains("© 2026 于舒爱 yushuai.online"));
        assertFalse(html.contains("chat.yushuai.online"));
        assertEquals("yushuai.online", EmailCodeMailTemplate.SITE_DOMAIN);
        assertEquals("https://yushuai.online", EmailCodeMailTemplate.SITE_URL);
        // 全文只有品牌区的一处链接；正文与版权域名保持纯文本。
        Matcher links = Pattern.compile("<a\\b([^>]*)>(.*?)</a>", Pattern.DOTALL).matcher(html);
        assertTrue(links.find());
        assertTrue(links.group(1).contains("href=\"https://yushuai.online\""));
        assertTrue(links.group(1).contains("color:#4F46E5"));
        assertTrue(links.group(1).contains("text-decoration:underline"));
        assertEquals("yushuai.online", links.group(2));
        assertTrue(links.end() < html.indexOf("您正在注册/验证"));
        assertFalse(links.find());
        assertTrue(html.matches("(?s).*max-width\\s*:\\s*480px.*"));
        assertTrue(html.matches("(?s).*font-size\\s*:\\s*30px.*"));
        assertTrue(html.matches("(?s).*font-weight\\s*:\\s*(?:bold|[7-9]00).*"));
        assertTrue(html.matches("(?s).*letter-spacing\\s*:\\s*6px.*"));
        String lower = html.toLowerCase(Locale.ROOT);
        assertFalse(lower.matches("(?s).*<(?:img|link|script|iframe|object|embed)\\b.*"));
        assertFalse(lower.contains("http://"));
        assertFalse(lower.contains("@import"));
        assertFalse(lower.contains("url("));
    }

    @Test
    void codeAndExpiryAreTakenFromParameters() {
        String html = EmailCodeMailTemplate.buildVerifyCodeHtml("654321", 7);
        String text = html.replaceAll("<[^>]+>", "").replaceAll("\\s+", " ");
        assertEquals("【于舒爱】您的注册验证码，7 分钟内有效",
                EmailCodeMailTemplate.buildVerifyCodeSubject(7));
        assertTrue(text.contains("654321"));
        assertTrue(text.contains("7 分钟内有效"));
        assertFalse(text.contains("5 分钟"));
    }

    @Test
    void untrustedCodeCannotInjectHtml() {
        String html = EmailCodeMailTemplate.buildVerifyCodeHtml("<script>alert('x')</script>&", 5);
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("&lt;/script&gt;"));
        assertTrue(html.contains("&amp;"));
    }
}
