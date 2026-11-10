package com.yushuai.yushuai_service.emailcode;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.config.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EmailCodeControllerTest {
    private final ObjectMapper json = new ObjectMapper();
    private EmailCodeService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(EmailCodeService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new EmailCodeController(service))
                .setControllerAdvice(new GlobalExceptionHandler(), new EmailCodeExceptionHandler())
                .setValidator(validator).build();
    }

    @Test
    void sendReturnsOnlyUnifiedSuccessBody() throws Exception {
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "user+test@example.com"))))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"code\":0,\"msg\":\"ok\"}", true));
        verify(service).send("user+test@example.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad", "user@localhost", "user@@example.com", ".user@example.com",
            "user..test@example.com", "user@example.com\r\nBcc:other@example.com", "Name <user@example.com>",
            "user@-example.com", "user@example-.com", "user@example.com\n"})
    void invalidEmailCannotReachService(String email) throws Exception {
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("code").value(400))
                .andExpect(jsonPath("msg").value("邮箱格式不正确"));
        verifyNoInteractions(service);
    }

    @Test
    void missingOversizedAndMalformedRequestsAreUnified() throws Exception {
        for (String body : new String[]{"{}", "null", "{", json.writeValueAsString(Map.of("email", "a".repeat(250) + "@example.com"))}) {
            mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("code").value(400))
                    .andExpect(jsonPath("msg").isString());
        }
        verifyNoInteractions(service);
    }

    @Test
    void verifyPassesSixDigitCodeAndReturnsNoCode() throws Exception {
        mvc.perform(post("/api/auth/email-code/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"code\":\"012345\"}"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"code\":0,\"msg\":\"ok\"}", true));
        verify(service).verify("user@example.com", "012345");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "12345", "1234567", "abcdef", "１２３４５６", "123456\n"})
    void invalidCodeCannotReachService(String code) throws Exception {
        mvc.perform(post("/api/auth/email-code/verify").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", "user@example.com", "code", code))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("code").value(400));
        verifyNoInteractions(service);
    }

    @Test
    void rateLimitAndVerifyFailureUseUnifiedBusinessBody() throws Exception {
        doThrow(new EmailCodeException(HttpStatus.TOO_MANY_REQUESTS, 429, "发送过于频繁，请稍后再试"))
                .when(service).send("user@example.com");
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().json("{\"code\":429,\"msg\":\"发送过于频繁，请稍后再试\"}", true));
        doThrow(new EmailCodeException(HttpStatus.BAD_REQUEST, 400, "验证码错误或已过期"))
                .when(service).verify("user@example.com", "123456");
        mvc.perform(post("/api/auth/email-code/verify").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\",\"code\":\"123456\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("msg").value("验证码错误或已过期"));
    }

    @Test
    void unexpectedFailureDoesNotExposeOriginalMessageOrRequestCode() throws Exception {
        doThrow(new IllegalStateException("smtp-password-and-code-123456"))
                .when(service).send("user@example.com");
        mvc.perform(post("/api/auth/email-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user@example.com\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(content().json("{\"code\":500,\"msg\":\"服务器内部错误，请稍后再试\"}", true))
                .andExpect(content().string(not(containsString("123456"))));
    }
}
