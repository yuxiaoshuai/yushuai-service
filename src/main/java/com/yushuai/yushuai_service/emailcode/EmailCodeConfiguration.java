package com.yushuai.yushuai_service.emailcode;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.StringUtils;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EmailCodeProperties.class)
@EnableScheduling
public class EmailCodeConfiguration {
    @Bean
    @Profile("!dev")
    public InitializingBean requireDirectMailPassword(Environment environment) {
        // ConfigurationProperties 可能保留未解析占位符，主动拒绝缺失或空密码。
        return () -> {
            if (!StringUtils.hasText(environment.getProperty("DIRECTMAIL_SMTP_PASSWORD"))) {
                throw new IllegalStateException("必须通过环境变量配置 DIRECTMAIL_SMTP_PASSWORD");
            }
        };
    }

    @Bean
    public Clock emailCodeClock() {
        return Clock.systemUTC();
    }

    @Bean
    public CodeStore emailCodeStore(EmailCodeProperties properties,
                                   ObjectProvider<StringRedisTemplate> redis,
                                   @Qualifier("emailCodeClock") Clock clock) {
        // 显式选择后端；Redis 故障时拒绝发送，防止自动降级绕过已有额度。
        return properties.getStore() == EmailCodeProperties.Store.REDIS
                ? new RedisCodeStore(redis.getObject(), properties, clock)
                : new MemoryCodeStore(properties, clock);
    }
}
