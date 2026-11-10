package com.yushuai.yushuai_service.service.blog;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BlogSessionServiceTest {
  private static final String PASSWORD = "test-only-blog-password";
  private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);
  private MutableClock clock;
  private BlogSessionService sessions;

  @BeforeEach
  void setUp() {
    clock = new MutableClock();
    sessions = new BlogSessionService(HASH, clock);
  }

  @Test
  void passwordMustMatchExactlyAndMalformedInputCannotGrantAccess() {
    assertTrue(sessions.isPasswordConfigured());
    String[] wrong = {" " + PASSWORD, PASSWORD + " ", null, "", repeat("a", 73)};
    for (int i = 0; i < wrong.length; i++) {
      MockHttpServletRequest request = request("192.0.2." + i, null);
      String candidate = wrong[i];
      BlogException failure = assertThrows(BlogException.class,
          () -> sessions.login(candidate, request, new MockHttpServletResponse()));
      assertEquals(401, failure.getStatus());
      assertEquals("PASSWORD_INVALID", failure.getCode());
      assertFalse(sessions.isAuthenticated(request));
    }
    Cookie cookie = login(request("192.0.2.20", null));
    assertTrue(sessions.isAuthenticated(request("192.0.2.20", cookie)));
  }

  @Test
  void emptyOrInvalidHashDisablesLogin() {
    for (String hash : new String[]{null, "", "not-a-bcrypt-hash"}) {
      BlogSessionService disabled = new BlogSessionService(hash, clock);
      assertFalse(disabled.isPasswordConfigured());
      BlogException failure = assertThrows(BlogException.class,
          () -> disabled.login(PASSWORD, request("192.0.2.1", null), new MockHttpServletResponse()));
      assertEquals(503, failure.getStatus());
      assertEquals("PASSWORD_NOT_CONFIGURED", failure.getCode());
    }
  }

  @Test
  void cookieIsHttpOnlyScopedAndSecureWhenUsingHttpsOrProxy() {
    MockHttpServletRequest request = request("192.0.2.1", null);
    MockHttpServletResponse response = new MockHttpServletResponse();
    sessions.login(PASSWORD, request, response);
    String header = response.getHeader("Set-Cookie");
    assertNotNull(header);
    assertTrue(header.matches("BLOG_ADMIN_SESSION=[A-Za-z0-9_-]{43};.*"));
    assertTrue(header.contains("Path=/api/blog"));
    assertTrue(header.contains("HttpOnly"));
    assertTrue(header.contains("SameSite=Lax"));
    assertTrue(header.contains("Max-Age=28800"));
    assertFalse(header.contains("Secure"));
    assertEquals("no-store", response.getHeader("Cache-Control"));
    assertFalse(header.contains(PASSWORD));

    request.setSecure(true);
    MockHttpServletResponse secure = new MockHttpServletResponse();
    sessions.login(PASSWORD, request, secure);
    assertTrue(secure.getHeader("Set-Cookie").contains("Secure"));
    request.setSecure(false);
    request.addHeader("X-Forwarded-Proto", "https");
    MockHttpServletResponse proxy = new MockHttpServletResponse();
    sessions.login(PASSWORD, request, proxy);
    assertTrue(proxy.getHeader("Set-Cookie").contains("Secure"));
  }

  @Test
  void sessionExpiresAtEightHoursAndDoesNotExtendOnRead() {
    Cookie cookie = login(request("192.0.2.1", null));
    MockHttpServletRequest authorized = request("192.0.2.1", cookie);
    clock.advance(BlogSessionService.SESSION_TTL.minusMillis(1));
    assertTrue(sessions.isAuthenticated(authorized));
    clock.advance(Duration.ofMillis(1));
    assertFalse(sessions.isAuthenticated(authorized));
  }

  @Test
  void loginRotatesTheCurrentSessionAndLogoutRevokesItImmediately() {
    Cookie first = login(request("192.0.2.1", null));
    Cookie second = login(request("192.0.2.1", first));
    assertNotEquals(first.getValue(), second.getValue());
    assertFalse(sessions.isAuthenticated(request("192.0.2.1", first)));
    MockHttpServletRequest authorized = request("192.0.2.1", second);
    assertTrue(sessions.isAuthenticated(authorized));
    MockHttpServletResponse response = new MockHttpServletResponse();
    sessions.logout(authorized, response);
    assertFalse(sessions.isAuthenticated(authorized));
    String header = response.getHeader("Set-Cookie");
    assertNotNull(header);
    assertTrue(header.startsWith("BLOG_ADMIN_SESSION=;"));
    assertTrue(header.contains("Max-Age=0"));
    assertTrue(header.contains("Path=/api/blog"));
    assertTrue(header.contains("HttpOnly"));
    assertEquals("no-store", response.getHeader("Cache-Control"));
    assertDoesNotThrow(() -> sessions.logout(authorized, new MockHttpServletResponse()));
  }

  @Test
  void fifthFailureThrottlesEvenCorrectPasswordUntilWindowEnds() {
    MockHttpServletRequest request = request("192.0.2.1", null);
    for (int attempt = 1; attempt <= 5; attempt++) {
      MockHttpServletResponse response = new MockHttpServletResponse();
      BlogException failure = assertThrows(BlogException.class,
          () -> sessions.login("incorrect-test-password", request, response));
      assertEquals(attempt < 5 ? 401 : 429, failure.getStatus());
      assertEquals("no-store", response.getHeader("Cache-Control"));
    }
    request.addHeader("X-Forwarded-For", "203.0.113.100");
    BlogException blocked = assertThrows(BlogException.class,
        () -> sessions.login(PASSWORD, request, new MockHttpServletResponse()));
    assertEquals(429, blocked.getStatus());
    assertEquals("TOO_MANY_ATTEMPTS", blocked.getCode());
    assertNotNull(login(request("192.0.2.2", null)));
    clock.advance(BlogSessionService.FAILURE_WINDOW.minusMillis(1));
    assertEquals(429, assertThrows(BlogException.class,
        () -> sessions.login(PASSWORD, request, new MockHttpServletResponse())).getStatus());
    clock.advance(Duration.ofMillis(1));
    assertNotNull(login(request));
  }

  @Test
  void successfulLoginClearsPreviousFailures() {
    MockHttpServletRequest request = request("192.0.2.1", null);
    for (int i = 0; i < 4; i++) {
      assertEquals(401, assertThrows(BlogException.class,
          () -> sessions.login("incorrect-test-password", request, new MockHttpServletResponse())).getStatus());
    }
    login(request);
    assertEquals(401, assertThrows(BlogException.class,
        () -> sessions.login("incorrect-test-password", request, new MockHttpServletResponse())).getStatus());
  }

  @Test
  void sessionStorageIsBoundedWithoutReusingTokens() {
    Set<String> tokens = new HashSet<>();
    Cookie first = login(request("192.0.2.1", null));
    tokens.add(first.getValue());
    Cookie newest = null;
    for (int i = 0; i < BlogSessionService.MAX_SESSIONS; i++) {
      newest = login(request("192.0.2.1", null));
      assertTrue(tokens.add(newest.getValue()));
    }
    assertFalse(sessions.isAuthenticated(request("192.0.2.1", first)));
    assertTrue(sessions.isAuthenticated(request("192.0.2.1", newest)));
    assertFalse(sessions.isAuthenticated(request("192.0.2.1",
        new Cookie(BlogSessionService.COOKIE_NAME, "invented-token"))));
    assertFalse(new BlogSessionService(HASH, clock).isAuthenticated(request("192.0.2.1", newest)));
  }

  @Test
  void fullFailureTableDoesNotEvictBlockedSourcesAndExpiredEntriesAreReclaimed() {
    MockHttpServletRequest blocked = request("192.0.2.1", null);
    for (int i = 0; i < 5; i++) assertThrows(BlogException.class,
        () -> sessions.login("incorrect-test-password", blocked, new MockHttpServletResponse()));
    for (int i = 1; i < BlogSessionService.MAX_FAILURE_ADDRESSES; i++) {
      MockHttpServletRequest other = request("test-peer-" + i, null);
      assertEquals(401, assertThrows(BlogException.class,
          () -> sessions.login("incorrect-test-password", other, new MockHttpServletResponse())).getStatus());
    }
    MockHttpServletRequest newest = request("new-test-peer", null);
    assertEquals(429, assertThrows(BlogException.class,
        () -> sessions.login(PASSWORD, newest, new MockHttpServletResponse())).getStatus());
    assertEquals(429, assertThrows(BlogException.class,
        () -> sessions.login(PASSWORD, blocked, new MockHttpServletResponse())).getStatus());
    clock.advance(BlogSessionService.FAILURE_WINDOW);
    assertNotNull(login(newest));
    assertNotNull(login(blocked));
  }

  private Cookie login(MockHttpServletRequest request) {
    MockHttpServletResponse response = new MockHttpServletResponse();
    sessions.login(PASSWORD, request, response);
    String header = response.getHeader("Set-Cookie");
    assertNotNull(header);
    String value = header.substring(header.indexOf('=') + 1, header.indexOf(';'));
    return new Cookie(BlogSessionService.COOKIE_NAME, value);
  }

  private MockHttpServletRequest request(String address, Cookie cookie) {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr(address);
    if (cookie != null) request.setCookies(cookie);
    return request;
  }

  private static String repeat(String value, int count) {
    StringBuilder builder = new StringBuilder();
    for (int i = 0; i < count; i++) builder.append(value);
    return builder.toString();
  }

  private static final class MutableClock extends Clock {
    private long now = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
    void advance(Duration duration) { now += duration.toMillis(); }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }
    @Override public Instant instant() { return Instant.ofEpochMilli(now); }
    @Override public long millis() { return now; }
  }
}
