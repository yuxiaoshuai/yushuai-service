package com.yushuai.yushuai_service.online.identity;

/** The entire public identity projection. It never retains User or JWT claims. */
public final class OnlinePlayer {
  private final String playerId;
  private final String displayName;
  private final String identityKind;

  OnlinePlayer(String playerId, String displayName, String identityKind) {
    this.playerId = playerId;
    this.displayName = displayName;
    this.identityKind = identityKind;
  }

  public String getPlayerId() { return playerId; }
  public String getDisplayName() { return displayName; }
  public String getIdentityKind() { return identityKind; }
}
