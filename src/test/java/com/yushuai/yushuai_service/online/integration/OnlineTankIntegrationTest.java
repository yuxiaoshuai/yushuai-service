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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** Real loopback HTTP/native WS and real server ticks, using the isolated online-only context without a database. */
@SpringBootTest(classes = OnlineTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=online-isolated-test", "server.address=127.0.0.1",
                "yushuai.online.cookie-secure=false", "logging.level.org.springframework.web.socket=WARN"})
class OnlineTankIntegrationTest {
    static { System.setProperty("sun.net.http.allowRestrictedHeaders", "true"); }
    private static final String ORIGIN = "http://localhost:5173";
    private final ObjectMapper json = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;

    @BeforeEach void configureHttpClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setOutputStreaming(false); factory.setConnectTimeout(5000); factory.setReadTimeout(5000);
        http.getRestTemplate().setRequestFactory(factory);
    }

    @Test void automaticTicksExpireIntentAndRecoverIdentityControlAndDestroyedTerrain() throws Exception {
        try (Peer host = peer(null); Peer guest = peer(null)) {
            Match match = start(host, guest);
            JsonNode initial = host.await(snapshotAt(match, 0));
            assertEquals(initial.path("payload"), guest.await(snapshotAt(match, 0)).path("payload"));
            assertEquals(5400, initial.path("payload").path("remainingTicks").asInt());
            assertEquals(2, initial.path("payload").path("tanks").size());
            JsonNode automatic = host.await(frame -> snapshot(match).test(frame) && frame.path("serverTick").asInt() >= 2);
            assertEquals(0, tank(automatic.path("payload"), host.playerId).path("lastInputSeq").asInt());
            int initialX = tank(initial.path("payload"), host.playerId).path("x").asInt();
            host.input(match, "right", false);
            JsonNode applied = host.await(frame -> snapshot(match).test(frame) && tank(frame.path("payload"), host.playerId).path("lastInputSeq").asInt() == 1);
            int x = tank(applied.path("payload"), host.playerId).path("x").asInt();
            assertTrue(x > initialX); assertEquals(0, (x - initialX) % 3000);
            assertTrue(x - initialX <= 3000 * applied.path("serverTick").asInt(), "An input cannot teleport the tank");
            JsonNode stopped = host.await(frame -> snapshot(match).test(frame) && frame.path("serverTick").asInt() >= applied.path("serverTick").asInt() + 12);
            JsonNode stillStopped = host.await(frame -> snapshot(match).test(frame) && frame.path("serverTick").asInt() >= stopped.path("serverTick").asInt() + 8);
            assertEquals(tank(stopped.path("payload"), host.playerId).path("x"), tank(stillStopped.path("payload"), host.playerId).path("x"));

            // Reach the real row-4 brick through normal movement and fire; recovery must include a nonempty full terrain state.
            JsonNode damaged;
            try (InputPump input = new InputPump(match, host, guest, "right", false, "none", false)) {
                host.await(frame -> snapshot(match).test(frame) && tank(frame.path("payload"), host.playerId).path("x").asInt() >= 162000);
                input.host.set(new Intent("down", true));
                damaged = host.await(frame -> snapshot(match).test(frame) && frame.path("payload").path("terrainRevision").asInt() > 0);
                input.check();
            }
            assertFalse(damaged.path("payload").path("destroyedBricks").isEmpty());
            host.close();
            guest.await(frame -> "room.snapshot".equals(frame.path("type").asText()) && match.roomId.equals(frame.path("roomId").asText())
                    && !member(frame.path("payload"), host.playerId).path("connected").asBoolean(true));
            try (Peer resumed = peer(host.cookie)) {
                assertEquals(host.playerId, resumed.playerId);
                assertAck(resumed.request("game.recover", obj().put("lastServerTick", damaged.path("serverTick").asInt()), match.reference()));
                JsonNode recovered = resumed.await(frame -> "game.recovered".equals(frame.path("type").asText()) && match.matchId.equals(frame.path("matchId").asText()));
                JsonNode payload = recovered.path("payload");
                assertTrue(payload.path("controlEpoch").asLong() > match.hostEpoch);
                assertTrue(payload.path("selfControl").path("canControl").asBoolean());
                assertEquals(match.staticMap, payload.path("staticMap"));
                assertEquals("arena-v1", payload.path("mapId").asText());
                assertEquals(match.seed, payload.path("seed").asLong());
                assertEquals(payload.path("snapshot").path("destroyedBricks").size(), payload.path("snapshot").path("terrainRevision").asInt());
                for (JsonNode brick : damaged.path("payload").path("destroyedBricks"))
                    assertTrue(contains(payload.path("snapshot").path("destroyedBricks"), brick));
                assertEquals(2, payload.path("snapshot").path("tanks").size());
                assertTrue(tank(payload.path("snapshot"), host.playerId).path("connected").asBoolean());
                assertEquals(0, tank(payload.path("snapshot"), host.playerId).path("lastInputSeq").asInt());
                assertTrue(payload.path("result").isNull());
                assertAck(guest.request("room.leave", obj(), match.roomControl(guest)));
                JsonNode finished = resumed.await(frame -> "game.finished".equals(frame.path("type").asText()) && match.matchId.equals(frame.path("matchId").asText()));
                assertEquals("last_alive", finished.path("payload").path("reason").asText());
                assertEquals(host.playerId, finished.path("payload").path("winnerPlayerId").asText());
                assertTrue(finished.path("serverTick").asInt() > recovered.path("serverTick").asInt());
                resumed.check(); guest.check();
            }
        }
    }

    @Test void forgedCoordinatesHealthAndHitClaimsAreRejectedBeforeGameInputDispatch() throws Exception {
        try (Peer host = peer(null); Peer guest = peer(null)) {
            Match match = start(host, guest); host.await(snapshotAt(match, 0)); guest.await(snapshotAt(match, 0));
            ObjectNode context = match.gameControl(host).put("inputSeq", 1);
            host.send("game.input", obj().put("direction", "none").put("fire", false).put("x", 0).put("hp", 999).put("hitPlayerId", guest.playerId), context, host.id());
            JsonNode error = host.await(frame -> "error".equals(frame.path("type").asText()));
            assertEquals("INVALID_MESSAGE", error.path("payload").path("code").asText());
            CloseStatus status = host.closed.poll(5, TimeUnit.SECONDS);
            assertNotNull(status); assertEquals(1008, status.getCode());
            JsonNode unaffected = guest.await(frame -> snapshot(match).test(frame) && !tank(frame.path("payload"), host.playerId).path("connected").asBoolean(true));
            assertEquals(3, tank(unaffected.path("payload"), host.playerId).path("hp").asInt());
            assertEquals(3, tank(unaffected.path("payload"), guest.playerId).path("hp").asInt());
            assertEquals(66000, tank(unaffected.path("payload"), host.playerId).path("x").asInt());
            guest.check();
        }
    }

    @Test void realBulletsDealThreeHitsAndFinishWithoutChangingThePublishedMapOrTiming() throws Exception {
        try (Peer host = peer(null); Peer guest = peer(null)) {
            Match match = start(host, guest);
            host.await(snapshotAt(match, 0)); guest.await(snapshotAt(match, 0));
            try (InputPump input = new InputPump(match, host, guest, "up", false, "right", false)) {
                // Seat 1 first takes column 28 to bypass the fixed steel in column 27; normal collisions stop x at 899000.
                host.await(frame -> snapshot(match).test(frame) && tank(frame.path("payload"), guest.playerId).path("x").asInt() == 899000);
                input.guest.set(new Intent("up", false));
                // Exterior column 28 has an open route to row 1. The published whole-step movement stops at y=33000.
                JsonNode aligned = host.await(frame -> snapshot(match).test(frame)
                        && tank(frame.path("payload"), host.playerId).path("y").asInt() == 33000
                        && tank(frame.path("payload"), guest.playerId).path("y").asInt() == 33000, 12);
                assertEquals(899000, tank(aligned.path("payload"), guest.playerId).path("x").asInt());
                input.host.set(new Intent("right", true)); input.guest.set(new Intent("none", false));
                JsonNode finished = host.await(frame -> "game.finished".equals(frame.path("type").asText()) && match.matchId.equals(frame.path("matchId").asText()), 10);
                input.stop();
                JsonNode otherFinished = guest.await(frame -> "game.finished".equals(frame.path("type").asText()) && match.matchId.equals(frame.path("matchId").asText()));
                assertEquals(finished, otherFinished);
                assertEquals("last_alive", finished.path("payload").path("reason").asText());
                assertEquals(host.playerId, finished.path("payload").path("winnerPlayerId").asText());
                assertTrue(finished.path("serverTick").asInt() > 0 && finished.path("serverTick").asInt() < 5400);
                JsonNode finalFrame = host.await(snapshotAt(match, finished.path("serverTick").asInt()));
                assertEquals(3, tank(finalFrame.path("payload"), host.playerId).path("hp").asInt());
                assertEquals(0, tank(finalFrame.path("payload"), guest.playerId).path("hp").asInt());
                assertFalse(tank(finalFrame.path("payload"), guest.playerId).path("alive").asBoolean());
                assertTrue(host.hpHistory.get(guest.playerId).containsAll(Arrays.asList(3, 2, 1, 0)), "Snapshots must show three actual one-HP hits");
                input.check(); host.checkAfterFinish(); guest.checkAfterFinish();
            }
        }
    }

    private Match start(Peer host, Peer guest) throws Exception {
        assertAck(host.request("room.create", obj().put("gameId", "tank-battle").put("capacity", 2), null));
        JsonNode room = current(host);
        assertAck(host.request("invite.send", obj().put("targetPlayerId", guest.playerId).put("gameId", "tank-battle"), roomControl(room)));
        JsonNode invitation = guest.await(frame -> "invite.updated".equals(frame.path("type").asText()) && "pending".equals(frame.path("payload").path("invite").path("state").asText()));
        assertAck(guest.request("invite.respond", obj().put("inviteId", invitation.path("payload").path("invite").path("inviteId").asText()).put("accept", true), null));
        JsonNode guestRoom = current(guest);
        assertAck(host.request("room.ready", obj().put("ready", true), roomControl(room)));
        assertAck(guest.request("room.ready", obj().put("ready", true), roomControl(guestRoom)));
        assertAck(host.request("room.start", obj(), roomControl(room)));
        JsonNode loading = host.await(frame -> "game.loading".equals(frame.path("type").asText()));
        JsonNode guestLoading = guest.await(frame -> "game.loading".equals(frame.path("type").asText()));
        assertEquals(loading, guestLoading); assertEquals(20, loading.path("payload").path("staticMap").path("grid").size());
        Match match = new Match(host, guest, room, guestRoom, loading);
        assertAck(host.request("game.loaded", obj().put("rulesVersion", "tank-v1").put("mapId", "arena-v1"), match.gameControl(host)));
        assertAck(guest.request("game.loaded", obj().put("rulesVersion", "tank-v1").put("mapId", "arena-v1"), match.gameControl(guest)));
        return match;
    }
    private JsonNode current(Peer peer) throws Exception {
        peer.discard(frame -> Arrays.asList("room.snapshot", "room.absent").contains(frame.path("type").asText()));
        assertAck(peer.request("room.current", obj(), null));
        return peer.await(frame -> Arrays.asList("room.snapshot", "room.absent").contains(frame.path("type").asText()));
    }
    private ObjectNode roomControl(JsonNode room) { return obj().put("roomId", room.path("roomId").asText()).put("controlEpoch", room.path("payload").path("selfControl").path("controlEpoch").asLong()); }
    private ObjectNode obj() { return json.createObjectNode(); }
    private void assertAck(JsonNode frame) { assertEquals("ack", frame.path("type").asText(), frame.path("payload").path("code").asText()); }
    private Predicate<JsonNode> snapshot(Match match) { return frame -> "game.snapshot".equals(frame.path("type").asText()) && match.matchId.equals(frame.path("matchId").asText()); }
    private Predicate<JsonNode> snapshotAt(Match match, int tick) { return frame -> snapshot(match).test(frame) && frame.path("serverTick").asInt() == tick; }
    private static JsonNode tank(JsonNode snapshot, String playerId) { for (JsonNode tank : snapshot.path("tanks")) if (playerId.equals(tank.path("playerId").asText())) return tank; throw new AssertionError("Missing tank"); }
    private static JsonNode member(JsonNode room, String playerId) { for (JsonNode member : room.path("members")) if (playerId.equals(member.path("playerId").asText())) return member; throw new AssertionError("Missing room member"); }
    private static boolean contains(JsonNode array, JsonNode value) { for (JsonNode item : array) if (item.equals(value)) return true; return false; }

    private Peer peer(String cookie) throws Exception {
        HttpHeaders headers = new HttpHeaders(); headers.setOrigin(ORIGIN); headers.setContentType(MediaType.APPLICATION_JSON);
        if (cookie != null) headers.set(HttpHeaders.COOKIE, cookie);
        ResponseEntity<String> grant = http.exchange("/api/online/session", HttpMethod.POST, new HttpEntity<>("{}", headers), String.class);
        assertEquals(HttpStatus.OK, grant.getStatusCode()); JsonNode body = json.readTree(grant.getBody());
        Peer peer = new Peer(); peer.cookie = grant.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0]; peer.playerId = body.path("player").path("playerId").asText();
        assertEquals("guest", body.path("player").path("identityKind").asText());
        WebSocketHttpHeaders ws = new WebSocketHttpHeaders(); ws.setOrigin(ORIGIN); ws.set(HttpHeaders.COOKIE, peer.cookie);
        ws.setSecWebSocketProtocol(Arrays.asList("online-v1", "ticket." + body.path("wsTicket").asText()));
        peer.socket = new StandardWebSocketClient().doHandshake(peer, ws, URI.create("ws://127.0.0.1:" + port + "/ws/online")).get(5, TimeUnit.SECONDS);
        peer.send("connection.hello", obj().put("tabId", "tab_" + UUID.randomUUID()), null, peer.id());
        peer.await(frame -> "connection.welcome".equals(frame.path("type").asText()));
        assertAck(peer.request("online.subscribe", obj(), null)); peer.await(frame -> "online.snapshot".equals(frame.path("type").asText()));
        return peer;
    }

    private final class Match {
        final String roomId, matchId, hostId;
        final long hostEpoch, guestEpoch, seed;
        final JsonNode staticMap;
        Match(Peer host, Peer guest, JsonNode room, JsonNode guestRoom, JsonNode loading) {
            roomId = room.path("roomId").asText(); matchId = loading.path("matchId").asText(); hostId = host.playerId;
            hostEpoch = room.path("payload").path("selfControl").path("controlEpoch").asLong(); guestEpoch = guestRoom.path("payload").path("selfControl").path("controlEpoch").asLong();
            seed = loading.path("payload").path("seed").asLong(); staticMap = loading.path("payload").path("staticMap").deepCopy();
        }
        ObjectNode reference() { return obj().put("roomId", roomId).put("matchId", matchId); }
        ObjectNode roomControl(Peer peer) { return obj().put("roomId", roomId).put("controlEpoch", hostId.equals(peer.playerId) ? hostEpoch : guestEpoch); }
        ObjectNode gameControl(Peer peer) { return roomControl(peer).put("matchId", matchId); }
    }
    private static final class Intent { final String direction; final boolean fire; Intent(String direction, boolean fire) { this.direction = direction; this.fire = fire; } }
    private final class InputPump implements AutoCloseable {
        final AtomicReference<Intent> host, guest;
        private final Match match;
        private final Peer one, two;
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private boolean stopped;
        InputPump(Match match, Peer one, Peer two, String first, boolean firstFire, String second, boolean secondFire) {
            this.match = match; this.one = one; this.two = two; host = new AtomicReference<>(new Intent(first, firstFire)); guest = new AtomicReference<>(new Intent(second, secondFire));
            // Intent refresh is about 15Hz, below the published 20Hz ceiling; the real server still owns 30Hz simulation.
            timer.scheduleWithFixedDelay(() -> {
                try { Intent a = host.get(), b = guest.get(); one.input(match, a.direction, a.fire); two.input(match, b.direction, b.fire); }
                catch (Throwable error) { failure.compareAndSet(null, error); }
            }, 0, 67, TimeUnit.MILLISECONDS);
        }
        void check() { if (failure.get() != null) throw new AssertionError("Intent pump failed", failure.get()); }
        void stop() throws InterruptedException { if (!stopped) { stopped = true; timer.shutdownNow(); assertTrue(timer.awaitTermination(2, TimeUnit.SECONDS)); } }
        @Override public void close() throws Exception {
            boolean sendNeutral = !stopped; stop();
            if (sendNeutral) { one.input(match, "none", false); two.input(match, "none", false); }
            check();
        }
    }
    private final class Peer extends TextWebSocketHandler implements AutoCloseable {
        private final BlockingQueue<JsonNode> incoming = new LinkedBlockingQueue<>(1024);
        private final List<JsonNode> backlog = new ArrayList<>();
        private final List<JsonNode> errors = new CopyOnWriteArrayList<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>(1);
        final Map<String, Set<Integer>> hpHistory = new ConcurrentHashMap<>();
        WebSocketSession socket; String cookie, playerId; int sequence;
        String id() { return UUID.randomUUID().toString(); }
        @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            try {
                JsonNode frame = validator.parse(message.getPayload(), "s2c");
                if ("error".equals(frame.path("type").asText())) errors.add(frame);
                if ("game.snapshot".equals(frame.path("type").asText())) for (JsonNode tank : frame.path("payload").path("tanks"))
                    hpHistory.computeIfAbsent(tank.path("playerId").asText(), key -> ConcurrentHashMap.newKeySet()).add(tank.path("hp").asInt());
                if (!incoming.offer(frame)) throw new AssertionError("Test peer receive queue exceeded its bound");
            } catch (Throwable error) { failure.compareAndSet(null, error); }
        }
        @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) { closed.offer(status); }
        synchronized void send(String type, JsonNode payload, ObjectNode context, String id) throws Exception {
            ObjectNode frame = obj().put("version", 1).put("type", type).put("requestId", id);
            if (context != null) frame.setAll(context); frame.set("payload", payload);
            socket.sendMessage(new TextMessage(json.writeValueAsString(frame)));
        }
        synchronized void input(Match match, String direction, boolean fire) throws Exception { send("game.input", obj().put("direction", direction).put("fire", fire), match.gameControl(this).put("inputSeq", ++sequence), id()); }
        JsonNode request(String type, JsonNode payload, ObjectNode context) throws Exception {
            String id = id(); send(type, payload, context, id);
            return await(frame -> id.equals(frame.path("requestId").asText()) && Arrays.asList("ack", "error").contains(frame.path("type").asText()));
        }
        void discard(Predicate<JsonNode> predicate) { incoming.drainTo(backlog); backlog.removeIf(predicate); }
        JsonNode await(Predicate<JsonNode> predicate) throws Exception { return await(predicate, 5); }
        JsonNode await(Predicate<JsonNode> predicate, int seconds) throws Exception {
            for (Iterator<JsonNode> frames = backlog.iterator(); frames.hasNext();) { JsonNode frame = frames.next(); if (predicate.test(frame)) { frames.remove(); return frame; } }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() < end) {
                if (failure.get() != null) throw new AssertionError("Invalid server frame", failure.get());
                JsonNode frame = incoming.poll(100, TimeUnit.MILLISECONDS);
                if (frame != null) { if (predicate.test(frame)) return frame; backlog.add(frame); }
            }
            throw new AssertionError("Timed out waiting for tank protocol state; errors=" + errors);
        }
        void check() { assertNull(failure.get()); assertTrue(errors.isEmpty(), "Unexpected protocol errors: " + errors); }
        void checkAfterFinish() {
            assertNull(failure.get());
            // An already-in-flight neutral/fire intent may reach the server after its terminal tick but before this client sees it.
            assertTrue(errors.stream().allMatch(frame -> "NOT_READY".equals(frame.path("payload").path("code").asText())), "Unexpected protocol errors: " + errors);
        }
        @Override public void close() throws Exception { if (socket != null && socket.isOpen()) socket.close(); }
    }
}
