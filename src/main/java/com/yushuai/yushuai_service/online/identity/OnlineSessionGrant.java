package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** The ticket expiry is Unix milliseconds; the cookie retains its absolute session deadline. */
public final class OnlineSessionGrant {
  private final OnlinePlayer player;
  private final String wsTicket;
  private final long expiresAt;
  private final String cookieCredential;
  private final long cookieMaxAgeSeconds;

  OnlineSessionGrant(OnlinePlayer player, String wsTicket, long expiresAt,
      String cookieCredential, long cookieMaxAgeSeconds) {
    this.player = player;
    this.wsTicket = wsTicket;
    this.expiresAt = expiresAt;
    this.cookieCredential = cookieCredential;
    this.cookieMaxAgeSeconds = cookieMaxAgeSeconds;
  }

  public OnlinePlayer getPlayer() { return player; }
  public String getWsTicket() { return wsTicket; }
  public long getExpiresAt() { return expiresAt; }
  @JsonIgnore public String getCookieCredential() { return cookieCredential; }
  @JsonIgnore public long getCookieMaxAgeSeconds() { return cookieMaxAgeSeconds; }
}
