package com.yushuai.yushuai_service.emailcode;

import org.springframework.web.util.HtmlUtils;

import java.util.Locale;

/** 统一品牌信息及验证码邮件展示，不涉及发送、存储与限流。 */
public final class EmailCodeMailTemplate {
    public static final String SITE_NAME = "于舒爱";
    public static final String SITE_DOMAIN = "yushuai.online";
    public static final String SITE_URL = "https://" + SITE_DOMAIN;
    private static final int COPYRIGHT_YEAR = 2026;

    private EmailCodeMailTemplate() {
    }

    public static String buildVerifyCodeSubject(int expireMinutes) {
        return String.format(Locale.ROOT, "【%s】您的注册验证码，%d 分钟内有效", SITE_NAME, expireMinutes);
    }

    /** 验证码先转义，再填入内联样式模板，兼容桌面与移动邮件客户端。 */
    public static String buildVerifyCodeHtml(String code, int expireMinutes) {
        return String.format(Locale.ROOT, """
                <!doctype html>
                <html lang="zh-CN">
                  <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%1$s 账号验证</title>
                  </head>
                  <body style="margin:0;padding:0;background-color:#F3F4F6;font-family:Arial,'Microsoft YaHei',sans-serif;font-size:15px;line-height:1.8;color:#374151">
                    <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" style="width:100%%;border-collapse:collapse">
                      <tr>
                        <td align="center" style="padding:24px 12px">
                          <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" style="width:100%%;max-width:480px;border:1px solid #E5E7EB;border-radius:8px;background-color:#FFFFFF">
                            <tr>
                              <td style="padding:24px;border-bottom:1px solid #E5E7EB">
                                <h1 style="margin:0;color:#4F46E5;font-size:24px;font-weight:bold;line-height:1.5">%1$s</h1>
                                <p style="margin:4px 0 0;font-size:14px"><a href="%6$s" style="color:#4F46E5;text-decoration:underline">%2$s</a></p>
                              </td>
                            </tr>
                            <tr>
                              <td style="padding:24px">
                                <p style="margin:0 0 16px">您正在注册/验证 %1$s（%2$s）账号</p>
                                <p style="margin:0 0 12px">请在操作页面输入以下邮箱验证码：</p>
                                <div style="padding:16px 12px;border-radius:6px;background-color:#EEF2FF;text-align:center;color:#4F46E5;font-size:30px;font-weight:bold;letter-spacing:6px;line-height:1.5;word-break:break-all">%3$s</div>
                                <p style="margin:20px 0 0">验证码在 <strong>%4$d 分钟</strong>内有效，请及时使用，请勿透露给他人。</p>
                                <p style="margin:12px 0 0;color:#6B7280">如非本人操作请忽略本邮件。</p>
                              </td>
                            </tr>
                            <tr>
                              <td style="padding:16px 24px;border-top:1px solid #E5E7EB;color:#6B7280;font-size:12px">
                                <p style="margin:0">本邮件由系统自动发送，请勿回复。</p>
                                <p style="margin:4px 0 0">© %5$d %1$s %2$s</p>
                              </td>
                            </tr>
                          </table>
                        </td>
                      </tr>
                    </table>
                  </body>
                </html>
                """, HtmlUtils.htmlEscape(SITE_NAME), HtmlUtils.htmlEscape(SITE_DOMAIN),
                HtmlUtils.htmlEscape(code), expireMinutes, COPYRIGHT_YEAR, HtmlUtils.htmlEscape(SITE_URL));
    }
}
