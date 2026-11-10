package com.yushuai.yushuai_service.online.identity;

import com.yushuai.yushuai_service.entity.system.User;
import com.yushuai.yushuai_service.online.config.OnlineProperties;
import com.yushuai.yushuai_service.service.system.JwtService;
import com.yushuai.yushuai_service.service.system.SysUserService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded single-JVM identity registry. Cookie possession alone never restores an account login. */
@Service
public class OnlineIdentityService {
  public static final String COOKIE_NAME = "ONLINE_VISITOR";
  private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9_-]{43}");
  private final JwtService jwtService;
  private final SysUserService users;
  private final OnlineProperties properties;
  private final Clock clock;
  private final SecureRandom random;
  private final Object lock = new Object();
  // Keys are SHA-256 digests, so the registry never retains raw cookie or ticket credentials.
  private final Map<String, Session> sessions = new HashMap<String, Session>();
  private final Map<String, Ticket> tickets = new HashMap<String, Ticket>();
  private final Map<Integer, OnlinePlayer> accounts = new HashMap<Integer, OnlinePlayer>();

  @Autowired
  public OnlineIdentityService(JwtService jwtService, SysUserService users, OnlineProperties properties) {
    this(jwtService, users, properties, Clock.systemUTC(), new SecureRandom());
  }

  OnlineIdentityService(JwtService jwtService, SysUserService users, OnlineProperties properties,
      Clock clock, SecureRandom random) {
    properties.validate();
    this.jwtService = jwtService;
    this.users = users;
    this.properties = properties;
    this.clock = clock;
    this.random = random;
  }

  public OnlineSessionGrant issueSession(String optionalAuthorization, String cookieCredential, String origin) {
    properties.requireEnabled();
    properties.requireAllowedOrigin(origin);
    properties.cookieSecureFor(origin);
    // JWT verification and the account lookup are I/O boundaries and stay outside the registry lock.
    AuthenticatedAccount account = authenticate(optionalAuthorization);
    synchronized (lock) {
      long now = clock.millis();
      cleanupLocked(now);
      if (account != null && account.expiresAt <= now) { throw authRequired(); }
      String credential = cookieCredential;
      String sessionKey = validCredential(credential) ? digest(credential) : null;
      Session session = sessionKey == null ? null : sessions.get(sessionKey);
      if (session == null) {
        if (sessions.size() >= properties.getMaxSessions() || tickets.size() >= properties.getMaxTickets()) {
          throw capacity();
        }
        // Unknown/stale cookie values only create a new guest capability, never a chosen identity.
        do { credential = randomCredential(); sessionKey = digest(credential); } while (sessions.containsKey(sessionKey));
        session = new Session(newPlayer("guest"), now + properties.getSessionTtlMs());
      }

      Integer accountId = account == null ? null : account.id;
      OnlinePlayer player = session.guestPlayer;
      Integer replacedAccountId = null;
      if (accountId != null) {
        player = accounts.get(accountId);
        if (player == null) {
          if (accounts.size() >= properties.getMaxAccounts()) {
            // Replacing this browser's last reference does not consume another account-map slot.
            // Decide before mutating either map so a rejected transition keeps the old binding coherent.
            if (session.accountId == null || accountReferencedElsewhere(session.accountId, session)) { throw capacity(); }
            replacedAccountId = session.accountId;
          }
          player = newPlayer("user");
        }
      }
      boolean identityChanged = session.accountId == null ? accountId != null : !session.accountId.equals(accountId);
      if (identityChanged) {
        // This invalidates every old tab and unused ticket atomically, including account -> guest logout.
        session.generation++;
      }
      session.accountId = accountId;
      session.activePlayer = player;
      if (replacedAccountId != null) { accounts.remove(replacedAccountId); }
      if (accountId != null) { accounts.put(accountId, player); }
      sessions.put(sessionKey, session);
      cleanupLocked(now);
      if (tickets.size() >= properties.getMaxTickets()) { throw capacity(); }

      long authExpiresAt = account == null ? session.expiresAt : Math.min(session.expiresAt, account.expiresAt);
      if (authExpiresAt <= now) { throw authRequired(); }
      OnlinePrincipal principal = new OnlinePrincipal(player, sessionKey, session.generation, authExpiresAt);
      long ticketExpiresAt = Math.min(now + properties.getTicketTtlMs(), authExpiresAt);
      String ticket;
      String ticketKey;
      do { ticket = randomCredential(); ticketKey = digest(ticket); } while (tickets.containsKey(ticketKey));
      tickets.put(ticketKey, new Ticket(principal, origin, ticketExpiresAt));
      long cookieMaxAgeSeconds = Math.max(1L, (session.expiresAt - now) / 1000L);
      return new OnlineSessionGrant(player, ticket, ticketExpiresAt, credential, cookieMaxAgeSeconds);
    }
  }

  public OnlinePrincipal consumeTicket(String ticket, String cookieCredential, String origin) {
    properties.requireEnabled();
    properties.requireAllowedOrigin(origin);
    if (!validCredential(ticket) || !validCredential(cookieCredential)) { throw authRequired(); }
    synchronized (lock) {
      long now = clock.millis();
      cleanupLocked(now);
      String ticketKey = digest(ticket);
      Ticket grant = tickets.get(ticketKey);
      if (grant == null || !grant.origin.equals(origin)
          || !grant.principal.sessionKey.equals(digest(cookieCredential)) || !activeLocked(grant.principal, now)) {
        throw authRequired();
      }
      // A successful consume and removal are one transaction: only one competing handshake can win.
      tickets.remove(ticketKey);
      return grant.principal;
    }
  }

  public boolean isActive(OnlinePrincipal principal) {
    if (!properties.isEnabled()) { return false; }
    synchronized (lock) { return activeLocked(principal, clock.millis()); }
  }

  public void cleanup() {
    synchronized (lock) { cleanupLocked(clock.millis()); }
  }

  public static String readCookieCredential(Cookie[] cookies) {
    String credential = null;
    if (cookies != null) {
      for (Cookie cookie : cookies) {
        if (COOKIE_NAME.equals(cookie.getName())) {
          if (credential != null) { throw authRequired(); }
          credential = cookie.getValue();
        }
      }
    }
    return credential;
  }

  private AuthenticatedAccount authenticate(String authorization) {
    if (authorization == null) { return null; }
    if (!authorization.startsWith("Bearer ") || authorization.length() <= 7 || authorization.length() > 4096) {
      throw authRequired();
    }
    try {
      Claims claims = jwtService.parseToken(authorization.substring(7));
      Date expiration = claims.getExpiration();
      Integer id = claims.get("userId", Integer.class);
      if (id == null && claims.getSubject() != null) { id = Integer.valueOf(claims.getSubject()); }
      if (id == null || id <= 0 || expiration == null || expiration.getTime() <= clock.millis()) { throw authRequired(); }
      User user = users.getById(id);
      if (user == null || !id.equals(user.getId()) || !Integer.valueOf(1).equals(user.getStatus())
          || Integer.valueOf(1).equals(user.getIsDeleted())) { throw authRequired(); }
      return new AuthenticatedAccount(id, expiration.getTime());
    } catch (OnlineAccessException ex) {
      throw ex;
    } catch (JwtException | IllegalArgumentException ex) {
      throw authRequired();
    } catch (RuntimeException ex) {
      throw new OnlineAccessException("SERVER_ERROR", "身份验证暂不可用", HttpStatus.SERVICE_UNAVAILABLE, true, 1000L);
    }
  }

  private boolean activeLocked(OnlinePrincipal principal, long now) {
    if (principal == null || now >= principal.expiresAt) { return false; }
    Session session = sessions.get(principal.sessionKey);
    return session != null && now < session.expiresAt && session.generation == principal.generation
        && session.activePlayer.getPlayerId().equals(principal.getName());
  }

  private boolean accountReferencedElsewhere(Integer accountId, Session replacedSession) {
    for (Session candidate : sessions.values()) {
      if (candidate != replacedSession && accountId.equals(candidate.accountId)) { return true; }
    }
    return false;
  }

  private void cleanupLocked(long now) {
    Iterator<Session> sessionIterator = sessions.values().iterator();
    while (sessionIterator.hasNext()) {
      if (now >= sessionIterator.next().expiresAt) { sessionIterator.remove(); }
    }
    Iterator<Ticket> ticketIterator = tickets.values().iterator();
    while (ticketIterator.hasNext()) {
      Ticket ticket = ticketIterator.next();
      if (now >= ticket.expiresAt || !activeLocked(ticket.principal, now)) { ticketIterator.remove(); }
    }
    Set<Integer> referencedAccounts = new HashSet<Integer>();
    for (Session session : sessions.values()) {
      if (session.accountId != null) { referencedAccounts.add(session.accountId); }
    }
    accounts.keySet().retainAll(referencedAccounts);
  }

  private OnlinePlayer newPlayer(String kind) {
    String id = "p_" + randomCredential();
    // Even a user's chosen nickname might contain a phone/email: public names use no profile data.
    return new OnlinePlayer(id, ("guest".equals(kind) ? "访客" : "用户") + id.substring(2, 10), kind);
  }

  private String randomCredential() {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private boolean validCredential(String value) { return value != null && CREDENTIAL.matcher(value).matches(); }

  private String digest(String value) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is unavailable");
    }
  }

  private static OnlineAccessException authRequired() {
    return new OnlineAccessException("AUTH_REQUIRED", "身份已失效，请重新连接", HttpStatus.UNAUTHORIZED, false, null);
  }

  private OnlineAccessException capacity() {
    return new OnlineAccessException("CAPACITY_REACHED", "在线身份服务暂时已满", HttpStatus.SERVICE_UNAVAILABLE, true, 1000L);
  }

  private static final class AuthenticatedAccount {
    final Integer id;
    final long expiresAt;
    AuthenticatedAccount(Integer id, long expiresAt) { this.id = id; this.expiresAt = expiresAt; }
  }

  private static final class Session {
    final OnlinePlayer guestPlayer;
    final long expiresAt;
    OnlinePlayer activePlayer;
    Integer accountId;
    long generation = 1L;
    Session(OnlinePlayer guestPlayer, long expiresAt) {
      this.guestPlayer = guestPlayer;
      this.activePlayer = guestPlayer;
      this.expiresAt = expiresAt;
    }
  }

  private static final class Ticket {
    final OnlinePrincipal principal;
    final String origin;
    final long expiresAt;
    Ticket(OnlinePrincipal principal, String origin, long expiresAt) {
      this.principal = principal;
      this.origin = origin;
      this.expiresAt = expiresAt;
    }
  }
}
