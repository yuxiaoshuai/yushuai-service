package com.yushuai.yushuai_service.online.config;

import com.yushuai.yushuai_service.online.identity.OnlineAccessException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

@Component
@ConfigurationProperties(prefix = "yushuai.online")
public class OnlineProperties {
  private boolean enabled = true;
  private List<String> allowedOrigins = new ArrayList<String>(Arrays.asList(
      "http://localhost:5173", "http://127.0.0.1:5173",
      "http://localhost:9090", "http://127.0.0.1:9090"));
  private boolean cookieSecure = true;
  private long sessionTtlMs = 86400000L;
  private long ticketTtlMs = 30000L;
  private int maxSessions = 1024;
  private int maxTickets = 256;
  private int maxAccounts = 1024;

  @PostConstruct
  public void validate() {
    if (allowedOrigins == null || allowedOrigins.isEmpty() || allowedOrigins.size() > 16) {
      throw new IllegalStateException("Online requires 1 to 16 explicit origins");
    }
    for (String origin : allowedOrigins) {
      URI parsed = parseOrigin(origin);
      if (!("https".equals(parsed.getScheme()) || isLoopbackHttp(parsed))) {
        throw new IllegalStateException("Online non-local origins require HTTPS");
      }
      // Disabling Secure is exclusively for an explicitly local HTTP allowlist.
      if (!cookieSecure && !isLoopbackHttp(parsed)) {
        throw new IllegalStateException("Online insecure cookies require only loopback HTTP origins");
      }
    }
    if (sessionTtlMs < 1000L || sessionTtlMs > 86400000L || ticketTtlMs < 1000L || ticketTtlMs > 30000L
        || ticketTtlMs > sessionTtlMs || maxSessions < 1 || maxSessions > 1024
        || maxTickets < 1 || maxTickets > 256 || maxAccounts < 1 || maxAccounts > 1024) {
      throw new IllegalStateException("Invalid online identity limits");
    }
  }

  public void requireAllowedOrigin(String origin) {
    if (origin == null || !allowedOrigins.contains(origin)) {
      throw new OnlineAccessException("ORIGIN_DENIED", "请求来源未获允许", HttpStatus.FORBIDDEN, false, null);
    }
  }

  public void requireEnabled() {
    if (!enabled) {
      throw new OnlineAccessException("ONLINE_DISABLED", "联机暂未开放，请选择自己玩或稍后重试", HttpStatus.SERVICE_UNAVAILABLE, false, null);
    }
  }

  public boolean cookieSecureFor(String origin) {
    requireAllowedOrigin(origin);
    if (!cookieSecure && !isLoopbackHttp(parseOrigin(origin))) {
      throw new OnlineAccessException("ORIGIN_DENIED", "请求来源未获允许", HttpStatus.FORBIDDEN, false, null);
    }
    return cookieSecure;
  }

  private URI parseOrigin(String origin) {
    try {
      URI uri = new URI(origin == null ? "" : origin);
      if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
          || uri.getRawFragment() != null || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())
          || uri.getPort() == 0 || uri.getPort() > 65535
          || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
          || origin.indexOf('*') >= 0) {
        throw new IllegalStateException("Online origins must be exact HTTP(S) origins without paths");
      }
      return uri;
    } catch (URISyntaxException ex) {
      throw new IllegalStateException("Invalid online origin configuration");
    }
  }

  private boolean isLoopbackHttp(URI origin) {
    return "http".equals(origin.getScheme())
        && ("localhost".equals(origin.getHost()) || "127.0.0.1".equals(origin.getHost()));
  }

  public boolean isEnabled() { return enabled; }
  public void setEnabled(boolean enabled) { this.enabled = enabled; }
  public List<String> getAllowedOrigins() { return Collections.unmodifiableList(allowedOrigins); }
  public void setAllowedOrigins(List<String> allowedOrigins) {
    this.allowedOrigins = allowedOrigins == null ? null : new ArrayList<String>(allowedOrigins);
  }
  public boolean isCookieSecure() { return cookieSecure; }
  public void setCookieSecure(boolean cookieSecure) { this.cookieSecure = cookieSecure; }
  public long getSessionTtlMs() { return sessionTtlMs; }
  public void setSessionTtlMs(long sessionTtlMs) { this.sessionTtlMs = sessionTtlMs; }
  public long getTicketTtlMs() { return ticketTtlMs; }
  public void setTicketTtlMs(long ticketTtlMs) { this.ticketTtlMs = ticketTtlMs; }
  public int getMaxSessions() { return maxSessions; }
  public void setMaxSessions(int maxSessions) { this.maxSessions = maxSessions; }
  public int getMaxTickets() { return maxTickets; }
  public void setMaxTickets(int maxTickets) { this.maxTickets = maxTickets; }
  public int getMaxAccounts() { return maxAccounts; }
  public void setMaxAccounts(int maxAccounts) { this.maxAccounts = maxAccounts; }
}
