package com.yushuai.yushuai_service.emailcode;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 使用实际 application.yml 验证装配，不连接 SMTP、Redis 或数据库。 */
class EmailCodeConfigurationTest {
    @Test
    void devStartsWithoutSmtpPasswordAndUsesOnlyMockAndMemory() {
        runner("dev").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MailSender.class).hasSingleBean(CodeStore.class);
            assertThat(context.getBean(MailSender.class)).isInstanceOf(MockMailSender.class);
            assertThat(context.getBean(CodeStore.class)).isInstanceOf(MemoryCodeStore.class);
            assertThat(context).doesNotHaveBean(JavaMailSender.class);
            assertThat(context.getEnvironment().containsProperty("DIRECTMAIL_SMTP_PASSWORD")).isFalse();
            verify(context.getBean(RedisConnectionFactory.class), never()).getConnection();
        });
    }

    @Test
    void productionBindsDirectMailSslAndTimeoutSettingsFromRealYaml() {
        runner("prod").withPropertyValues("DIRECTMAIL_SMTP_PASSWORD=test-only").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MailSender.class).hasSingleBean(JavaMailSender.class);
            assertThat(context.getBean(MailSender.class)).isInstanceOf(SmtpMailSender.class);
            JavaMailSenderImpl smtp = context.getBean(JavaMailSenderImpl.class);
            assertThat(smtp.getHost()).isEqualTo("smtpdm.aliyun.com");
            assertThat(smtp.getPort()).isEqualTo(465);
            assertThat(smtp.getProtocol()).isEqualTo("smtp");
            assertThat(smtp.getUsername()).isEqualTo("verify@chat.yushuai.online");
            assertThat(smtp.getPassword()).isEqualTo("test-only");
            assertThat(smtp.getDefaultEncoding()).isEqualTo(StandardCharsets.UTF_8.name());
            Properties settings = smtp.getJavaMailProperties();
            assertThat(settings.getProperty("mail.smtp.auth")).isEqualTo("true");
            assertThat(settings.getProperty("mail.smtp.ssl.enable")).isEqualTo("true");
            assertThat(settings.getProperty("mail.smtp.ssl.checkserveridentity")).isEqualTo("true");
            assertThat(settings.getProperty("mail.smtp.starttls.enable")).isEqualTo("false");
            assertThat(settings.getProperty("mail.smtp.connectiontimeout")).isEqualTo("5000");
            assertThat(settings.getProperty("mail.smtp.timeout")).isEqualTo("5000");
            assertThat(settings.getProperty("mail.smtp.writetimeout")).isEqualTo("5000");
            assertThat(settings.getProperty("mail.debug")).isEqualTo("false");
            assertThat(context.getEnvironment().getProperty("spring.mail.test-connection")).isEqualTo("false");
            verify(context.getBean(RedisConnectionFactory.class), never()).getConnection();
        });
    }

    @Test
    void productionRefusesToStartWhenRequiredSmtpPasswordIsAbsent() {
        runner("prod").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("DIRECTMAIL_SMTP_PASSWORD");
        });
    }

    @Test
    void smtpLocalUsesRealMailWithPublicDatabaseConfigAndSkipsStartupSql() {
        runner("smtp-local").withPropertyValues("DIRECTMAIL_SMTP_PASSWORD=test-only").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MailSender.class).hasSingleBean(JavaMailSender.class);
            assertThat(context.getBean(MailSender.class)).isInstanceOf(SmtpMailSender.class);
            assertThat(context).doesNotHaveBean(MockMailSender.class).doesNotHaveBean(DataSource.class);
            assertThat(context.getBean(CodeStore.class)).isInstanceOf(MemoryCodeStore.class);
            assertThat(context.getEnvironment().getActiveProfiles()).containsExactly("smtp-local");
            // 导入 dev 配置仅复用公网数据库地址，不激活 dev，避免误选 Mock 发信器。
            assertThat(context.getEnvironment().getProperty("spring.datasource.url"))
                    .contains("sql.tencentcdb.com:22773/").doesNotContain("172.17.");
            assertThat(context.getEnvironment().getProperty("yushuai.blog.schema-auto-init", Boolean.class)).isFalse();
            assertThat(context.getEnvironment().getProperty("yushuai.ai.schema-auto-init", Boolean.class)).isFalse();
            assertThat(context.getEnvironment().getProperty("server.address")).isEqualTo("127.0.0.1");
            JavaMailSenderImpl smtp = context.getBean(JavaMailSenderImpl.class);
            assertThat(smtp.getHost()).isEqualTo("smtpdm.aliyun.com");
            assertThat(smtp.getPort()).isEqualTo(465);
            assertThat(smtp.getPassword()).isEqualTo("test-only");
            assertThat(context.getEnvironment().getProperty("spring.mail.test-connection", Boolean.class)).isFalse();
            verify(context.getBean(RedisConnectionFactory.class), never()).getConnection();
        });
    }

    @Test
    void smtpLocalStillRequiresSmtpPassword() {
        runner("smtp-local").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("DIRECTMAIL_SMTP_PASSWORD");
        });
    }

    @Test
    void explicitRedisSettingSelectsRedisStoreWithoutConnecting() {
        runner("dev").withPropertyValues("EMAIL_CODE_STORE=redis").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(CodeStore.class);
            assertThat(context.getBean(CodeStore.class)).isInstanceOf(RedisCodeStore.class);
            verify(context.getBean(RedisConnectionFactory.class), never()).getConnection();
        });
    }

    private ApplicationContextRunner runner(String profile) {
        return new ApplicationContextRunner()
                // 隔离宿主环境变量和 -D 配置，确保缺少密码用例不受本机凭据影响。
                .withInitializer(context -> {
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                    context.getEnvironment().getPropertySources()
                            .remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                })
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration.class,
                        RedisAutoConfiguration.class, ValidationAutoConfiguration.class))
                .withUserConfiguration(Module.class)
                .withBean(RedisConnectionFactory.class, () -> mock(RedisConnectionFactory.class))
                .withPropertyValues("spring.config.location=classpath:/application.yml",
                        "spring.profiles.active=" + profile);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import({EmailCodeConfiguration.class, SmtpMailSender.class, MockMailSender.class})
    static class Module {
    }
}
