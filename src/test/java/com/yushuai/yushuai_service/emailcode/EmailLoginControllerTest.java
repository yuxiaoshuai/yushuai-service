package com.yushuai.yushuai_service.emailcode;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.config.GlobalExceptionHandler;
import com.yushuai.yushuai_service.config.JwtAuthFilter;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.service.system.EmailLoginService;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EmailLoginControllerTest {
    private static final String PATH = "/api/auth/email-login";
    private final ObjectMapper json = new ObjectMapper();
    private EmailLoginService login;
    private EmailCodeService codes;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        login = mock(EmailLoginService.class);
        codes = mock(EmailCodeService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new EmailLoginController(login), new EmailCodeController(codes))
                .setControllerAdvice(new GlobalExceptionHandler(), new EmailCodeExceptionHandler())
                .setValidator(validator).build();
    }

    @Test
    void successfulLoginReturnsTokenProfileAndNoStoreWithoutTrustingForwardedIp() throws Exception {
        when(login.login(anyString(), anyString(), anyString())).thenReturn(Map.of(
                "code", 0, "msg", "ok", "token", "controller-test-token",
                "me", Map.of("id", 41, "email", "user@example.com")));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .header("X-Forwarded-For", "198.51.100.99")
                        .content("{\"email\":\"User@Example.com\",\"code\":\"012345\"}")
                        .with(request -> { request.setRemoteAddr("192.0.2.12"); return request; }))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("code").value(0))
                .andExpect(jsonPath("msg").value("ok"))
                .andExpect(jsonPath("token").value("controller-test-token"))
                .andExpect(jsonPath("me.email").value("user@example.com"));
        verify(login).login("User@Example.com", "012345", "192.0.2.12");
        verifyNoInteractions(codes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad", "user@localhost", "user@@example.com", ".user@example.com",
            "user..test@example.com", "Name <user@example.com>", "user@example.com\r\nBcc:other@example.com"})
    void invalidEmailNeverReachesLoginService(String email) throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "code", "012345"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("code").value(400))
                .andExpect(jsonPath("msg").isString())
                .andExpect(jsonPath("token").doesNotExist());
        verifyNoInteractions(login, codes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "12345", "1234567", "abcdef", "１２３４５６", "123456\n"})
    void invalidCodeNeverReachesLoginService(String code) throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "user@example.com", "code", code))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("code").value(400))
                .andExpect(jsonPath("token").doesNotExist());
        verifyNoInteractions(login, codes);
    }

    @Test
    void missingMalformedOversizedAndNonJsonRequestsAreRejectedSafely() throws Exception {
        for (String body : new String[]{"{}", "null", "{", "[]", json.writeValueAsString(Map.of(
                "email", "a".repeat(250) + "@example.com", "code", "012345"))}) {
            mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("msg").isString())
                    .andExpect(jsonPath("token").doesNotExist());
        }
        mvc.perform(post(PATH).contentType(MediaType.TEXT_PLAIN).content("not-json"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("code").value(415));
        verifyNoInteractions(login, codes);
    }

    @Test
    void businessErrorsPreserveSafeMsgAndNeverReturnToken() throws Exception {
        when(login.login(anyString(), anyString(), anyString())).thenThrow(
                new EmailCodeException(HttpStatus.BAD_REQUEST, 40003, "该邮箱尚未绑定账号，请联系管理员"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"code\":\"012345\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("code").value(40003))
                .andExpect(jsonPath("msg").value("该邮箱尚未绑定账号，请联系管理员"))
                .andExpect(jsonPath("token").doesNotExist());
    }

    @Test
    void unexpectedFailuresHideOriginalExceptionAndSubmittedCode() throws Exception {
        when(login.login(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("sensitive-internal-details"));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"code\":\"012345\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("code").value(500))
                .andExpect(content().string(not(containsString("sensitive-internal-details"))))
                .andExpect(content().string(not(containsString("012345"))))
                .andExpect(jsonPath("token").doesNotExist());
    }

    @Test
    void standaloneVerificationEndpointKeepsOriginalContract() throws Exception {
        mvc.perform(post("/api/auth/email-code/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"code\":\"012345\"}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"code\":0,\"msg\":\"ok\"}", true));
        verify(codes).verify("user@example.com", "012345");
        verifyNoInteractions(login);
    }

    @Test
    void jwtFilterAllowsOnlyTheExactEmailLoginPost() throws Exception {
        JwtService jwt = mock(JwtService.class);
        SysUserService users = mock(SysUserService.class);
        JwtAuthFilter filter = new JwtAuthFilter(jwt, users);
        assertFilter(filter, "POST", PATH, true);
        for (String method : new String[]{"GET", "PUT", "PATCH", "DELETE"}) {
            assertFilter(filter, method, PATH, false);
        }
        for (String path : new String[]{PATH + "/", PATH + "/extra", PATH + "-other", "/api/auth/private"}) {
            assertFilter(filter, "POST", path, false);
        }
        verifyNoInteractions(jwt, users);
    }

    @Test
    void genericUserJsonCannotBindOrExposeAnEmail() throws Exception {
        User input = json.readValue("{\"userName\":\"untrusted\",\"email\":\"attacker@example.com\"}", User.class);
        assertNull(input.getEmail());
        input.setEmail("trusted@example.com");
        assertFalse(json.readTree(json.writeValueAsString(input)).has("email"));
    }

    private void assertFilter(JwtAuthFilter filter, String method, String path, boolean allowed) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean();
        filter.doFilter(request, response, (incoming, outgoing) -> reached.set(true));
        assertEquals(allowed, reached.get(), method + " " + path);
        if (!allowed) assertEquals(401, response.getStatus());
    }
}
