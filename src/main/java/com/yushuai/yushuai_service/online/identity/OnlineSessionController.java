package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.Reader;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class OnlineSessionController {
  private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  private final OnlineIdentityService identities;
  private final OnlineProperties properties;

  public OnlineSessionController(OnlineIdentityService identities, OnlineProperties properties) {
    this.identities = identities;
    this.properties = properties;
  }

  @PostMapping("/api/online/session")
  public ResponseEntity<OnlineSessionGrant> issue(HttpServletRequest request) {
    properties.requireEnabled();
    String origin = singleHeader(request, "Origin");
    properties.requireAllowedOrigin(origin);
    requireEmptyJson(request);
    OnlineSessionGrant grant = identities.issueSession(singleHeader(request, "Authorization"),
        OnlineIdentityService.readCookieCredential(request.getCookies()), origin);
    ResponseCookie cookie = ResponseCookie.from(OnlineIdentityService.COOKIE_NAME, grant.getCookieCredential())
        .path("/").httpOnly(true).secure(properties.cookieSecureFor(origin)).sameSite("Lax")
        .maxAge(grant.getCookieMaxAgeSeconds()).build();
    return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header(HttpHeaders.PRAGMA, "no-cache").header(HttpHeaders.SET_COOKIE, cookie.toString()).body(grant);
  }

  @ExceptionHandler(OnlineAccessException.class)
  public ResponseEntity<Map<String, Object>> rejected(OnlineAccessException exception) {
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("code", exception.getCode());
    body.put("message", exception.getMessage());
    body.put("retryable", exception.isRetryable());
    if (exception.getRetryAfterMs() != null) { body.put("retryAfterMs", exception.getRetryAfterMs()); }
    return ResponseEntity.status(exception.getStatus()).header(HttpHeaders.CACHE_CONTROL, "no-store").body(body);
  }

  @ExceptionHandler(RuntimeException.class)
  public ResponseEntity<Map<String, Object>> unavailable(RuntimeException exception) {
    return rejected(new OnlineAccessException("SERVER_ERROR", "在线身份服务暂不可用", HttpStatus.SERVICE_UNAVAILABLE, true, 1000L));
  }

  private String singleHeader(HttpServletRequest request, String name) {
    Enumeration<String> values = request.getHeaders(name);
    if (values == null || !values.hasMoreElements()) { return null; }
    String value = values.nextElement();
    if (values.hasMoreElements()) { throw invalidMessage(); }
    return value;
  }

  private void requireEmptyJson(HttpServletRequest request) {
    try {
      MediaType contentType = request.getContentType() == null ? null : MediaType.parseMediaType(request.getContentType());
      if (contentType == null || !"application".equals(contentType.getType()) || !"json".equals(contentType.getSubtype())) {
        throw invalidMessage();
      }
      // The only accepted body is an empty JSON object. Bound reading before allocating/parsing an attacker body.
      Reader input = request.getReader();
      char[] buffer = new char[257];
      int total = 0;
      int read;
      while (total < buffer.length && (read = input.read(buffer, total, buffer.length - total)) != -1) { total += read; }
      if (total > 256) { throw invalidMessage(); }
      JsonNode body = JSON.readTree(new String(buffer, 0, total));
      if (body == null || !body.isObject() || body.size() != 0) { throw invalidMessage(); }
    } catch (IOException | IllegalArgumentException ex) {
      throw invalidMessage();
    }
  }

  private OnlineAccessException invalidMessage() {
    return new OnlineAccessException("INVALID_MESSAGE", "请求格式不正确", HttpStatus.BAD_REQUEST, false, null);
  }
}
