package com.yushuai.yushuai_service.config;

import com.yushuai.yushuai_service.controller.blog.BlogArticleController;
import com.yushuai.yushuai_service.controller.blog.BlogExceptionHandler;
import com.yushuai.yushuai_service.service.blog.BlogAccessService;
import com.yushuai.yushuai_service.service.blog.BlogArticleService;
import com.yushuai.yushuai_service.service.blog.BlogException;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.filter.CorsFilter;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Exercises production CORS/JWT filters and blog controller session authorization without a DB. */
class BlogCorsTest {
  private JwtService jwt;
  private SysUserService users;
  private MockMvc mvc;
  private BlogAccessService access;

  @BeforeEach
  void setUp() {
    jwt = mock(JwtService.class);
    users = mock(SysUserService.class);
    access = mock(BlogAccessService.class);
    when(access.requireAuthor(any())).thenThrow(new BlogException(401, "UNAUTHORIZED", "请先输入文章管理密码。"));
    when(access.passwordConfigured()).thenReturn(true);
    FilterRegistrationBean<CorsFilter> registration = new BlogCorsConfig().blogCorsFilterRegistration();
    assertEquals(Ordered.HIGHEST_PRECEDENCE, registration.getOrder());
    mvc = MockMvcBuilders.standaloneSetup(new BlogArticleController(mock(BlogArticleService.class), access))
        .setControllerAdvice(new BlogExceptionHandler())
        .addFilter(registration.getFilter(), registration.getUrlPatterns().toArray(new String[0]))
        .addFilters(new JwtAuthFilter(jwt, users)).build();
  }

  @Test
  void browserCanReadAuthenticationFailuresFromEverySupportedOrigin() throws Exception {
    for (String origin : new String[] {
        "https://yushuai.online", "https://chat.yushuai.online",
        "http://localhost:5173", "http://localhost:5174", "http://localhost:3000",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174", "http://127.0.0.1:3000"
    }) {
      mvc.perform(post("/api/blog/articles").header("Origin", origin)
              .contentType(MediaType.APPLICATION_JSON).content("{}"))
          .andExpect(status().isUnauthorized())
          .andExpect(header().string("Access-Control-Allow-Origin", origin))
          .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
          .andExpect(jsonPath("$.message").value("请先输入文章管理密码。"))
          .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
    verifyNoInteractions(jwt, users);
  }

  @Test
  void authenticatedWritePreflightSucceedsBeforeAuthentication() throws Exception {
    mvc.perform(options("/api/blog/articles/article-id/draft")
            .header("Origin", "http://127.0.0.1:5173")
            .header("Access-Control-Request-Method", "PUT")
            .header("Access-Control-Request-Headers", "authorization,content-type"))
        .andExpect(status().isOk())
        .andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:5173"))
        .andExpect(header().string("Access-Control-Allow-Methods", containsString("PUT")))
        .andExpect(header().string("Access-Control-Allow-Headers", containsString("authorization")))
        .andExpect(header().string("Access-Control-Allow-Headers", containsString("content-type")));
    verifyNoInteractions(jwt, users);
  }

  @Test
  void publicReadsRemainAvailableWithCorsHeaders() throws Exception {
    mvc.perform(get("/api/blog/access").header("Origin", "http://localhost:5174"))
        .andExpect(status().isOk())
        .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5174"))
        .andExpect(jsonPath("$.canAuthor").value(false))
        .andExpect(jsonPath("$.passwordConfigured").value(true));
    verifyNoInteractions(jwt, users);
  }

  @Test
  void untrustedOriginsAreRejectedBeforeAuthentication() throws Exception {
    for (String origin : new String[] {
        "https://attacker.invalid", "https://yushuai.online.attacker.invalid",
        "http://localhost.evil.invalid:5173", "http://localhost:9999", "null"
    }) {
      mvc.perform(post("/api/blog/articles").header("Origin", origin)
              .header("Authorization", "Bearer must-not-be-processed")
              .contentType(MediaType.APPLICATION_JSON).content("{}"))
          .andExpect(status().isForbidden())
          .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }
    verifyNoInteractions(jwt, users);
  }

  @Test
  void blogCorsDoesNotChangeOtherApiPolicies() throws Exception {
    mvc.perform(post("/api/private").header("Origin", "http://127.0.0.1:5173")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    verifyNoInteractions(jwt, users);
  }

}
