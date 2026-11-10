package com.yushuai.yushuai_service.service.blog;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class BlogSessionService {
  public static final String COOKIE_NAME = "BLOG_ADMIN_SESSION";
  static final Duration SESSION_TTL = Duration.ofHours(8);
  static final Duration FAILURE_WINDOW = Duration.ofMinutes(10);
  static final int MAX_FAILURES = 5;
  static final int MAX_SESSIONS = 1024;
  static final int MAX_FAILURE_ADDRESSES = 1024;
  private static final Pattern BCRYPT_HASH = Pattern.compile("\\A\\$2[aby]\\$(0[4-9]|[12]\\d|3[01])\\$[./A-Za-z0-9]{53}\\z");

  private final String passwordHash;
  private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
  private final SecureRandom random = new SecureRandom();
  private final Clock clock;
  private final Map<String, Long> sessions = new LinkedHashMap<>();
  private final Map<String, Failures> failures = new LinkedHashMap<>();

  @Autowired
  public BlogSessionService(@Value("${yushuai.blog.admin-password-hash:}") String passwordHash) {
    this(passwordHash, Clock.systemUTC());
  }

  BlogSessionService(String passwordHash, Clock clock) {
    this.passwordHash = passwordHash == null ? "" : passwordHash.trim();
    this.clock = clock;
  }

  public boolean isPasswordConfigured() {
    return BCRYPT_HASH.matcher(passwordHash).matches();
  }

  public synchronized boolean isAuthenticated(HttpServletRequest request) {
    expireEntries();
    String token = token(request);
    return token != null && sessions.containsKey(token);
  }

  public synchronized void login(String password, HttpServletRequest request, HttpServletResponse response) {
    noStore(response);
    if (!isPasswordConfigured()) {
      throw new BlogException(503, "PASSWORD_NOT_CONFIGURED", "文章管理密码尚未配置，请联系站点管理员。");
    }
    expireEntries();
    // Use the socket peer, not a caller-controlled forwarded address, for the failure limit.
    String address = request.getRemoteAddr();
    Failures recent = failures.get(address);
    if (recent != null && recent.count >= MAX_FAILURES) throw throttled();
    // Do not evict a blocked address when the bounded failure table is full.
    if (recent == null && failures.size() >= MAX_FAILURE_ADDRESSES) throw throttled();

    boolean valid = password != null && !password.isEmpty() && password.length() <= 72
        && password.getBytes(StandardCharsets.UTF_8).length <= 72
        && encoder.matches(password, passwordHash);
    if (!valid) {
      if (recent == null) {
        recent = new Failures(clock.millis() + FAILURE_WINDOW.toMillis());
        failures.put(address, recent);
      }
      recent.count++;
      if (recent.count >= MAX_FAILURES) throw throttled();
      throw new BlogException(401, "PASSWORD_INVALID", "管理密码不正确，请重试。");
    }

    failures.remove(address);
    String previous = token(request);
    if (previous != null) sessions.remove(previous);
    if (sessions.size() >= MAX_SESSIONS) {
      Iterator<String> oldest = sessions.keySet().iterator();
      oldest.next();
      oldest.remove();
    }
    byte[] bytes = new byte[32];
    String sessionToken;
    do {
      random.nextBytes(bytes);
      sessionToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    } while (sessions.containsKey(sessionToken));
    sessions.put(sessionToken, clock.millis() + SESSION_TTL.toMillis());
    cookie(response, request, sessionToken, SESSION_TTL);
  }

  public synchronized void logout(HttpServletRequest request, HttpServletResponse response) {
    noStore(response);
    expireEntries();
    String token = token(request);
    if (token != null) sessions.remove(token);
    cookie(response, request, "", Duration.ZERO);
  }

  private void expireEntries() {
    long now = clock.millis();
    sessions.values().removeIf(expiry -> expiry <= now);
    failures.values().removeIf(attempt -> attempt.expiresAt <= now);
  }

  private String token(HttpServletRequest request) {
    Cookie[] cookies = request.getCookies();
    if (cookies == null) return null;
    for (Cookie cookie : cookies) {
      if (COOKIE_NAME.equals(cookie.getName())) return cookie.getValue();
    }
    return null;
  }

  private void cookie(HttpServletResponse response, HttpServletRequest request, String token, Duration maxAge) {
    boolean secure = request.isSecure() || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"));
    ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, token)
        .httpOnly(true).secure(secure).sameSite("Lax").path("/api/blog").maxAge(maxAge).build();
    response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
  }

  private void noStore(HttpServletResponse response) {
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
  }

  private BlogException throttled() {
    return new BlogException(429, "TOO_MANY_ATTEMPTS", "密码尝试次数过多，请稍后再试（最多等待 10 分钟）。");
  }

  private static final class Failures {
    private final long expiresAt;
    private int count;
    private Failures(long expiresAt) { this.expiresAt = expiresAt; }
  }
}
