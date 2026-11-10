package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.config.JwtProperties;
import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OnlineIdentityServiceTest {
  private static final String ORIGIN = "http://localhost:5173";
  private final OnlineProperties properties = new OnlineProperties();
  private final MutableClock clock = new MutableClock(System.currentTimeMillis());
  private SysUserService users;
  private JwtService jwt;
  private JwtProperties jwtProperties;
  private OnlineIdentityService identities;

  @BeforeEach
  void setUp() {
    users = mock(SysUserService.class);
    jwtProperties = new JwtProperties();
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    jwtProperties.setSecret(Base64.getEncoder().encodeToString(key));
    jwtProperties.setExpireSeconds(60);
    jwt = new JwtService(jwtProperties);
    identities = service();
  }

  @Test
  void guestsRefreshStableAcrossTabsButPossessionDoesNotChooseAnIdentity() {
    OnlineSessionGrant first = guest(null);
    assertTrue(first.getWsTicket().matches("[A-Za-z0-9_-]{43}"));
    assertTrue(first.getCookieCredential().matches("[A-Za-z0-9_-]{43}"));
    assertNotEquals(first.getWsTicket(), first.getCookieCredential());
    OnlinePrincipal firstTab = consume(first);
    OnlineSessionGrant second = guest(first.getCookieCredential());
    assertEquals(first.getPlayer().getPlayerId(), second.getPlayer().getPlayerId());
    assertTrue(identities.isActive(firstTab));
    assertEquals(firstTab.getName(), consume(second).getName());
    assertNotEquals(firstTab.getName(), guest(firstTab.getName()).getPlayer().getPlayerId());
    assertNotEquals(firstTab.getName(), guest(repeat("a", 43)).getPlayer().getPlayerId());
    verifyNoInteractions(users);
  }

  @Test
  void ticketIsBoundToCookieAndOriginAndConsumedOnlyOnce() {
    OnlineSessionGrant grant = guest(null);
    assertCode("AUTH_REQUIRED", () -> identities.consumeTicket(grant.getWsTicket(), repeat("a", 43), ORIGIN));
    assertCode("AUTH_REQUIRED", () -> identities.consumeTicket(grant.getWsTicket(), grant.getCookieCredential(), "http://localhost:9090"));
    assertCode("ORIGIN_DENIED", () -> identities.consumeTicket(grant.getWsTicket(), grant.getCookieCredential(), "https://unlisted.invalid"));
    assertNotNull(consume(grant));
    assertCode("AUTH_REQUIRED", () -> consume(grant));
  }

  @Test
  void credentialsCannotBeReusedForAnotherPurpose() {
    OnlineSessionGrant grant = guest(null);
    assertCode("AUTH_REQUIRED", () -> identities.issueSession("Bearer " + grant.getCookieCredential(), null, ORIGIN));
    assertCode("AUTH_REQUIRED", () -> identities.issueSession("Bearer " + grant.getWsTicket(), null, ORIGIN));
    assertCode("AUTH_REQUIRED", () -> identities.consumeTicket(grant.getCookieCredential(), grant.getCookieCredential(), ORIGIN));
    assertCode("AUTH_REQUIRED", () -> identities.consumeTicket(grant.getWsTicket(), grant.getWsTicket(), ORIGIN));
    assertCode("AUTH_REQUIRED", () -> identities.consumeTicket(jwt.generateToken(account(10)), grant.getCookieCredential(), ORIGIN));
    // Using a ticket as a visitor cookie cannot recover its owner, and failed misuse did not consume the real ticket.
    assertNotEquals(grant.getPlayer().getPlayerId(), guest(grant.getWsTicket()).getPlayer().getPlayerId());
    assertEquals(grant.getPlayer().getPlayerId(), consume(grant).getName());
  }

  @Test
  void disabledIdentityCannotIssueConsumeOrValidateEvenPreviouslyGrantedCredentials() {
    OnlineSessionGrant grant = guest(null);
    OnlinePrincipal principal = consume(grant);
    OnlineSessionGrant unused = guest(grant.getCookieCredential());
    properties.setEnabled(false);
    assertCode("ONLINE_DISABLED", () -> guest(grant.getCookieCredential()));
    assertCode("ONLINE_DISABLED", () -> consume(unused));
    assertFalse(identities.isActive(principal));
    verifyNoInteractions(users);
  }

  @Test
  void onlyOneCompetingHandshakeCanConsumeATicket() throws Exception {
    OnlineSessionGrant grant = guest(null);
    ExecutorService workers = Executors.newFixedThreadPool(8);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<Boolean>> outcomes = new ArrayList<Future<Boolean>>();
    try {
      for (int i = 0; i < 8; i++) {
        outcomes.add(workers.submit(() -> {
          start.await();
          try { consume(grant); return true; }
          catch (OnlineAccessException ex) { assertEquals("AUTH_REQUIRED", ex.getCode()); return false; }
        }));
      }
      start.countDown();
      int accepted = 0;
      for (Future<Boolean> outcome : outcomes) { if (outcome.get(5, TimeUnit.SECONDS)) { accepted++; } }
      assertEquals(1, accepted);
    } finally {
      workers.shutdownNow();
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
    }
  }

  @Test
  void ticketAndAbsoluteSessionExpireAtTheirExactBoundaries() {
    OnlineSessionGrant ticket = guest(null);
    clock.advance(properties.getTicketTtlMs());
    assertCode("AUTH_REQUIRED", () -> consume(ticket));
    OnlineSessionGrant renewed = guest(ticket.getCookieCredential());
    assertEquals(ticket.getPlayer().getPlayerId(), renewed.getPlayer().getPlayerId());
    assertEquals(86400L - 30L, renewed.getCookieMaxAgeSeconds());
    OnlinePrincipal principal = consume(renewed);
    clock.advance(properties.getSessionTtlMs() - properties.getTicketTtlMs());
    assertFalse(identities.isActive(principal));
    identities.cleanup();
    assertNotEquals(principal.getName(), guest(ticket.getCookieCredential()).getPlayer().getPlayerId());
  }

  @Test
  void sameAccountAcrossBrowserSessionsAggregatesWithoutUsingPrivateProfileFields() throws Exception {
    User user = account(10);
    String bearer = bearer(user);
    OnlineSessionGrant first = identities.issueSession(bearer, null, ORIGIN);
    OnlinePrincipal tab = consume(first);
    OnlineSessionGrant anotherCookie = identities.issueSession(bearer, null, ORIGIN);
    OnlineSessionGrant refresh = identities.issueSession(bearer, first.getCookieCredential(), ORIGIN);
    assertEquals(first.getPlayer().getPlayerId(), anotherCookie.getPlayer().getPlayerId());
    assertEquals(first.getPlayer().getPlayerId(), refresh.getPlayer().getPlayerId());
    assertTrue(identities.isActive(tab));
    JsonNode serialized = new ObjectMapper().valueToTree(refresh);
    assertEquals(3, serialized.size());
    assertEquals(3, serialized.get("player").size());
    assertEquals("user", serialized.at("/player/identityKind").asText());
    assertTrue(serialized.at("/player/displayName").asText().startsWith("用户"));
    assertFalse(serialized.toString().contains("PRIVATE_PROFILE"));
    assertFalse(serialized.toString().contains(refresh.getCookieCredential()));
  }

  @Test
  void accountSwitchAndLogoutInvalidateAllOldTabPrincipalsAndUnusedTickets() {
    OnlineSessionGrant guest = guest(null);
    OnlinePrincipal guestTab = consume(guest);
    User alice = account(1);
    User bob = account(2);
    OnlineSessionGrant aliceGrant = identities.issueSession(bearer(alice), guest.getCookieCredential(), ORIGIN);
    assertFalse(identities.isActive(guestTab));
    OnlinePrincipal aliceTab = consume(aliceGrant);
    OnlineSessionGrant alicePending = identities.issueSession(bearer(alice), guest.getCookieCredential(), ORIGIN);
    OnlineSessionGrant bobGrant = identities.issueSession(bearer(bob), guest.getCookieCredential(), ORIGIN);
    assertFalse(identities.isActive(aliceTab));
    assertCode("AUTH_REQUIRED", () -> consume(alicePending));
    OnlinePrincipal bobTab = consume(bobGrant);
    OnlineSessionGrant signedOut = guest(guest.getCookieCredential());
    assertFalse(identities.isActive(bobTab));
    assertEquals("guest", signedOut.getPlayer().getIdentityKind());
    assertEquals(guest.getPlayer().getPlayerId(), signedOut.getPlayer().getPlayerId());
    // Returning to an earlier account never resurrects the old generation.
    identities.issueSession(bearer(alice), guest.getCookieCredential(), ORIGIN);
    assertFalse(identities.isActive(aliceTab));
  }

  @Test
  void accountAuthorizationExpiresEvenIfTheVisitorCookieStillExists() {
    User user = account(9);
    OnlineSessionGrant grant = identities.issueSession(bearer(user), null, ORIGIN);
    OnlinePrincipal principal = consume(grant);
    clock.advance(61000L);
    assertFalse(identities.isActive(principal));
    assertEquals("guest", guest(grant.getCookieCredential()).getPlayer().getIdentityKind());
  }

  @Test
  void rejectsMalformedForgedAndExpiredJwtInsteadOfDowngrading() {
    for (String authorization : new String[] {"", "Basic ignored", "Bearer ", "Bearer invalid.signature.data"}) {
      assertCode("AUTH_REQUIRED", () -> identities.issueSession(authorization, null, ORIGIN));
    }
    User user = account(5);
    String expired = Jwts.builder().setSubject("5").claim("userId", 5)
        .setExpiration(new Date(System.currentTimeMillis() - 1000L))
        .signWith(Keys.hmacShaKeyFor(jwtProperties.getSecret().getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256).compact();
    assertCode("AUTH_REQUIRED", () -> identities.issueSession("Bearer " + expired, null, ORIGIN));
    String valid = jwt.generateToken(user);
    String tampered = valid.substring(0, valid.lastIndexOf('.') + 1) + repeat("A", 43);
    assertCode("AUTH_REQUIRED", () -> identities.issueSession("Bearer " + tampered, null, ORIGIN));
  }

  @Test
  void rejectsDisabledDeletedAndMissingAccounts() {
    User user = account(6);
    String bearer = bearer(user);
    user.setStatus(0);
    assertCode("AUTH_REQUIRED", () -> identities.issueSession(bearer, null, ORIGIN));
    user.setStatus(1);
    user.setIsDeleted(1);
    assertCode("AUTH_REQUIRED", () -> identities.issueSession(bearer, null, ORIGIN));
    when(users.getById(6)).thenReturn(null);
    assertCode("AUTH_REQUIRED", () -> identities.issueSession(bearer, null, ORIGIN));
  }

  @Test
  void registryLimitsFailExplicitlyAndCleanupReclaimsExpiredEntries() {
    properties.setMaxSessions(2);
    properties.setMaxTickets(2);
    identities = service();
    OnlineSessionGrant first = guest(null);
    OnlineSessionGrant second = guest(null);
    assertCode("CAPACITY_REACHED", () -> guest(null));
    consume(first);
    OnlineSessionGrant thirdTicket = guest(first.getCookieCredential());
    assertCode("CAPACITY_REACHED", () -> guest(second.getCookieCredential()));
    clock.advance(30000L);
    identities.cleanup();
    assertNotNull(guest(first.getCookieCredential()));
    assertCode("AUTH_REQUIRED", () -> consume(thirdTicket));
    clock.advance(86400000L);
    identities.cleanup();
    assertNotNull(guest(null));
  }

  @Test
  void accountMappingIsBoundedAndReleasedWhenNoSessionReferencesIt() {
    properties.setMaxAccounts(1);
    identities = service();
    String firstLogin = bearer(account(1));
    String secondLogin = bearer(account(2));
    OnlineSessionGrant first = identities.issueSession(firstLogin, null, ORIGIN);
    assertCode("CAPACITY_REACHED", () -> identities.issueSession(secondLogin, null, ORIGIN));
    guest(first.getCookieCredential());
    assertNotNull(identities.issueSession(secondLogin, null, ORIGIN));
  }

  @Test
  void accountSwitchReusesTheReleasedMappingSlotWhenRegistryIsFull() {
    properties.setMaxAccounts(1);
    identities = service();
    String firstLogin = bearer(account(1));
    String secondLogin = bearer(account(2));
    OnlineSessionGrant first = identities.issueSession(firstLogin, null, ORIGIN);
    OnlinePrincipal oldTab = consume(first);
    OnlineSessionGrant switched = identities.issueSession(secondLogin, first.getCookieCredential(), ORIGIN);
    assertNotEquals(first.getPlayer().getPlayerId(), switched.getPlayer().getPlayerId());
    assertFalse(identities.isActive(oldTab));
    assertNotNull(consume(switched));
    // A second browser still shares this mapping, so it cannot be replaced while that browser uses it.
    identities.issueSession(secondLogin, null, ORIGIN);
    assertCode("CAPACITY_REACHED", () -> identities.issueSession(firstLogin, switched.getCookieCredential(), ORIGIN));
  }

  @Test
  void rejectsMissingWildcardOrHostSuffixOriginsAndDuplicateCookies() {
    for (String origin : new String[] {null, "null", "*", "http://localhost:5173/", "http://localhost.evil.invalid:5173"}) {
      assertCode("ORIGIN_DENIED", () -> identities.issueSession(null, null, origin));
    }
    assertNull(OnlineIdentityService.readCookieCredential(null));
    assertCode("AUTH_REQUIRED", () -> OnlineIdentityService.readCookieCredential(new Cookie[] {
        new Cookie(OnlineIdentityService.COOKIE_NAME, "one"), new Cookie(OnlineIdentityService.COOKIE_NAME, "two")}));
  }

  private OnlineIdentityService service() { return new OnlineIdentityService(jwt, users, properties, clock, new SecureRandom()); }
  private OnlineSessionGrant guest(String cookie) { return identities.issueSession(null, cookie, ORIGIN); }
  private OnlinePrincipal consume(OnlineSessionGrant grant) { return identities.consumeTicket(grant.getWsTicket(), grant.getCookieCredential(), ORIGIN); }
  private User account(int id) {
    User user = new User(); user.setId(id); user.setStatus(1); user.setIsDeleted(0);
    user.setNickName("PRIVATE_PROFILE_NICK"); user.setUserName("PRIVATE_PROFILE_NAME"); user.setPhone("PRIVATE_PROFILE_PHONE");
    when(users.getById(id)).thenReturn(user);
    return user;
  }
  private String bearer(User user) { return "Bearer " + jwt.generateToken(user); }
  private void assertCode(String expected, Runnable action) {
    OnlineAccessException exception = assertThrows(OnlineAccessException.class, action::run);
    assertEquals(expected, exception.getCode());
    assertFalse(exception.getMessage().contains("Bearer"));
  }
  private static String repeat(String value, int count) { return String.join("", java.util.Collections.nCopies(count, value)); }

  private static final class MutableClock extends Clock {
    private long now;
    MutableClock(long now) { this.now = now; }
    void advance(long milliseconds) { now += milliseconds; }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return this; }
    @Override public Instant instant() { return Instant.ofEpochMilli(now); }
    @Override public long millis() { return now; }
  }
}
