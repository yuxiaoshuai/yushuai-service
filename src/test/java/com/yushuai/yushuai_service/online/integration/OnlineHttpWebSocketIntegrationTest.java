package com.yushuai.yushuai_service.online.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import com.yushuai.yushuai_service.service.system.JwtService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = OnlineTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=online-isolated-test", "server.address=127.0.0.1",
                "yushuai.online.cookie-secure=false", "logging.level.org.springframework.web.socket=WARN"})
class OnlineHttpWebSocketIntegrationTest {
    static {
        // Java 8 HttpURLConnection otherwise silently drops the browser's Origin header.
        // This property belongs only to the test client JVM, never the server configuration.
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true");
    }
    private static final String ORIGIN = "http://localhost:5173";
    private final ObjectMapper mapper = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;
    @Autowired private JwtService jwtService;

    @BeforeEach
    void configureTestHttpClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        // Buffered requests let the JDK return an intentional 401 instead of HttpRetryException.
        factory.setOutputStreaming(false);
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(5000);
        http.getRestTemplate().setRequestFactory(factory);
    }

    @Test
    void realSocketsAggregateTabsAndPublishOrderedPresence() throws Exception {
        Grant a = grant(null, null);
        Grant b = grant(null, null);
        assertFalse(a.playerId.equals(b.playerId));
        try (Peer one = open(a, "tab_a"); Peer two = open(b, "tab_b")) {
            one.subscribe();
            two.subscribe();
            assertEquals(2, one.snapshot().path("payload").path("players").size());
            Grant sameVisitor = grant(a.cookie, null);
            assertEquals(a.playerId, sameVisitor.playerId);
            try (Peer extraTab = open(sameVisitor, "a_different_or_forged_tab_id")) {
                extraTab.subscribe();
                JsonNode beforeClose = extraTab.snapshot();
                assertEquals(2, beforeClose.path("payload").path("players").size());
                long revision = beforeClose.path("payload").path("revision").asLong();
                one.close();
                JsonNode stillPresent = extraTab.snapshot();
                assertEquals(2, stillPresent.path("payload").path("players").size());
                assertEquals(revision, stillPresent.path("payload").path("revision").asLong());
            }
            JsonNode delta = two.awaitRemoval(a.playerId);
            assertEquals(delta.path("payload").path("baseRevision").asLong() + 1,
                    delta.path("payload").path("revision").asLong());
            assertEquals(1, two.snapshot().path("payload").path("players").size());
        }
    }

    @Test
    void ticketsAreOneUseCookieBoundAndOriginBound() throws Exception {
        Grant a = grant(null, null);
        try (Peer peer = open(a, "tab_one")) {
            assertThrows(Exception.class, () -> handshake(a, a.cookie, ORIGIN));
        }
        Grant fresh = grant(a.cookie, null);
        assertThrows(Exception.class, () -> handshake(fresh, "ONLINE_VISITOR=forged", ORIGIN));
        Grant freshForOrigin = grant(a.cookie, null);
        assertThrows(Exception.class, () -> handshake(freshForOrigin, freshForOrigin.cookie, "https://attacker.invalid"));
    }

    @Test
    void optionalRealJwtAuthenticatesAccountAndOldGenerationLosesOnlineAccess() throws Exception {
        Grant visitor = grant(null, null);
        String accountToken = jwtService.generateToken(OnlineTestApplication.testUser(17, 1));
        try (Peer oldVisitor = open(visitor, "before_login")) {
            oldVisitor.subscribe();
            Grant account = grant(visitor.cookie, accountToken);
            assertEquals("user", account.body.path("player").path("identityKind").asText());
            assertFalse(account.playerId.equals(visitor.playerId));
            Grant secondBrowser = grant(null, accountToken);
            assertEquals(account.playerId, secondBrowser.playerId);
            oldVisitor.send("online.sync", mapper.createObjectNode());
            assertEquals(4001, oldVisitor.closed.poll(5, TimeUnit.SECONDS).getCode());
            try (Peer loggedIn = open(account, "logged_in")) {
                loggedIn.subscribe();
                Grant loggedOut = grant(account.cookie, null);
                assertEquals(visitor.playerId, loggedOut.playerId);
                loggedIn.send("online.sync", mapper.createObjectNode());
                assertEquals(4001, loggedIn.closed.poll(5, TimeUnit.SECONDS).getCode());
            }
        }
        String disabled = jwtService.generateToken(OnlineTestApplication.testUser(18, 0));
        assertEquals(HttpStatus.UNAUTHORIZED, request("{}", null, disabled, ORIGIN, HttpMethod.POST).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, request("{}", null, "forged-account-jwt", ORIGIN, HttpMethod.POST).getStatusCode());
    }

    @Test
    void visitorCookieAndTicketCannotAuthenticateAnAccountApi() throws Exception {
        Grant guest = grant(null, null);
        for (String capability : new String[] {guest.cookie.substring(guest.cookie.indexOf('=') + 1), guest.body.path("wsTicket").asText()}) {
            HttpHeaders headers = new HttpHeaders(); headers.setBearerAuth(capability);
            assertEquals(HttpStatus.UNAUTHORIZED, http.exchange("/api/online/private-check", HttpMethod.GET,
                    new HttpEntity<String>(null, headers), String.class).getStatusCode());
            assertEquals(HttpStatus.UNAUTHORIZED, request("{}", guest.cookie, capability, ORIGIN, HttpMethod.POST).getStatusCode());
        }
        try (Peer peer = open(guest, "still-valid-after-purpose-misuse")) { peer.subscribe(); }
    }

    @Test
    void onlyExactPostIsPublicAndClientIdsCannotChooseIdentity() throws Exception {
        Grant guest = grant(null, null);
        assertEquals(HttpStatus.UNAUTHORIZED, request(null, guest.cookie, null, ORIGIN, HttpMethod.GET).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST,
                request("{\"playerId\":\"someone_else\"}", guest.cookie, null, ORIGIN, HttpMethod.POST).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, request("{}", null, null, "https://attacker.invalid", HttpMethod.POST).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, request("{}", null, null, null, HttpMethod.POST).getStatusCode());
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.COOKIE, guest.cookie);
        ResponseEntity<String> protectedResponse = http.exchange("/api/online/private-check", HttpMethod.GET,
                new HttpEntity<String>(null, headers), String.class);
        assertEquals(HttpStatus.UNAUTHORIZED, protectedResponse.getStatusCode());
        try (Peer peer = open(grant(guest.cookie, null), "attacker_controlled_tab")) {
            ObjectNode payload = mapper.createObjectNode().put("playerId", "someone_else");
            peer.send("online.sync", payload);
            assertEquals("INVALID_MESSAGE", peer.await("error").path("payload").path("code").asText());
        }
    }

    private ResponseEntity<String> request(String body, String cookie, String token, String origin, HttpMethod method) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (origin != null) headers.setOrigin(origin);
        if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie);
        if (token != null) headers.setBearerAuth(token);
        return http.exchange("/api/online/session", method, new HttpEntity<String>(body, headers), String.class);
    }

    private Grant grant(String cookie, String token) throws Exception {
        ResponseEntity<String> response = request("{}", cookie, token, ORIGIN, HttpMethod.POST);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        JsonNode body = mapper.readTree(response.getBody());
        assertTrue(body.path("wsTicket").asText().matches("[A-Za-z0-9_-]{43}"), "A random ticket is required");
        assertTrue(body.path("player").size() == 3, "Public identity must contain exactly three fields");
        String setCookie = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertNotNull(setCookie);
        assertTrue(setCookie.contains("HttpOnly") && setCookie.contains("SameSite=Lax"));
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        return new Grant(body, setCookie.split(";", 2)[0]);
    }

    private Peer open(Grant grant, String tabId) throws Exception {
        Peer peer = handshake(grant, grant.cookie, ORIGIN);
        peer.send("connection.hello", mapper.createObjectNode().put("tabId", tabId));
        assertEquals(grant.playerId, peer.await("connection.welcome").path("payload").path("player").path("playerId").asText());
        return peer;
    }

    private Peer handshake(Grant grant, String cookie, String origin) throws Exception {
        Peer peer = new Peer();
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin(origin);
        headers.set(HttpHeaders.COOKIE, cookie);
        headers.setSecWebSocketProtocol(Arrays.asList("online-v1", "ticket." + grant.body.path("wsTicket").asText()));
        peer.session = new StandardWebSocketClient().doHandshake(peer, headers,
                URI.create("ws://127.0.0.1:" + port + "/ws/online")).get(5, TimeUnit.SECONDS);
        assertEquals("online-v1", peer.session.getAcceptedProtocol());
        return peer;
    }

    private static final class Grant {
        final JsonNode body;
        final String cookie;
        final String playerId;
        Grant(JsonNode body, String cookie) { this.body = body; this.cookie = cookie; this.playerId = body.path("player").path("playerId").asText(); }
    }

    private final class Peer extends TextWebSocketHandler implements AutoCloseable {
        final BlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>(256);
        final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>(2);
        WebSocketSession session;
        final String requestPrefix = UUID.randomUUID().toString();
        int sequence;

        @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            inbox.add(validator.parse(message.getPayload(), "s2c"));
        }
        @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) { closed.offer(status); }
        void send(String type, JsonNode payload) throws Exception {
            ObjectNode message = mapper.createObjectNode().put("version", 1).put("type", type).put("requestId", requestPrefix + "_" + ++sequence);
            message.set("payload", payload);
            session.sendMessage(new TextMessage(mapper.writeValueAsString(message)));
        }
        void subscribe() throws Exception { send("online.subscribe", mapper.createObjectNode()); await("online.snapshot"); }
        JsonNode snapshot() throws Exception { send("online.sync", mapper.createObjectNode()); return await("online.snapshot"); }
        JsonNode await(String type) throws Exception {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < until) {
                JsonNode message = inbox.poll(100, TimeUnit.MILLISECONDS);
                if (message != null && type.equals(message.path("type").asText())) return message;
            }
            throw new AssertionError("Timed out waiting for " + type);
        }
        JsonNode awaitRemoval(String playerId) throws Exception {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < until) {
                JsonNode delta = await("online.delta");
                for (JsonNode removed : delta.path("payload").path("removedPlayerIds")) {
                    if (playerId.equals(removed.asText())) return delta;
                }
            }
            throw new AssertionError("Expected the last connection to remove its player");
        }
        @Override public void close() throws Exception { if (session != null && session.isOpen()) session.close(); }
    }
}
