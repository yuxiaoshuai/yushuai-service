package com.yushuai.yushuai_service.online.identity;

import com.yushuai.yushuai_service.config.JwtAuthFilter;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jakarta.servlet.http.Cookie;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Standalone MVC only: no application scan, database, or SpringBootTest. */
class OnlineSessionControllerTest {
  private static final String PATH = "/api/online/session";
  private static final String ORIGIN = "http://localhost:5173";
  private OnlineProperties properties;
  private JwtService jwt;
  private SysUserService users;
  private MockMvc mvc;

  @BeforeEach
  void setUp() {
    properties = new OnlineProperties();
    jwt = mock(JwtService.class);
    users = mock(SysUserService.class);
    mvc = mockMvc();
  }

  @Test
  void guestBootstrapReturnsOnlyTheFlatContractAndProtectedHostOnlyCookie() throws Exception {
    mvc.perform(post(PATH).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$", aMapWithSize(3)))
        .andExpect(jsonPath("$.player", aMapWithSize(3)))
        .andExpect(jsonPath("$.player.identityKind").value("guest"))
        .andExpect(jsonPath("$.wsTicket", matchesPattern("[A-Za-z0-9_-]{43}")))
        .andExpect(jsonPath("$.expiresAt").isNumber())
        .andExpect(jsonPath("$.cookieCredential").doesNotExist())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(header().string("Set-Cookie", allOf(containsString("ONLINE_VISITOR="), containsString("Path=/"),
            containsString("HttpOnly"), containsString("Secure"), containsString("SameSite=Lax"), not(containsString("Domain=")))));
    verifyNoInteractions(jwt, users);
  }

  @Test
  void disabledAccessReturnsAnActionableNonRetryableResponseWithoutIssuingACookie() throws Exception {
    properties.setEnabled(false);
    mvc = mockMvc();
    mvc.perform(post(PATH).header("Origin", ORIGIN).header("Authorization", "Bearer ignored-while-disabled")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ONLINE_DISABLED"))
        .andExpect(jsonPath("$.retryable").value(false)).andExpect(jsonPath("$.wsTicket").doesNotExist())
        .andExpect(header().doesNotExist("Set-Cookie")).andExpect(header().string("Cache-Control", "no-store"));
    verifyNoInteractions(jwt, users);
  }

  @Test
  void acceptsInsecureCookieOnlyForExplicitlyConfiguredLocalHttpDevelopment() throws Exception {
    properties.setCookieSecure(false);
    mvc = mockMvc();
    mvc.perform(post(PATH).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isOk()).andExpect(header().string("Set-Cookie", not(containsString("Secure"))));
    properties.setAllowedOrigins(Collections.singletonList("https://website.invalid"));
    assertThrows(IllegalStateException.class, this::mockMvc);
  }

  @Test
  void rejectsMissingUnknownAndAmbiguousOriginsBeforeCreatingIdentity() throws Exception {
    mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_DENIED"));
    mvc.perform(post(PATH).header("Origin", "http://localhost.evil.invalid:5173").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isForbidden()).andExpect(jsonPath("$.retryable").value(false));
    mvc.perform(post(PATH).header("Origin", ORIGIN, ORIGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MESSAGE"));
  }

  @Test
  void acceptsOnlyBoundedEmptyJsonAndRejectsFormCsrfAndClientIdentityFields() throws Exception {
    for (String body : new String[] {"", "null", "[]", "{", "{}{}", "{\"playerId\":\"chosen\"}", String.join("", Collections.nCopies(257, " "))}) {
      mvc.perform(post(PATH).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
          .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MESSAGE"));
    }
    mvc.perform(post(PATH).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("{}"))
        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MESSAGE"));
    mvc.perform(post(PATH).header("Origin", ORIGIN).contentType(MediaType.TEXT_PLAIN).content("{}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void returnsFlatSafeErrorsForInvalidAuthenticationAndAmbiguousCookies() throws Exception {
    mvc.perform(post(PATH).header("Origin", ORIGIN).header("Authorization", "Basic never-echo-this-value")
            .contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isUnauthorized()).andExpect(jsonPath("$", aMapWithSize(3)))
        .andExpect(jsonPath("$.code").value("AUTH_REQUIRED"))
        .andExpect(content().string(not(containsString("never-echo-this-value"))));
    mvc.perform(post(PATH).header("Origin", ORIGIN).cookie(
        new Cookie(OnlineIdentityService.COOKIE_NAME, "one"), new Cookie(OnlineIdentityService.COOKIE_NAME, "two"))
        .contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTH_REQUIRED"));
  }

  @Test
  void jwtFilterExemptsOnlyTheExactBootstrapPostWhilePreservingExistingRules() throws Exception {
    JwtAuthFilter filter = new JwtAuthFilter(jwt, users);
    for (String method : new String[] {"GET", "PUT", "PATCH", "DELETE"}) { assertFilter(filter, method, PATH, false); }
    for (String path : new String[] {PATH + "/", PATH + "/extra", PATH + "-other", "/api/online", "/api/private"}) {
      assertFilter(filter, "POST", path, false);
    }
    assertFilter(filter, "POST", PATH, true);
    assertFilter(filter, "POST", "/api/auth/login", true);
    assertFilter(filter, "GET", "/api/auth/captcha", true);
    assertFilter(filter, "OPTIONS", "/api/private", true);
    verifyNoInteractions(jwt, users);
  }

  private MockMvc mockMvc() {
    OnlineIdentityService identities = new OnlineIdentityService(jwt, users, properties);
    return MockMvcBuilders.standaloneSetup(new OnlineSessionController(identities, properties))
        .addFilters(new JwtAuthFilter(jwt, users)).build();
  }

  private void assertFilter(JwtAuthFilter filter, String method, String path, boolean shouldPass) throws Exception {
    AtomicBoolean reached = new AtomicBoolean();
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, (nextRequest, nextResponse) -> reached.set(true));
    assertEquals(shouldPass, reached.get(), method + " " + path);
    assertEquals(shouldPass ? 200 : 401, response.getStatus());
  }
}
