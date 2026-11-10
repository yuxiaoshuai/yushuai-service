package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.annotation.JsonIgnoreType;
import java.security.Principal;

/** Server-only authentication binding; serialize getPlayer(), never this object. */
@JsonIgnoreType
public final class OnlinePrincipal implements Principal {
  private final OnlinePlayer player;
  final String sessionKey;
  final long generation;
  final long expiresAt;

  OnlinePrincipal(OnlinePlayer player, String sessionKey, long generation, long expiresAt) {
    this.player = player;
    this.sessionKey = sessionKey;
    this.generation = generation;
    this.expiresAt = expiresAt;
  }

  public OnlinePlayer getPlayer() { return player; }
  @Override public String getName() { return player.getPlayerId(); }
}
