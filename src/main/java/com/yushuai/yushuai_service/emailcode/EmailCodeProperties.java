package com.yushuai.yushuai_service.emailcode;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.time.ZoneId;

/** SMTP 密码由 spring.mail 管理，这里只放验证码业务配置。 */
@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "yushuai.email-code")
public class EmailCodeProperties {
    public enum Store { MEMORY, REDIS }

    @NotNull
    private Store store = Store.MEMORY;
    @NotNull
    private Duration ttl = Duration.ofMinutes(5);
    @NotNull
    private Duration cooldown = Duration.ofSeconds(60);
    @Min(1)
    private int dailyLimit = 5;
    @Min(1)
    private int maxVerifyAttempts = 5;
    @NotNull
    private ZoneId zone = ZoneId.of("Asia/Shanghai");
    @NotBlank
    @Email
    private String fromAddress = "verify@chat.yushuai.online";
    @AssertTrue(message = "验证码有效期和发送间隔必须为正毫秒数")
    public boolean isDurationValid() {
        return ttl != null && cooldown != null && ttl.toMillis() > 0 && cooldown.toMillis() > 0;
    }
}
