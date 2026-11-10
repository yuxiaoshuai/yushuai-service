package com.yushuai.yushuai_service.emailcode;

import com.yushuai.yushuai_service.config.JwtProperties;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.mapper.system.SysUserMapper;
import com.yushuai.yushuai_service.service.system.EmailLoginService;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.LoginResultService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real one-time code store and JWT signing; no database or outbound email. */
class EmailLoginServiceTest {
    private static final String EMAIL = "user@example.com";
    private final AtomicReference<String> deliveredCode = new AtomicReference<>();
    private EmailCodeService codes;
    private SysUserMapper users;
    private JwtService jwt;
    private EmailLoginService login;
    private User account;

    @BeforeEach
    void setUp() {
        codes = new EmailCodeService(new MemoryCodeStore(new EmailCodeProperties(), Clock.systemUTC()),
                (recipient, code) -> deliveredCode.set(code));
        users = mock(SysUserMapper.class);
        JwtProperties properties = new JwtProperties();
        byte[] secret = new byte[48];
        new SecureRandom().nextBytes(secret);
        properties.setSecret(Base64.getEncoder().encodeToString(secret));
        jwt = new JwtService(properties);
        login = new EmailLoginService(codes, users, new LoginResultService(jwt));

        account = new User();
        account.setId(41);
        account.setUserName("existing-account");
        account.setEmail(EMAIL);
        account.setNickName("测试用户");
        account.setStatus(1);
        account.setIsDeleted(0);
        account.setAvatarUrl("");
        account.setRegisterSource("phone_password");
        when(users.selectByEmailForUpdate(EMAIL)).thenReturn(account);
        when(users.updateById(any(User.class))).thenReturn(1);
        codes.send(EMAIL);
    }

    @Test
    void successfulLoginRedeemsCodeAndIssuesExistingAccountJwtAndProfile() {
        Map<String, Object> result = login.login("USER@EXAMPLE.COM", deliveredCode.get(), "192.0.2.12");
        assertEquals(0, result.get("code"));
        assertEquals("ok", result.get("msg"));
        String token = (String) result.get("token");
        assertEquals(41, jwt.getUserId(token));
        Map<?, ?> profile = (Map<?, ?>) result.get("me");
        assertEquals(41, profile.get("id"));
        assertEquals(EMAIL, profile.get("email"));
        assertEquals("测试用户", profile.get("nickName"));
        assertFalse(profile.containsKey("passwordHash"));
        assertNotNull(account.getLastLoginTime());
        assertEquals("192.0.2.12", account.getLastLoginIp());
        verify(users).selectByEmailForUpdate(EMAIL);
        verify(users).updateById(any(User.class));
        verify(users, never()).insert(any(User.class));

        EmailCodeException replay = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(40002, replay.getCode());
        verify(users, times(1)).selectByEmailForUpdate(anyString());
    }

    @Test
    void unknownMailboxCannotCreateAnAccountAndConsumedCodeCannotBeReused() {
        when(users.selectByEmailForUpdate(EMAIL)).thenReturn(null);
        EmailCodeException rejected = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(HttpStatus.BAD_REQUEST, rejected.getStatus());
        assertEquals(40003, rejected.getCode());
        assertEquals("该邮箱尚未绑定账号，请联系管理员", rejected.getMessage());
        verify(users, never()).insert(any(User.class));
        verify(users, never()).updateById(any(User.class));
        EmailCodeException replay = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(40002, replay.getCode());
    }

    @ParameterizedTest
    @CsvSource({"0,0", "1,1", "0,1"})
    void disabledOrDeletedAccountCannotLoginOrBeRecreated(int status, int deleted) {
        account.setStatus(status);
        account.setIsDeleted(deleted);
        EmailCodeException rejected = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(HttpStatus.FORBIDDEN, rejected.getStatus());
        assertEquals(40301, rejected.getCode());
        verify(users, never()).insert(any(User.class));
        verify(users, never()).updateById(any(User.class));
    }

    @Test
    void invalidCodeCannotProbeAccountsAndCorrectCodeCanStillLogin() {
        String wrong = deliveredCode.get().equals("000000") ? "000001" : "000000";
        EmailCodeException rejected = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, wrong, "192.0.2.12"));
        assertEquals(40002, rejected.getCode());
        verifyNoInteractions(users);
        assertEquals(0, login.login(EMAIL, deliveredCode.get(), "192.0.2.12").get("code"));
    }

    @Test
    void verificationEndpointConsumptionCannotThenBeUsedForLogin() {
        codes.verify(EMAIL, deliveredCode.get());
        EmailCodeException rejected = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(40002, rejected.getCode());
        verifyNoInteractions(users);
    }

    @Test
    void concurrentRedemptionsIssueOnlyOneLoginResult() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        String submittedCode = deliveredCode.get();
        List<Future<Boolean>> attempts = new ArrayList<>();
        try {
            for (int index = 0; index < 8; index++) {
                attempts.add(workers.submit(() -> {
                    start.await();
                    try {
                        return Integer.valueOf(0).equals(login.login(EMAIL, submittedCode, "192.0.2.12").get("code"));
                    } catch (EmailCodeException rejected) {
                        if (rejected.getCode() != 40002) throw rejected;
                        return false;
                    }
                }));
            }
            start.countDown();
            int successes = 0;
            for (Future<Boolean> attempt : attempts) if (attempt.get(5, TimeUnit.SECONDS)) successes++;
            assertEquals(1, successes);
            verify(users, times(1)).selectByEmailForUpdate(EMAIL);
            verify(users, times(1)).updateById(any(User.class));
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void databaseUpdateFailureDoesNotIssueLoginOrRestoreRedeemedCode() {
        when(users.updateById(any(User.class))).thenReturn(0);
        EmailCodeException rejected = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, rejected.getStatus());
        EmailCodeException replay = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(40002, replay.getCode());
        verify(users, times(1)).updateById(any(User.class));
    }

    @Test
    void signingFailureDoesNotRestoreRedeemedCode() {
        login = new EmailLoginService(codes, users,
                new LoginResultService(new JwtService(new JwtProperties())));
        assertThrows(RuntimeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        EmailCodeException replay = assertThrows(EmailCodeException.class,
                () -> login.login(EMAIL, deliveredCode.get(), "192.0.2.12"));
        assertEquals(40002, replay.getCode());
        verify(users, times(1)).selectByEmailForUpdate(EMAIL);
    }
}
