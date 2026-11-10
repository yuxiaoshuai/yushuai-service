package com.yushuai.yushuai_service.online.integration;

import com.yushuai.yushuai_service.config.CorsConfig;
import com.yushuai.yushuai_service.config.JwtAuthFilter;
import com.yushuai.yushuai_service.config.JwtProperties;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.mapper.system.SysUserMapper;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.online.identity.OnlineIdentityService;
import com.yushuai.yushuai_service.online.identity.OnlineSessionController;
import com.yushuai.yushuai_service.online.transport.OnlineWebSocketConfig;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.mail.MailSenderAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.SecureRandom;
import java.util.Base64;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Only the real online stack is imported: no application scanning, database or schema initializer. */
@TestComponent
@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, MailSenderAutoConfiguration.class})
@EnableConfigurationProperties(OnlineProperties.class)
@Import({OnlineIdentityService.class, OnlineSessionController.class, OnlineWebSocketConfig.class,
        CorsConfig.class, JwtAuthFilter.class, OnlineTestApplication.ProtectedApi.class})
public class OnlineTestApplication {
    // Spring injects ServiceImpl.baseMapper even on a Mockito service. Keep that dependency inert.
    @Bean
    public SysUserMapper sysUserMapper() { return mock(SysUserMapper.class); }

    @Bean
    public JwtService jwtService() {
        JwtProperties properties = new JwtProperties();
        byte[] key = new byte[48];
        new SecureRandom().nextBytes(key);
        properties.setSecret(Base64.getEncoder().encodeToString(key));
        properties.setExpireSeconds(300);
        return new JwtService(properties);
    }

    @Bean
    public SysUserService sysUserService() {
        SysUserService service = mock(SysUserService.class);
        when(service.getById(17)).thenReturn(testUser(17, 1));
        when(service.getById(18)).thenReturn(testUser(18, 0));
        return service;
    }

    public static User testUser(int id, int status) {
        User user = new User();
        user.setId(id);
        user.setStatus(status);
        user.setIsDeleted(0);
        user.setUserName("private-test-account");
        user.setNickName("private-test-nickname");
        user.setPhone("test-phone-never-broadcast");
        return user;
    }

    @TestComponent
    @RestController
    public static class ProtectedApi {
        @GetMapping("/api/online/private-check")
        public String protectedEndpoint() { return "authenticated"; }
    }
}
