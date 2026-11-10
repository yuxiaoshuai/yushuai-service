package com.yushuai.yushuai_service.online.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** Real loopback HTTP and native WS; imports only online and an inert test account service. */
@SpringBootTest(classes = OnlineTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=online-isolated-test", "server.address=127.0.0.1",
                "yushuai.online.cookie-secure=false", "logging.level.org.springframework.web.socket=WARN"})
class OnlineLobbyIntegrationTest {
    static { System.setProperty("sun.net.http.allowRestrictedHeaders", "true"); }
    private static final String ORIGIN = "http://localhost:5173";
    private final ObjectMapper json = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;

    @BeforeEach void httpClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setOutputStreaming(false);
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(5000);
        http.getRestTemplate().setRequestFactory(factory);
    }

    @Test void anonymousInviteAcceptReadyAndAuthoritativeLoadingWithoutFakeGame() throws Exception {
        try (Peer host = peer(null); Peer guest = peer(null)) {
            JsonNode room = create(host, 4);
            assertEquals("坦克大战", room.path("payload").path("gameTitle").asText());
            assertEquals(2, room.path("payload").path("minPlayers").asInt());
            JsonNode invitation = invite(host, guest, room);
            assertEquals(host.playerId, invitation.path("sender").path("playerId").asText());
            assertEquals(guest.playerId, invitation.path("target").path("playerId").asText());
            assertEquals(30000, invitation.path("expiresAt").asLong() - invitation.path("createdAt").asLong());
            assertEquals("room.absent", current(guest).path("type").asText(), "Receiving an invite does not join");
            assertAck(guest.request("invite.respond", obj().put("inviteId", invitation.path("inviteId").asText()).put("accept", true), null));
            JsonNode memberRoom = current(guest);
            assertEquals(room.path("roomId"), memberRoom.path("roomId"));
            assertEquals(2, memberRoom.path("payload").path("members").size());
            assertAck(host.request("room.ready", obj().put("ready", true), context(current(host))));
            assertAck(guest.request("room.ready", obj().put("ready", true), context(memberRoom)));
            assertAck(host.request("room.start", obj(), context(room)));
            JsonNode loading = host.await(m -> m.path("type").asText().equals("game.loading"));
            assertFalse(loading.path("matchId").asText().isEmpty());
            assertEquals("loading", current(guest).path("payload").path("state").asText());
            JsonNode loadedContext = context(current(host));
            ((ObjectNode) loadedContext).put("matchId", loading.path("matchId").asText());
            JsonNode response = host.request("game.loaded", obj().put("rulesVersion", "tank-v1").put("mapId", "arena-v1"), loadedContext);
            assertAck(response);
            assertEquals("loading", current(guest).path("payload").path("state").asText());
        }
    }

    @Test void oneTabNotifiesDeclineAndCancelSynchronizeWhileOutsiderIsRejected() throws Exception {
        try (Peer host = peer(null); Peer guest = peer(null); Peer recent = peer(guest.cookie); Peer outsider = peer(null)) {
            JsonNode room = create(host, 4);
            assertAck(guest.request("connection.activity", obj().put("active", false), null));
            assertAck(recent.request("connection.activity", obj().put("active", true), null));
            JsonNode invitation = invite(host, guest, room);
            String id = invitation.path("inviteId").asText();
            assertFalse(guest.invitation(id).path("payload").path("notify").asBoolean());
            assertTrue(recent.invitation(id).path("payload").path("notify").asBoolean());
            JsonNode forbidden = outsider.request("invite.respond", obj().put("inviteId", id).put("accept", true), null);
            assertEquals("FORBIDDEN", forbidden.path("payload").path("code").asText());
            assertAck(outsider.request("online.sync", obj(), null));
            String requestId = guest.nextId();
            ObjectNode decision = obj().put("inviteId", id).put("accept", false);
            assertAck(guest.request("invite.respond", decision, null, requestId));
            assertEquals("declined", recent.invitation(id).path("payload").path("invite").path("state").asText());
            JsonNode duplicate = guest.request("invite.respond", decision, null, requestId);
            assertAck(duplicate);
            assertTrue(duplicate.path("payload").path("duplicate").asBoolean());
            assertEquals("room.absent", current(guest).path("type").asText());
            Thread.sleep(2100); // Exercise the configured real 2s sender cooldown, no production override.
            JsonNode second = invite(host, guest, room);
            String secondId = second.path("inviteId").asText();
            assertAck(host.request("invite.cancel", obj().put("inviteId", secondId), context(room)));
            JsonNode terminal = recent.await(m -> isInvitation(m, secondId) && m.path("payload").path("invite").path("state").asText().equals("cancelled"));
            assertFalse(terminal.path("payload").path("notify").asBoolean());
        }
    }

    @Test void concurrentLastSeatAcceptanceCannotOverfillAndHostLeavingTransfersOwnership() throws Exception {
        try (Peer host = peer(null); Peer a = peer(null); Peer b = peer(null)) {
            JsonNode room = create(host, 2);
            JsonNode first = invite(host, a, room);
            Thread.sleep(2100);
            JsonNode second = invite(host, b, room);
            List<JsonNode> results = raceAccept(a, first, b, second);
            assertEquals(1, results.stream().filter(r -> "ack".equals(r.path("type").asText())).count());
            JsonNode actual = current(host);
            assertEquals(2, actual.path("payload").path("members").size());
            Peer winner = "ack".equals(results.get(0).path("type").asText()) ? a : b;
            Peer loser = winner == a ? b : a;
            assertEquals("room.absent", current(loser).path("type").asText());
            assertAck(host.request("room.leave", obj(), context(actual)));
            JsonNode transferred = current(winner);
            assertEquals("waiting", transferred.path("payload").path("state").asText());
            assertEquals(winner.playerId, transferred.path("payload").path("ownerPlayerId").asText());
            assertEquals(1, transferred.path("payload").path("members").size());
            assertAck(winner.request("room.leave", obj(), context(transferred)));
            assertEquals("room.absent", current(winner).path("type").asText());
        }
    }

    @Test void twoRoomsRacingForOneIdentityAcrossTabsProduceOneMembership() throws Exception {
        try (Peer firstHost = peer(null); Peer secondHost = peer(null); Peer target = peer(null); Peer otherTab = peer(target.cookie)) {
            JsonNode firstRoom = create(firstHost, 4);
            JsonNode secondRoom = create(secondHost, 4);
            JsonNode first = invite(firstHost, target, firstRoom);
            JsonNode second = invite(secondHost, target, secondRoom);
            List<JsonNode> results = raceAccept(target, first, otherTab, second);
            assertEquals(1, results.stream().filter(r -> "ack".equals(r.path("type").asText())).count());
            JsonNode view = current(target);
            JsonNode otherView = current(otherTab);
            assertEquals(view.path("roomId"), otherView.path("roomId"));
            int count = current(firstHost).path("payload").path("members").size()
                    + current(secondHost).path("payload").path("members").size();
            assertEquals(3, count, "Two hosts plus exactly one target seat");
            assertEquals(2, view.path("payload").path("members").size());
        }
    }

    private List<JsonNode> raceAccept(Peer a, JsonNode first, Peer b, JsonNode second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<JsonNode> one = pool.submit(() -> { start.await(); return a.request("invite.respond", obj().put("inviteId", first.path("inviteId").asText()).put("accept", true), null); });
            Future<JsonNode> two = pool.submit(() -> { start.await(); return b.request("invite.respond", obj().put("inviteId", second.path("inviteId").asText()).put("accept", true), null); });
            start.countDown();
            return Arrays.asList(one.get(6, TimeUnit.SECONDS), two.get(6, TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
    }

    private JsonNode create(Peer peer, int capacity) throws Exception {
        assertAck(peer.request("room.create", obj().put("gameId", "tank-battle").put("capacity", capacity), null));
        return current(peer);
    }
    private JsonNode current(Peer peer) throws Exception {
        assertAck(peer.request("room.current", obj(), null));
        return peer.await(m -> Arrays.asList("room.snapshot", "room.absent").contains(m.path("type").asText()));
    }
    private JsonNode invite(Peer sender, Peer target, JsonNode room) throws Exception {
        assertAck(sender.request("invite.send", obj().put("targetPlayerId", target.playerId).put("gameId", "tank-battle"), context(room)));
        return sender.await(m -> "invite.updated".equals(m.path("type").asText())
                && target.playerId.equals(m.path("payload").path("invite").path("targetPlayerId").asText())
                && "pending".equals(m.path("payload").path("invite").path("state").asText())).path("payload").path("invite");
    }
    private ObjectNode context(JsonNode room) {
        return obj().put("roomId", room.path("roomId").asText())
                .put("controlEpoch", room.path("payload").path("selfControl").path("controlEpoch").asLong());
    }
    private ObjectNode obj() { return json.createObjectNode(); }
    private void assertAck(JsonNode frame) { assertEquals("ack", frame.path("type").asText(), frame.path("payload").path("code").asText()); }
    private boolean isInvitation(JsonNode frame, String inviteId) {
        return "invite.updated".equals(frame.path("type").asText()) && inviteId.equals(frame.path("payload").path("invite").path("inviteId").asText());
    }

    private Peer peer(String existingCookie) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(ORIGIN);
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (existingCookie != null) headers.set(HttpHeaders.COOKIE, existingCookie);
        ResponseEntity<String> grant = http.exchange("/api/online/session", HttpMethod.POST, new HttpEntity<String>("{}", headers), String.class);
        assertEquals(HttpStatus.OK, grant.getStatusCode());
        JsonNode body = json.readTree(grant.getBody());
        Peer peer = new Peer();
        peer.cookie = grant.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0];
        peer.playerId = body.path("player").path("playerId").asText();
        WebSocketHttpHeaders ws = new WebSocketHttpHeaders();
        ws.setOrigin(ORIGIN);
        ws.set(HttpHeaders.COOKIE, peer.cookie);
        ws.setSecWebSocketProtocol(Arrays.asList("online-v1", "ticket." + body.path("wsTicket").asText()));
        peer.socket = new StandardWebSocketClient().doHandshake(peer, ws, URI.create("ws://127.0.0.1:" + port + "/ws/online")).get(5, TimeUnit.SECONDS);
        peer.send("connection.hello", obj().put("tabId", "tab_" + UUID.randomUUID().toString()), null, peer.nextId());
        peer.await(m -> "connection.welcome".equals(m.path("type").asText()));
        assertAck(peer.request("online.subscribe", obj(), null));
        peer.await(m -> "online.snapshot".equals(m.path("type").asText()));
        return peer;
    }

    private final class Peer extends TextWebSocketHandler implements AutoCloseable {
        final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>(512);
        WebSocketSession socket;
        String cookie, playerId;
        String nextId() { return UUID.randomUUID().toString(); }
        @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) { messages.add(validator.parse(message.getPayload(), "s2c")); }
        void send(String type, JsonNode payload, JsonNode context, String id) throws Exception {
            ObjectNode frame = obj().put("version", 1).put("type", type).put("requestId", id);
            if (context != null) frame.setAll((ObjectNode) context);
            frame.set("payload", payload);
            socket.sendMessage(new TextMessage(json.writeValueAsString(frame)));
        }
        JsonNode request(String type, JsonNode payload, JsonNode context) throws Exception { return request(type, payload, context, nextId()); }
        JsonNode request(String type, JsonNode payload, JsonNode context, String id) throws Exception {
            send(type, payload, context, id);
            return await(m -> id.equals(m.path("requestId").asText()) && Arrays.asList("ack", "error").contains(m.path("type").asText()));
        }
        JsonNode invitation(String id) throws Exception { return await(m -> isInvitation(m, id)); }
        JsonNode await(Predicate<JsonNode> predicate) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                JsonNode frame = messages.poll(100, TimeUnit.MILLISECONDS);
                if (frame != null && predicate.test(frame)) return frame;
            }
            throw new AssertionError("Timed out waiting for an online response");
        }
        @Override public void close() throws Exception { if (socket != null && socket.isOpen()) socket.close(); }
    }
}
