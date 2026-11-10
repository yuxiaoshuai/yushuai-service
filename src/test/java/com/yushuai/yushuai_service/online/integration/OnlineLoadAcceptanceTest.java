package com.yushuai.yushuai_service.online.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.game.GameRuntime;
import com.yushuai.yushuai_service.online.game.GameSession;
import com.yushuai.yushuai_service.online.game.tank.TankSnapshot;
import com.yushuai.yushuai_service.online.game.tank.TankWorld;
import com.yushuai.yushuai_service.online.identity.OnlineIdentityService;
import com.yushuai.yushuai_service.online.invite.InviteRegistry;
import com.yushuai.yushuai_service.online.lobby.LobbyCoordinator;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import com.yushuai.yushuai_service.online.room.RoomRegistry;
import com.yushuai.yushuai_service.online.transport.BoundedSessionSender;
import com.yushuai.yushuai_service.online.transport.OnlinePresenceCoordinator;
import org.apache.tomcat.websocket.WsWebSocketContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** Explicit local measurement only. No business application scan, database, external URL or production mutation. */
@EnabledIfSystemProperty(named = "online.load.enabled", matches = "true")
@SpringBootTest(classes = OnlineTestApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=online-isolated-test", "server.address=127.0.0.1",
                "yushuai.online.enabled=true", "yushuai.online.cookie-secure=false",
                "logging.level.org.springframework.web.socket=WARN", "logging.level.org.apache.tomcat.websocket=WARN"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OnlineLoadAcceptanceTest {
    static { System.setProperty("sun.net.http.allowRestrictedHeaders", "true"); }
    private static final String ORIGIN = "http://localhost:5173";
    private final ObjectMapper json = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    private final List<Peer> peers = new CopyOnWriteArrayList<>();
    private final List<TimedSession> measuredSessions = new CopyOnWriteArrayList<>();
    private final AtomicReference<Throwable> asyncFailure = new AtomicReference<>();
    private final WsWebSocketContainer clientContainer = new WsWebSocketContainer();
    private final StandardWebSocketClient wsClient = new StandardWebSocketClient(clientContainer);
    private final ScheduledExecutorService clientTimer = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "online-load-client"); thread.setDaemon(true); return thread;
    });
    @LocalServerPort private int port;
    @Autowired private TestRestTemplate http;
    @Autowired private OnlinePresenceCoordinator coordinator;
    @Autowired private OnlineIdentityService identities;
    private Object monitor;
    private LobbyCoordinator lobby;
    private GameRuntime runtime;
    private String stage = "setup";

    @Test @Timeout(180)
    void idleConnectionsActiveMatchesAndRepeatedLifecycleReleaseTheirResources() throws Exception {
        int idleCount = option("online.load.idle-connections", 32, 1, 32);
        int roomCount = option("online.load.active-rooms", 8, 1, 8);
        int durationSeconds = option("online.load.duration-seconds", 25, 20, 30);
        int cycles = option("online.load.recycle-cycles", 10, 1, 10);
        Path reportPath = Paths.get(System.getProperty("online.load.report", "target/online-load-" + System.currentTimeMillis() + ".json")).toAbsolutePath();
        assertFalse(Files.exists(reportPath), "Use a new report path; existing evidence is never overwritten");
        Files.createDirectories(reportPath.getParent());
        ObjectNode report = environment().put("status", "running").put("durationSecondsPerPhase", durationSeconds)
                .put("idleConnections", idleCount).put("activeRooms", roomCount).put("recycleCycles", cycles);
        long began = System.nanoTime();
        Throwable failure = null;
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setOutputStreaming(false); factory.setConnectTimeout(5000); factory.setReadTimeout(5000);
            http.getRestTemplate().setRequestFactory(factory);
            monitor = field(coordinator, "monitor"); lobby = (LobbyCoordinator) field(coordinator, "lobby");
            runtime = (GameRuntime) field(coordinator, "games");
            clientTimer.scheduleWithFixedDelay(() -> {
                try { for (Peer peer : peers) if (peer.open()) peer.send("connection.ping", obj(), null); }
                catch (Throwable error) { asyncFailure.compareAndSet(null, error); }
            }, 8, 8, TimeUnit.SECONDS);

            stage = "idle connection setup";
            List<Peer> idle = new ArrayList<>();
            for (int index = 0; index < idleCount; index++) idle.add(peer());
            await(() -> idle.stream().allMatch(peer -> peer.presenceCount() == idleCount), 5000, "All idle peers see the same presence count");
            report.set("idle", measure("idle", durationSeconds, idleCount, 0, idle));
            for (Peer peer : idle) peer.close();
            await(() -> connectionCount() == 0, 5000, "Idle sockets unregister");
            report.set("afterIdleSocketClose", sample());

            stage = "active match setup";
            List<Match> matches = new ArrayList<>();
            List<Peer> active = new ArrayList<>();
            for (int index = 0; index < roomCount; index++) {
                Peer one = peer(), two = peer(); active.add(one); active.add(two);
                matches.add(start(one, two));
            }
            await(() -> active.stream().allMatch(peer -> peer.presenceCount() == roomCount * 2), 5000, "All active peers see the same presence count");
            // Both tanks move/fire toward their own exterior steel wall. This keeps
            // all rooms alive for the full window while exercising real input/fire/collision.
            ScheduledFuture<?> inputs = clientTimer.scheduleWithFixedDelay(() -> {
                try { for (Match match : matches) { match.one.input(match, "up", true); match.two.input(match, "down", true); } }
                catch (Throwable error) { asyncFailure.compareAndSet(null, error); }
            }, 0, 67, TimeUnit.MILLISECONDS);
            try { report.set("active", measure("active", durationSeconds, roomCount * 2, roomCount, active)); }
            finally { inputs.cancel(false); }
            // Await the single client executor barrier before leaving: no late input can
            // be mistaken for an application error after the authoritative terminal tick.
            clientTimer.submit(() -> { }).get(5, TimeUnit.SECONDS);
            stage = "active match release";
            for (Match match : matches) finishAndLeave(match);
            for (Peer peer : active) peer.close();
            await(() -> connectionCount() == 0 && runtime.pendingTasks() == 0, 5000, "Active sockets and tasks unregister");
            report.set("afterActiveLeave", sample());

            stage = "repeated create start leave";
            for (int index = 0; index < cycles; index++) {
                try (Peer one = peer(); Peer two = peer()) { finishAndLeave(start(one, two)); }
            }
            await(() -> connectionCount() == 0 && runtime.pendingTasks() == 0, 5000, "Repeated lifecycle releases connections and tasks");
            ObjectNode recycled = sample(); report.set("afterRepeatedLifecycle", recycled);
            assertEquals(0, recycled.path("gameSessions").asInt());
            assertEquals(0, recycled.path("mutableWorlds").asInt());
            assertEquals(0, recycled.path("retainedFinalSnapshotsInMeasuredSessions").asInt());
            assertEquals(0, recycled.path("pendingGameTasks").asInt());
            assertEquals(0, recycled.path("pendingInvites").asInt());
            assertTrue(recycled.path("inviteRecords").asInt() > 0, "Terminal invite retry history is intentionally retained");

            stage = "unused ticket and shutdown cleanup";
            grant(); // Do not consume one local ticket: expiry reclamation must cover unused tickets too.
            ObjectNode beforeClose = sample(); report.set("beforeServiceClose", beforeClose);
            assertEquals(1, beforeClose.path("tickets").asInt(), "Exactly the deliberately unused ticket remains");
            coordinator.close();
            ObjectNode closed = sample(); report.set("afterServiceClose", closed);
            for (String key : Arrays.asList("connections", "gameSessions", "mutableWorlds", "inviteRecords", "roomRecords", "pendingGameTasks", "gameTaskQueue", "sendTaskQueue"))
                assertEquals(0, closed.path(key).asInt(), "Service close releases " + key);
            assertTrue(((ExecutorService) field(coordinator, "senderExecutor")).isTerminated());
            assertTrue(((ExecutorService) field(coordinator, "closeExecutor")).isTerminated());
            assertTrue(((ExecutorService) field(coordinator, "scheduler")).isTerminated());
            assertTrue(((ExecutorService) field(runtime, "workers")).isTerminated());

            // Separate deterministic TTL cleanup, after all real measurements. It
            // does not claim that 24h cookie sessions disappear when a socket closes.
            stage = "synthetic identity expiry cleanup";
            Object identityLock = field(identities, "lock");
            synchronized (identityLock) {
                Method cleanup = OnlineIdentityService.class.getDeclaredMethod("cleanupLocked", long.class);
                cleanup.setAccessible(true); cleanup.invoke(identities, System.currentTimeMillis() + 86400001L);
            }
            ObjectNode expired = sample(); report.set("afterSyntheticIdentityExpiry", expired);
            assertEquals(0, expired.path("identitySessions").asInt());
            assertEquals(0, expired.path("tickets").asInt());
            assertEquals(0, expired.path("accounts").asInt());
            checkPeers(); report.put("status", "passed");
        } catch (Throwable error) {
            failure = error; report.put("status", "failed").put("failureStage", stage).put("failureClass", error.getClass().getSimpleName());
        } finally {
            clientTimer.shutdownNow(); clientTimer.awaitTermination(2, TimeUnit.SECONDS);
            for (Peer peer : peers) try { peer.close(); } catch (Exception ignored) { }
            clientContainer.destroy();
            coordinator.close();
            report.put("elapsedMsIncludingSetupAndCleanup", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began));
            report.set("clientTotals", peerTotals(peers));
            Files.write(reportPath, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(report), StandardOpenOption.CREATE_NEW);
        }
        if (failure != null) throw new AssertionError("Local load acceptance failed at " + stage + " (details intentionally omit frame/credential content)");
    }

    private ObjectNode measure(String name, int seconds, int expectedConnections, int expectedRooms, List<Peer> clients) throws Exception {
        stage = name + " measurement";
        Profile profile = new Profile();
        if (expectedRooms > 0) for (TimedSession session : measuredSessions) session.profile = profile;
        ObjectNode result = obj().put("durationRequestedMs", seconds * 1000).put("samplingIntervalMs", 250);
        ObjectNode startCounters = peerTotals(clients);
        ArrayNode samples = result.putArray("samples");
        long began = System.nanoTime(), end = began + TimeUnit.SECONDS.toNanos(seconds);
        Map<Peer, Integer> firstTicks = new IdentityHashMap<>();
        for (Peer peer : clients) firstTicks.put(peer, peer.latestTick.get());
        try {
            while (System.nanoTime() < end) {
                checkPeers();
                ObjectNode sample = sample().put("elapsedMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began));
                samples.add(sample);
                assertEquals(expectedConnections, sample.path("connections").asInt());
                assertEquals(expectedRooms, sample.path("playingRooms").asInt());
                for (Peer peer : clients) assertEquals(expectedConnections, peer.presenceCount(), "Presence is stable during measurement");
                assertTrue(sample.path("maxSenderMailboxMessages").asInt() <= OnlinePresenceCoordinator.SEND_MAILBOX_MESSAGES);
                assertTrue(sample.path("maxSenderMailboxBytes").asInt() <= OnlinePresenceCoordinator.SEND_MAILBOX_BYTES);
                assertTrue(sample.path("sendTaskQueue").asInt() <= OnlinePresenceCoordinator.SEND_TASK_CAPACITY);
                assertTrue(sample.path("gameTaskQueue").asInt() <= GameRuntime.TASK_CAPACITY);
                Thread.sleep(250);
            }
        } finally { for (TimedSession session : measuredSessions) synchronized (session.delegate) { session.profile = null; } }
        long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
        result.put("durationMeasuredMs", duration);
        ObjectNode timing = profile.json(), endCounters = peerTotals(clients);
        assertTrue(timing.path("maxTicksPerAdvance").asInt() <= 3, "Production catch-up remains bounded");
        result.set("advanceTiming", timing); result.set("clientCountersAtStart", startCounters); result.set("clientCountersAtEnd", endCounters);
        result.put("snapshotsReceivedDuringWindow", endCounters.path("snapshotsReceived").asLong() - startCounters.path("snapshotsReceived").asLong())
                .put("inputsSentDuringWindow", endCounters.path("inputsSent").asLong() - startCounters.path("inputsSent").asLong())
                .put("textPayloadBytesReceivedDuringWindow", endCounters.path("textPayloadBytesReceived").asLong() - startCounters.path("textPayloadBytesReceived").asLong());
        ArrayNode ticks = result.putArray("observedTickProgressByClient");
        for (Peer peer : clients) {
            int progressed = peer.latestTick.get() - firstTicks.get(peer); ticks.add(progressed);
            if (expectedRooms > 0) assertTrue(progressed > 0, "Every active peer receives progressing authoritative ticks");
        }
        return result;
    }

    private ObjectNode sample() throws Exception {
        ObjectNode result = obj();
        List<BoundedSessionSender> senders = new ArrayList<>();
        synchronized (monitor) {
            Map<?, ?> connections = (Map<?, ?>) field(coordinator, "connections"); result.put("connections", connections.size());
            for (Object connection : connections.values()) senders.add((BoundedSessionSender) field(connection, "sender"));
            RoomRegistry rooms = (RoomRegistry) field(lobby, "rooms");
            int playing = 0, sessions = 0;
            for (RoomRegistry.Room room : rooms.all()) { if ("playing".equals(room.state)) playing++; if (room.session != null) sessions++; }
            InviteRegistry invites = (InviteRegistry) field(lobby, "invites");
            int pending = 0; for (InviteRegistry.Invite invite : invites.all()) if (invite.pending()) pending++;
            result.put("roomRecords", rooms.all().size()).put("playingRooms", playing).put("gameSessions", sessions)
                    .put("inviteRecords", invites.all().size()).put("pendingInvites", pending)
                    .put("closingConnections", ((Collection<?>) field(coordinator, "closingConnections")).size());
        }
        int maxMessages = 0, totalMessages = 0, maxBytes = 0, totalBytes = 0, inFlight = 0;
        for (BoundedSessionSender sender : senders) synchronized (sender) {
            int messages = ((Collection<?>) field(sender, "queue")).size(), bytes = (Integer) field(sender, "bytes");
            maxMessages = Math.max(maxMessages, messages); totalMessages += messages;
            maxBytes = Math.max(maxBytes, bytes); totalBytes += bytes;
            if (field(sender, "inFlight") != null) inFlight++;
        }
        int worlds = 0, finals = 0;
        for (TimedSession session : measuredSessions) synchronized (session.delegate) {
            if (field(session.delegate, "world") != null) worlds++;
            if (field(session.delegate, "finished") != null) finals++;
        }
        ThreadPoolExecutor games = (ThreadPoolExecutor) field(runtime, "workers");
        ThreadPoolExecutor sends = (ThreadPoolExecutor) field(coordinator, "senderExecutor");
        result.put("maxSenderMailboxMessages", maxMessages).put("totalSenderMailboxMessages", totalMessages)
                .put("maxSenderMailboxBytes", maxBytes).put("totalSenderMailboxBytes", totalBytes).put("inFlightSends", inFlight)
                .put("sendTaskQueue", sends.getQueue().size()).put("activeSendWorkers", sends.getActiveCount())
                .put("gameTaskQueue", games.getQueue().size()).put("activeGameWorkers", games.getActiveCount())
                .put("pendingGameTasks", runtime.pendingTasks()).put("mutableWorlds", worlds)
                .put("retainedFinalSnapshotsInMeasuredSessions", finals);
        synchronized (field(identities, "lock")) {
            result.put("identitySessions", ((Map<?, ?>) field(identities, "sessions")).size())
                    .put("tickets", ((Map<?, ?>) field(identities, "tickets")).size())
                    .put("accounts", ((Map<?, ?>) field(identities, "accounts")).size());
        }
        result.put("heapUsedBytes", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed())
                .put("heapCommittedBytes", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getCommitted())
                .put("liveJvmThreads", ManagementFactory.getThreadMXBean().getThreadCount());
        return result;
    }

    private Match start(Peer one, Peer two) throws Exception {
        ack(one.request("room.create", obj().put("gameId", "tank-battle").put("capacity", 2), null));
        JsonNode room = one.await(frame -> type(frame, "room.snapshot"));
        String roomId = room.path("roomId").asText(); long firstEpoch = room.path("payload").path("selfControl").path("controlEpoch").asLong();
        ObjectNode firstControl = obj().put("roomId", roomId).put("controlEpoch", firstEpoch);
        ack(one.request("invite.send", obj().put("targetPlayerId", two.playerId).put("gameId", "tank-battle"), firstControl));
        JsonNode invite = two.await(frame -> type(frame, "invite.updated") && "pending".equals(frame.path("payload").path("invite").path("state").asText()));
        ack(two.request("invite.respond", obj().put("inviteId", invite.path("payload").path("invite").path("inviteId").asText()).put("accept", true), null));
        JsonNode joined = two.await(frame -> type(frame, "room.snapshot") && roomId.equals(frame.path("roomId").asText()));
        long secondEpoch = joined.path("payload").path("selfControl").path("controlEpoch").asLong();
        ObjectNode secondControl = obj().put("roomId", roomId).put("controlEpoch", secondEpoch);
        ack(one.request("room.ready", obj().put("ready", true), firstControl));
        ack(two.request("room.ready", obj().put("ready", true), secondControl));
        ack(one.request("room.start", obj(), firstControl));
        JsonNode loading = one.await(frame -> type(frame, "game.loading") && roomId.equals(frame.path("roomId").asText()));
        two.await(frame -> type(frame, "game.loading") && roomId.equals(frame.path("roomId").asText()));
        TimedSession timed;
        synchronized (monitor) {
            RoomRegistry.Room stored = ((RoomRegistry) field(lobby, "rooms")).get(roomId);
            assertEquals("loading", stored.state);
            timed = new TimedSession(stored.session); stored.session = timed; measuredSessions.add(timed);
        }
        String matchId = loading.path("matchId").asText();
        Match match = new Match(one, two, roomId, matchId, firstEpoch, secondEpoch, timed);
        ack(one.request("game.loaded", obj().put("rulesVersion", "tank-v1").put("mapId", "arena-v1"), match.gameControl(one)));
        ack(two.request("game.loaded", obj().put("rulesVersion", "tank-v1").put("mapId", "arena-v1"), match.gameControl(two)));
        await(() -> one.latestTick.get() >= 0 && two.latestTick.get() >= 0, 5000, "Both peers receive authoritative tick zero or newer");
        return match;
    }

    private void finishAndLeave(Match match) throws Exception {
        ack(match.one.request("room.leave", obj(), match.roomControl(match.one)));
        JsonNode result = match.two.await(frame -> type(frame, "game.finished") && match.matchId.equals(frame.path("matchId").asText()));
        assertEquals("last_alive", result.path("payload").path("reason").asText());
        assertEquals(match.two.playerId, result.path("payload").path("winnerPlayerId").asText());
        synchronized (match.timed.delegate) { assertNull(field(match.timed.delegate, "world"), "Terminal match releases mutable world before retention"); }
        ack(match.two.request("room.leave", obj(), match.roomControl(match.two)));
        synchronized (monitor) {
            RoomRegistry.Room room = ((RoomRegistry) field(lobby, "rooms")).get(match.roomId);
            assertEquals("closed", room.state); assertNull(room.session);
        }
        synchronized (match.timed.delegate) {
            assertNull(field(match.timed.delegate, "world")); assertNull(field(match.timed.delegate, "finished"));
            assertTrue(((Map<?, ?>) field(match.timed.delegate, "controls")).isEmpty());
        }
    }

    private ResponseEntity<String> grant() {
        HttpHeaders headers = new HttpHeaders(); headers.setOrigin(ORIGIN); headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> grant = http.exchange("http://127.0.0.1:" + port + "/api/online/session", HttpMethod.POST, new HttpEntity<>("{}", headers), String.class);
        assertEquals(HttpStatus.OK, grant.getStatusCode()); return grant;
    }
    private Peer peer() throws Exception {
        ResponseEntity<String> grant = grant(); JsonNode body = json.readTree(grant.getBody());
        Peer peer = new Peer(); peer.playerId = body.path("player").path("playerId").asText();
        assertEquals("guest", body.path("player").path("identityKind").asText());
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders(); headers.setOrigin(ORIGIN);
        headers.set(HttpHeaders.COOKIE, grant.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0]);
        headers.setSecWebSocketProtocol(Arrays.asList("online-v1", "ticket." + body.path("wsTicket").asText()));
        URI uri = URI.create("ws://127.0.0.1:" + port + "/ws/online");
        assertEquals("127.0.0.1", uri.getHost()); assertNull(uri.getQuery());
        peer.socket = wsClient.doHandshake(peer, headers, uri).get(5, TimeUnit.SECONDS); peers.add(peer);
        peer.send("connection.hello", obj().put("tabId", "load_" + UUID.randomUUID()), null);
        peer.await(frame -> type(frame, "connection.welcome"));
        ack(peer.request("online.subscribe", obj(), null));
        await(() -> peer.presenceCount() > 0, 5000, "Initial online snapshot");
        return peer;
    }

    private final class Peer extends TextWebSocketHandler implements AutoCloseable {
        final BlockingQueue<JsonNode> events = new ArrayBlockingQueue<>(128);
        final List<JsonNode> backlog = new ArrayList<>();
        final Set<String> present = new HashSet<>();
        final AtomicInteger latestTick = new AtomicInteger(-1), unexpectedCloses = new AtomicInteger(), protocolErrors = new AtomicInteger();
        final AtomicLong snapshots = new AtomicLong(), inputs = new AtomicLong(), receivedBytes = new AtomicLong();
        final Map<Integer, AtomicInteger> closeCodes = new ConcurrentHashMap<>();
        volatile WebSocketSession socket;
        volatile boolean intentionalClose;
        String playerId; int sequence;
        @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            try {
                JsonNode frame = validator.parse(message.getPayload(), "s2c"); receivedBytes.addAndGet(message.getPayload().getBytes(StandardCharsets.UTF_8).length);
                if (type(frame, "online.snapshot")) { synchronized (present) { present.clear(); for (JsonNode player : frame.path("payload").path("players")) present.add(player.path("playerId").asText()); } return; }
                if (type(frame, "online.delta")) { synchronized (present) {
                    for (JsonNode player : frame.path("payload").path("upserts")) present.add(player.path("playerId").asText());
                    for (JsonNode player : frame.path("payload").path("removedPlayerIds")) present.remove(player.asText());
                } return; }
                if (type(frame, "game.snapshot")) { latestTick.set(frame.path("serverTick").asInt()); snapshots.incrementAndGet(); return; }
                if (type(frame, "connection.pong")) return;
                if (type(frame, "error")) protocolErrors.incrementAndGet();
                if (!events.offer(frame)) throw new AssertionError("Bounded test control-event queue exhausted");
            } catch (Throwable error) { asyncFailure.compareAndSet(null, error); }
        }
        @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closeCodes.computeIfAbsent(status.getCode(), ignored -> new AtomicInteger()).incrementAndGet();
            if (!intentionalClose) unexpectedCloses.incrementAndGet();
        }
        boolean open() { return socket != null && socket.isOpen() && !intentionalClose; }
        int presenceCount() { synchronized (present) { return present.size(); } }
        synchronized String send(String type, JsonNode payload, ObjectNode context) throws Exception {
            String id = UUID.randomUUID().toString();
            if (intentionalClose && "connection.ping".equals(type)) return id;
            ObjectNode frame = obj().put("version", 1).put("type", type).put("requestId", id);
            if (context != null) frame.setAll(context); frame.set("payload", payload);
            socket.sendMessage(new TextMessage(json.writeValueAsString(frame))); return id;
        }
        JsonNode request(String type, JsonNode payload, ObjectNode context) throws Exception {
            String id = send(type, payload, context); return await(frame -> id.equals(frame.path("requestId").asText()));
        }
        synchronized void input(Match match, String direction, boolean fire) throws Exception {
            send("game.input", obj().put("direction", direction).put("fire", fire), match.gameControl(this).put("inputSeq", ++sequence)); inputs.incrementAndGet();
        }
        JsonNode await(Predicate<JsonNode> condition) throws Exception {
            for (Iterator<JsonNode> iterator = backlog.iterator(); iterator.hasNext();) { JsonNode value = iterator.next(); if (condition.test(value)) { iterator.remove(); return value; } }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < end) {
                checkPeers(); JsonNode frame = events.poll(100, TimeUnit.MILLISECONDS);
                if (frame != null) { if (condition.test(frame)) return frame; assertTrue(backlog.size() < 128); backlog.add(frame); }
            }
            throw new AssertionError("Timed out awaiting protocol state (frame content omitted)");
        }
        @Override public synchronized void close() throws Exception { intentionalClose = true; if (socket != null && socket.isOpen()) socket.close(); }
    }

    private final class Match {
        final Peer one, two; final String roomId, matchId; final long firstEpoch, secondEpoch; final TimedSession timed;
        Match(Peer one, Peer two, String roomId, String matchId, long firstEpoch, long secondEpoch, TimedSession timed) {
            this.one = one; this.two = two; this.roomId = roomId; this.matchId = matchId; this.firstEpoch = firstEpoch; this.secondEpoch = secondEpoch; this.timed = timed;
        }
        ObjectNode roomControl(Peer peer) { return obj().put("roomId", roomId).put("controlEpoch", peer == one ? firstEpoch : secondEpoch); }
        ObjectNode gameControl(Peer peer) { return roomControl(peer).put("matchId", matchId); }
    }

    /** Test-only wrapper installed while loading under the real lobby monitor. All behavior delegates unchanged. */
    private final class TimedSession implements GameSession {
        final GameSession delegate; volatile Profile profile;
        TimedSession(GameSession delegate) { this.delegate = delegate; }
        @Override public String roomId() { return delegate.roomId(); }
        @Override public String matchId() { return delegate.matchId(); }
        @Override public void control(String p, String c, long e, boolean connected) { delegate.control(p, c, e, connected); }
        @Override public String loaded(String p, String c, long e, String rules, String map, long now) { return delegate.loaded(p, c, e, rules, map, now); }
        @Override public boolean started() { return delegate.started(); }
        @Override public String input(String p, String c, long e, int seq, String direction, boolean fire, long now) { return delegate.input(p, c, e, seq, direction, fire, now); }
        @Override public void leave(String p) { delegate.leave(p); }
        @Override public ObjectNode staticMap() { return delegate.staticMap(); }
        @Override public View view(long wall) { return delegate.view(wall); }
        @Override public void close() { delegate.close(); }
        @Override public boolean advance(long now, long wall) {
            synchronized (delegate) {
                Profile recording = profile;
                if (recording == null) return delegate.advance(now, wall);
                int before = tick(); long start = System.nanoTime();
                boolean publish = delegate.advance(now, wall);
                long elapsed = System.nanoTime() - start; int steps = tick() - before;
                if (steps > 0) recording.add(elapsed, steps);
                return publish;
            }
        }
        private int tick() {
            try {
                TankWorld world = (TankWorld) field(delegate, "world");
                if (world != null) return world.getTick();
                TankSnapshot finished = (TankSnapshot) field(delegate, "finished"); return finished == null ? 0 : finished.tick;
            } catch (Exception error) { throw new IllegalStateException("Test instrumentation field changed", error); }
        }
    }

    private final class Profile {
        final List<Long> durations = new ArrayList<>(); long totalNs, ticks; int maxSteps;
        synchronized void add(long ns, int steps) {
            if (durations.size() >= 20000) throw new IllegalStateException("Bounded timing sample capacity exceeded");
            durations.add(ns); totalNs += ns; ticks += steps; maxSteps = Math.max(maxSteps, steps);
        }
        synchronized ObjectNode json() {
            List<Long> sorted = new ArrayList<>(durations); Collections.sort(sorted);
            ObjectNode result = obj().put("callsWithTicks", durations.size()).put("totalTicks", ticks).put("maxTicksPerAdvance", maxSteps)
                    .put("totalAdvanceNs", totalNs).put("amortizedNsPerTick", ticks == 0 ? 0 : totalNs / ticks);
            result.put("advanceP50Ns", percentile(sorted, 0.5)).put("advanceP95Ns", percentile(sorted, 0.95))
                    .put("advanceP99Ns", percentile(sorted, 0.99)).put("advanceMaxNs", sorted.isEmpty() ? 0 : sorted.get(sorted.size() - 1));
            return result;
        }
    }
    private static long percentile(List<Long> sorted, double fraction) { return sorted.isEmpty() ? 0 : sorted.get(Math.max(0, (int) Math.ceil(sorted.size() * fraction) - 1)); }
    private ObjectNode peerTotals(List<Peer> clients) {
        long snapshots = 0, inputs = 0, bytes = 0; int closes = 0, errors = 0;
        Map<Integer, Integer> codes = new TreeMap<>();
        for (Peer peer : clients) {
            snapshots += peer.snapshots.get(); inputs += peer.inputs.get(); bytes += peer.receivedBytes.get();
            closes += peer.unexpectedCloses.get(); errors += peer.protocolErrors.get();
            for (Map.Entry<Integer, AtomicInteger> code : peer.closeCodes.entrySet()) codes.merge(code.getKey(), code.getValue().get(), Integer::sum);
        }
        ObjectNode result = obj().put("clients", clients.size()).put("snapshotsReceived", snapshots).put("inputsSent", inputs)
                .put("textPayloadBytesReceived", bytes).put("unexpectedDisconnects", closes).put("protocolErrors", errors);
        result.set("closeCodes", json.valueToTree(codes)); return result;
    }
    private ObjectNode environment() {
        return obj().put("javaVersion", System.getProperty("java.version")).put("javaVendor", System.getProperty("java.vendor"))
                .put("springBootVersion", SpringBootVersion.getVersion()).put("osName", System.getProperty("os.name"))
                .put("osVersion", System.getProperty("os.version")).put("osArch", System.getProperty("os.arch"))
                .put("availableProcessors", Runtime.getRuntime().availableProcessors()).put("maxHeapBytes", Runtime.getRuntime().maxMemory())
                .put("listenHost", "127.0.0.1").put("serverPort", port).put("loadGenerator", "same JVM Spring native WebSocket clients")
                .put("timingScope", "real GameSession.advance only; calls with 1-3 ticks; includes session input/physics work, excludes snapshot publication and socket send")
                .put("measurementCaveat", "test wrapper locking/reflection, protocol validation, client traffic and 250ms sampling add overhead; short local sample is not production capacity")
                .put("expiryCaveat", "socket close preserves cookie sessions and terminal invite history; future-time identity cleanup occurs only after measurements and service shutdown");
    }
    private void checkPeers() {
        if (asyncFailure.get() != null) throw new AssertionError("Asynchronous local load failure (content omitted)");
        for (Peer peer : peers) { assertEquals(0, peer.unexpectedCloses.get(), "Unexpected local WebSocket disconnect"); assertEquals(0, peer.protocolErrors.get(), "Unexpected protocol rejection"); }
    }
    private int connectionCount() { try { synchronized (monitor) { return ((Map<?, ?>) field(coordinator, "connections")).size(); } } catch (Exception error) { throw new IllegalStateException(error); } }
    private static Object field(Object object, String name) throws Exception { Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object); }
    private static int option(String name, int fallback, int min, int max) { int value = Integer.parseInt(System.getProperty(name, String.valueOf(fallback))); if (value < min || value > max) throw new IllegalArgumentException("Out-of-range local load option: " + name); return value; }
    private static void await(BooleanSupplier condition, int timeoutMs, String label) throws Exception { long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs); while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(25); assertTrue(condition.getAsBoolean(), label); }
    private static boolean type(JsonNode frame, String value) { return value.equals(frame.path("type").asText()); }
    private static void ack(JsonNode frame) { assertEquals("ack", frame.path("type").asText(), "Command must receive ACK (payload omitted)"); }
    private ObjectNode obj() { return json.createObjectNode(); }
}
