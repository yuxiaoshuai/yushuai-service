package com.yushuai.yushuai_service.online.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yushuai.yushuai_service.online.identity.OnlineIdentityService;
import com.yushuai.yushuai_service.online.identity.OnlinePrincipal;
import com.yushuai.yushuai_service.online.game.GameRuntime;
import com.yushuai.yushuai_service.online.game.GameSession;
import com.yushuai.yushuai_service.online.lobby.LobbyCoordinator;
import com.yushuai.yushuai_service.online.presence.PresenceRegistry;
import com.yushuai.yushuai_service.online.protocol.ProtocolException;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/** Connection/presence lifecycle. Business decisions and ordered enqueue happen under one short monitor. */
public final class OnlinePresenceCoordinator implements AutoCloseable, ApplicationContextAware, ApplicationListener<ContextClosedEvent> {
    public static final long HELLO_TIMEOUT_MS = 5000;
    public static final long SEND_TIMEOUT_MS = 5000;
    public static final long SHUTDOWN_GRACE_MS = SEND_TIMEOUT_MS + 1000;
    public static final long SHUTDOWN_FORCE_MS = 1000;
    public static final int SEND_THREADS = 8;
    public static final int SEND_TASK_CAPACITY = 256;
    public static final int SEND_MAILBOX_MESSAGES = 32;
    public static final int SEND_MAILBOX_BYTES = 262144;
    public static final int IDENTITY_EXPIRED_CLOSE_CODE = 4001;
    private static final CloseStatus TEMPORARY = new CloseStatus(1013, "Online temporarily unavailable");
    private static final CloseStatus EXPIRED = new CloseStatus(IDENTITY_EXPIRED_CLOSE_CODE, "Online identity expired");
    private final Object monitor = new Object();
    private final OnlineIdentityService identities;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    private final JsonNode settings;
    private final PresenceRegistry presence = new PresenceRegistry();
    private final LobbyCoordinator lobby;
    private final Map<String, Connection> connections = new LinkedHashMap<>();
    private final Map<String, Integer> playerConnectionCounts = new HashMap<>();
    private final Map<String, LinkedHashMap<String, Receipt>> receipts = new HashMap<>();
    private final LongSupplier monotonicMs;
    private final LongSupplier wallMs;
    private final ExecutorService senderExecutor;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService closeExecutor;
    private final GameRuntime games;
    private final Set<Connection> closingConnections = new LinkedHashSet<>();
    private volatile ApplicationContext applicationContext;
    private boolean stopped;

    public OnlinePresenceCoordinator(OnlineIdentityService identities) {
        this(identities, true);
    }

    public OnlinePresenceCoordinator(OnlineIdentityService identities, boolean enabled) {
        this(identities, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), System::currentTimeMillis,
                createSendExecutor(), new ScheduledThreadPoolExecutor(1, r -> daemon(r, "online-heartbeat")), enabled);
    }

    /** Tests inject a monotonic clock and call maintenance without real-time sleeps. */
    public OnlinePresenceCoordinator(OnlineIdentityService identities, LongSupplier monotonicMs, LongSupplier wallMs,
                                     ExecutorService senderExecutor, ScheduledExecutorService scheduler, boolean schedule) {
        this(identities, monotonicMs, wallMs, senderExecutor, scheduler, schedule, schedule ? createCloseExecutor() : senderExecutor);
    }
    public OnlinePresenceCoordinator(OnlineIdentityService identities, LongSupplier monotonicMs, LongSupplier wallMs,
                                     ExecutorService senderExecutor, ScheduledExecutorService scheduler, boolean schedule, ExecutorService closeExecutor) {
        this.identities = identities;
        this.monotonicMs = monotonicMs;
        this.wallMs = wallMs;
        this.senderExecutor = senderExecutor;
        this.scheduler = scheduler;
        this.closeExecutor = closeExecutor;
        try (InputStream input = getClass().getResourceAsStream("/online/contracts/online-config.v1.json")) {
            if (input == null) throw new IllegalStateException("Missing online configuration");
            settings = mapper.readTree(input);
        } catch (IOException ex) { throw new IllegalStateException("Cannot read online configuration", ex); }
        lobby = new LobbyCoordinator(monitor, settings);
        games = new GameRuntime(scheduler, lobby::gameSessions, this::publishGame, this::failedGame, monotonicMs, wallMs, schedule);
        if (schedule) scheduler.scheduleAtFixedRate(this::maintenance, 1, 1, TimeUnit.SECONDS);
    }

    private static ExecutorService createSendExecutor() {
        AtomicInteger sequence = new AtomicInteger();
        return new ThreadPoolExecutor(SEND_THREADS, SEND_THREADS, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(SEND_TASK_CAPACITY), r -> daemon(r, "online-send-" + sequence.incrementAndGet()),
                new ThreadPoolExecutor.AbortPolicy());
    }
    private static ExecutorService createCloseExecutor() {
        AtomicInteger sequence = new AtomicInteger();
        return new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(SEND_TASK_CAPACITY),
                task -> daemon(task, "online-close-" + sequence.incrementAndGet()), new ThreadPoolExecutor.AbortPolicy());
    }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private int setting(String name) { return settings.path(name).asInt(); }

    @Override public void setApplicationContext(ApplicationContext applicationContext) { this.applicationContext = applicationContext; }

    @Override public void onApplicationEvent(ContextClosedEvent event) {
        // ContextClosedEvent precedes lifecycle/Tomcat shutdown; @PreDestroy alone runs too late.
        // A child context's shutdown must not disconnect the owning application's players.
        if (event.getApplicationContext() == applicationContext) close();
    }

    public void connected(WebSocketSession session, OnlinePrincipal principal) {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            Connection connection = new Connection(session, principal, monotonicMs.getAsLong());
            if (stopped || principal == null || !identities.isActive(principal)) {
                closes.add(new Closure(connection, EXPIRED, false));
            } else {
                String playerId = principal.getName();
                int count = playerConnectionCounts.getOrDefault(playerId, 0);
                closingConnections.removeIf(closing -> closing.sender.isCloseComplete());
                if (connections.size() + closingConnections.size() >= setting("maxConnections") || count >= setting("maxConnectionsPerPlayer")
                        || (count == 0 && playerConnectionCounts.size() >= setting("maxOnlinePlayers"))) {
                    offer(connection, error(null, "CAPACITY_REACHED", true), closes);
                    closes.add(new Closure(connection, TEMPORARY, true));
                } else {
                    connections.put(session.getId(), connection);
                    connection.admitted = true;
                    playerConnectionCounts.put(playerId, count + 1);
                    emit(lobby.connected(connection.connectionId, principal.getPlayer(), monotonicMs.getAsLong()), closes);
                    refreshPresence(closes);
                }
            }
        }
        closeOutsideLock(closes);
    }

    public void text(WebSocketSession session, String raw) {
        JsonNode message;
        try { message = validator.parse(raw, "c2s"); }
        catch (ProtocolException ex) {
            CloseStatus status = "MESSAGE_TOO_LARGE".equals(ex.getCode()) ? CloseStatus.TOO_BIG_TO_PROCESS
                    : ("INVALID_JSON".equals(ex.getCode()) || "UNSUPPORTED_VERSION".equals(ex.getCode()))
                    ? CloseStatus.PROTOCOL_ERROR : CloseStatus.POLICY_VIOLATION;
            rejectFrame(session, ex.getCode(), status);
            return;
        }
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            Connection connection = connections.get(session.getId());
            if (connection != null) {
                if (!identities.isActive(connection.principal)) {
                    // 4001 asks the client to bootstrap again; only a new HTTP 401 permanently stops it.
                    remove(connection, EXPIRED, false, closes);
                } else {
                    // Revoke other stale tabs before lobby permission/connected checks, including invite targets.
                    for (Connection peer : new ArrayList<>(connections.values()))
                        if (!identities.isActive(peer.principal)) remove(peer, EXPIRED, false, closes);
                    emit(lobby.maintenance(monotonicMs.getAsLong()), closes);
                    refreshPresence(closes);
                    if (connections.containsKey(session.getId())) process(connection, message, monotonicMs.getAsLong(), closes);
                }
            }
        }
        closeOutsideLock(closes);
    }

    private void process(Connection connection, JsonNode message, long now, List<Closure> closes) {
        String type = message.path("type").asText();
        String requestId = message.path("requestId").isNull() ? null : message.path("requestId").asText();
        // Ping has an independent small budget; a heartbeat never consumes the normal command budget.
        Deque<Long> window = "connection.ping".equals(type) ? connection.pings : "game.input".equals(type) ? connection.inputs : connection.commands;
        int limit = "connection.ping".equals(type) ? 2 : "game.input".equals(type) ? setting("maxInputHz") : setting("maxCommandHz");
        while (!window.isEmpty() && now - window.peekFirst() >= 1000) window.removeFirst();
        if (window.size() >= limit) {
            if (now - connection.lastRateError >= 1000) {
                connection.lastRateError = now;
                offer(connection, error(requestId, "RATE_LIMITED", true), closes);
            }
            return;
        }
        window.addLast(now);
        connection.lastSeenAt = now;
        if (!connection.welcomed && !"connection.hello".equals(type)) {
            offer(connection, error(requestId, "NOT_READY", false), closes);
            return;
        }
        if ("connection.hello".equals(type)) {
            if (connection.welcomed) {
                if (connection.hello.equals(message)) offer(connection, connection.welcome, closes);
                else offer(connection, error(requestId, "CONFLICT", false), closes);
                return;
            }
            connection.welcomed = true;
            connection.hello = message.deepCopy();
            ObjectNode payload = mapper.createObjectNode();
            payload.set("player", mapper.valueToTree(connection.principal.getPlayer()));
            payload.put("connectionId", connection.connectionId);
            payload.put("serverTime", wallMs.getAsLong());
            payload.put("heartbeatIntervalMs", setting("heartbeatIntervalMs"));
            connection.welcome = frame("connection.welcome", requestId, payload);
            offer(connection, connection.welcome, closes);
            if (connections.containsKey(connection.session.getId())) {
                lobby.welcomed(connection.connectionId);
                refreshPresence(closes);
            }
            return;
        }
        if ("connection.ping".equals(type)) {
            offer(connection, frame("connection.pong", requestId, mapper.createObjectNode().put("serverTime", wallMs.getAsLong())), closes);
            return;
        }
        if ("game.input".equals(type)) {
            // Input is a replaceable intention, not a cached command or a request to advance time.
            LobbyCoordinator.Result result = lobby.execute(connection.connectionId, message, now, wallMs.getAsLong());
            if (result.error != null) offer(connection, error(requestId, result.error, result.retryable()), closes);
            return;
        }
        if ("online.sync".equals(type) && !connection.subscribed) {
            offer(connection, error(requestId, "NOT_READY", false), closes);
            return;
        }
        if (!receipts.containsKey(connection.principal.getName()) && receipts.size() >= setting("maxConnections")) {
            offer(connection, error(requestId, "RATE_LIMITED", true), closes);
            return;
        }
        LinkedHashMap<String, Receipt> cache = receipts.computeIfAbsent(connection.principal.getName(), id -> new LinkedHashMap<>());
        prune(cache, now);
        Receipt receipt = cache.get(requestId);
        if (receipt != null && !receipt.message.equals(message)) {
            offer(connection, error(requestId, "REQUEST_ID_REUSED", false), closes);
            return;
        }
        if (receipt == null && cache.size() >= setting("requestCacheMaxEntriesPerPlayer")) {
            offer(connection, error(requestId, "RATE_LIMITED", true), closes);
            return;
        }
        if ("online.subscribe".equals(type) || "online.sync".equals(type)) {
            if (receipt == null) cache.put(requestId, new Receipt(message.deepCopy(), now, null));
            connection.subscribed = true;
            lobby.subscribed(connection.connectionId);
            offer(connection, ack(requestId, type, receipt != null), closes);
            if (!connections.containsKey(connection.session.getId())) return;
            ObjectNode snapshot = mapper.createObjectNode().put("revision", presence.revision());
            snapshot.set("players", mapper.valueToTree(presence.snapshot()));
            offer(connection, frame("online.snapshot", null, snapshot), closes);
            return;
        }
        LobbyCoordinator.Result result = receipt == null
                ? lobby.execute(connection.connectionId, message, now, wallMs.getAsLong())
                : lobby.replay(connection.connectionId, message, receipt.result, wallMs.getAsLong());
        if (receipt == null) cache.put(requestId, new Receipt(message.deepCopy(), now, result.receipt()));
        // Persist the business outcome before enqueue: a dropped ACK cannot repeat a seat or epoch mutation.
        boolean accepted = connection.sender.offer(result.error == null ? ack(requestId, type, receipt != null)
                : error(requestId, result.error, result.retryable()));
        emit(result, closes);
        if (!accepted) remove(connection, TEMPORARY, false, closes);
        refreshPresence(closes);
    }

    private TextMessage ack(String requestId, String type, boolean duplicate) {
        return frame("ack", requestId, mapper.createObjectNode().put("acceptedType", type).put("duplicate", duplicate));
    }

    private void emit(LobbyCoordinator.Result result, List<Closure> closes) {
        List<Connection> failed = new ArrayList<>();
        for (LobbyCoordinator.Event event : result.events) {
            for (Connection connection : connections.values()) if (connection.connectionId.equals(event.connectionId)) {
                TextMessage frame = new TextMessage(event.message.toString());
                boolean accepted = event.snapshotKey == null ? connection.sender.offer(frame) : connection.sender.offerSnapshot(event.snapshotKey, frame);
                if (!accepted) failed.add(connection);
                break;
            }
        }
        for (Connection connection : failed) remove(connection, TEMPORARY, false, closes);
    }

    private void refreshPresence(List<Closure> closes) {
        Map<String, ObjectNode> desired = lobby.presence();
        for (String playerId : presence.playerIds()) if (!desired.containsKey(playerId) && presence.remove(playerId))
            broadcastDelta(Collections.emptyList(), Collections.singletonList(playerId), closes);
        for (Map.Entry<String, ObjectNode> entry : desired.entrySet()) {
            // A failed enqueue may disconnect a player recursively; never resurrect its stale projection.
            ObjectNode current = lobby.presence().get(entry.getKey());
            if (current != null && presence.put(entry.getKey(), current))
                broadcastDelta(Collections.singletonList(current), Collections.emptyList(), closes);
        }
    }

    public void pong(WebSocketSession session) {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            Connection connection = connections.get(session.getId());
            if (connection != null) {
                if (!identities.isActive(connection.principal)) remove(connection, EXPIRED, false, closes);
                else connection.lastSeenAt = monotonicMs.getAsLong();
            }
        }
        closeOutsideLock(closes);
    }

    public void rejectedBinary(WebSocketSession session) { rejectFrame(session, "INVALID_MESSAGE", CloseStatus.NOT_ACCEPTABLE); }

    private void rejectFrame(WebSocketSession session, String code, CloseStatus status) {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            Connection connection = connections.get(session.getId());
            if (connection != null) {
                offer(connection, error(null, code, false), closes);
                remove(connection, status, true, closes);
            }
        }
        closeOutsideLock(closes);
    }

    public void disconnected(WebSocketSession session) {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            Connection connection = connections.get(session.getId());
            if (connection != null) remove(connection, CloseStatus.NORMAL, false, closes);
        }
        closeOutsideLock(closes);
    }

    public void maintenance() {
        // Identity expiry uses its own short lock; never nest cleanup under the presence monitor.
        identities.cleanup();
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            if (stopped) return;
            long now = monotonicMs.getAsLong();
            closingConnections.removeIf(connection -> connection.sender.isCloseComplete());
            for (Connection connection : new ArrayList<>(connections.values())) {
                if (!identities.isActive(connection.principal)) remove(connection, EXPIRED, false, closes);
                else if (connection.sender.checkCongestion(now)) remove(connection, TEMPORARY, false, closes);
                else if ((!connection.welcomed && now - connection.openedAt >= HELLO_TIMEOUT_MS)
                        || now - connection.lastSeenAt >= setting("heartbeatTimeoutMs")) {
                    remove(connection, CloseStatus.GOING_AWAY, false, closes);
                } else if (now - connection.lastPingAt >= setting("heartbeatIntervalMs")) {
                    connection.lastPingAt = now;
                    offer(connection, new PingMessage(), closes);
                }
            }
            emit(lobby.maintenance(now), closes);
            refreshPresence(closes);
            Iterator<LinkedHashMap<String, Receipt>> caches = receipts.values().iterator();
            while (caches.hasNext()) { Map<String, Receipt> cache = caches.next(); prune(cache, now); if (cache.isEmpty()) caches.remove(); }
        }
        closeOutsideLock(closes);
        List<Connection> retry;
        synchronized (monitor) { retry = new ArrayList<>(closingConnections); }
        for (Connection connection : retry) if (connection.sender.hasPendingClose()) connection.sender.close(TEMPORARY, false);
    }

    public void advanceGames() { games.advanceNow(); }
    public int pendingGameTasks() { return games.pendingTasks(); }
    private void publishGame(GameSession session) {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            if (stopped) return;
            emit(lobby.publishGame(session, monotonicMs.getAsLong(), wallMs.getAsLong()), closes);
            refreshPresence(closes);
        }
        closeOutsideLock(closes);
    }
    private void failedGame(GameSession session) {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            if (stopped) return;
            emit(lobby.failGame(session, monotonicMs.getAsLong()), closes); refreshPresence(closes);
        }
        closeOutsideLock(closes);
    }

    private void prune(Map<String, Receipt> cache, long now) {
        cache.values().removeIf(receipt -> now - receipt.createdAt >= setting("requestCacheTtlMs"));
    }

    private void remove(Connection connection, CloseStatus status, boolean flush, List<Closure> closes) {
        if (connections.remove(connection.session.getId()) != connection) return;
        closingConnections.add(connection);
        String playerId = connection.principal.getName();
        int remaining = playerConnectionCounts.get(playerId) - 1;
        if (remaining == 0) playerConnectionCounts.remove(playerId); else playerConnectionCounts.put(playerId, remaining);
        closes.add(new Closure(connection, status, flush));
        LobbyCoordinator.Result result = lobby.disconnected(connection.connectionId, monotonicMs.getAsLong());
        if (!stopped) { emit(result, closes); refreshPresence(closes); }
    }

    private void broadcastDelta(List<ObjectNode> upserts, List<String> removed, List<Closure> closes) {
        ObjectNode payload = mapper.createObjectNode().put("baseRevision", presence.revision() - 1).put("revision", presence.revision());
        payload.set("upserts", mapper.valueToTree(upserts));
        payload.set("removedPlayerIds", mapper.valueToTree(removed));
        TextMessage message = frame("online.delta", null, payload);
        List<Connection> failed = new ArrayList<>();
        for (Connection connection : new ArrayList<>(connections.values())) {
            if (connection.subscribed && !connection.sender.offer(message)) failed.add(connection);
        }
        // Finish enqueueing revision N before a failed recipient's removal emits revision N+1.
        for (Connection connection : failed) remove(connection, TEMPORARY, false, closes);
    }

    private void offer(Connection connection, WebSocketMessage<?> message, List<Closure> closes) {
        if (!connection.sender.offer(message)) {
            if (connections.containsKey(connection.session.getId())) remove(connection, TEMPORARY, false, closes);
            else closes.add(new Closure(connection, TEMPORARY, false));
        }
    }

    private TextMessage frame(String type, String requestId, JsonNode payload) {
        ObjectNode message = mapper.createObjectNode().put("version", 1).put("type", type);
        if (requestId == null) message.putNull("requestId"); else message.put("requestId", requestId);
        message.set("payload", payload);
        return new TextMessage(message.toString());
    }

    private TextMessage error(String requestId, String code, boolean retryable) {
        ObjectNode payload = mapper.createObjectNode().put("code", code).put("message", code).put("retryable", retryable);
        if (retryable) payload.put("retryAfterMs", 1000);
        return frame("error", requestId, payload);
    }

    private void closeOutsideLock(List<Closure> closes) {
        for (Closure closure : closes) {
            if (closure.connection.admitted) closure.connection.sender.close(closure.status, closure.flush);
            else {
                // Admission rejection only runs on the opening socket callback, never a simulation worker.
                // It is not retained, so hostile new handshakes cannot grow a rejected-close registry.
                try { closure.connection.session.close(closure.status); } catch (IOException ignored) { }
            }
        }
    }

    @Override @PreDestroy
    public void close() {
        List<Closure> closes = new ArrayList<>();
        synchronized (monitor) {
            if (stopped) return;
            stopped = true;
            for (Connection connection : new ArrayList<>(connections.values())) remove(connection, CloseStatus.GOING_AWAY, false, closes);
            receipts.clear();
            lobby.clear();
        }
        games.close();
        scheduler.shutdownNow();
        awaitStopped(scheduler, SHUTDOWN_FORCE_MS);
        closeOutsideLock(closes);
        senderExecutor.shutdown();
        // Waiting and all socket I/O stay outside the presence monitor, allowing close callbacks to finish.
        awaitStopped(senderExecutor, SHUTDOWN_GRACE_MS);
        if (closeExecutor != senderExecutor) { closeExecutor.shutdown(); awaitStopped(closeExecutor, SHUTDOWN_GRACE_MS); }
        synchronized (monitor) { closingConnections.clear(); }
    }

    private void awaitStopped(ExecutorService executor, long graceMs) {
        try {
            if (!executor.awaitTermination(graceMs, TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
                executor.awaitTermination(SHUTDOWN_FORCE_MS, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private final class Connection {
        final WebSocketSession session;
        final OnlinePrincipal principal;
        final String connectionId = UUID.randomUUID().toString();
        final BoundedSessionSender sender;
        final long openedAt;
        final Deque<Long> commands = new ArrayDeque<>();
        final Deque<Long> pings = new ArrayDeque<>();
        final Deque<Long> inputs = new ArrayDeque<>();
        long lastSeenAt;
        long lastPingAt;
        long lastRateError = Long.MIN_VALUE / 2;
        boolean welcomed;
        boolean subscribed;
        boolean admitted;
        JsonNode hello;
        TextMessage welcome;

        Connection(WebSocketSession session, OnlinePrincipal principal, long now) {
            this.session = session;
            this.principal = principal;
            this.openedAt = this.lastSeenAt = this.lastPingAt = now;
            this.sender = new BoundedSessionSender(session, senderExecutor, () -> disconnected(session), SEND_MAILBOX_MESSAGES, SEND_MAILBOX_BYTES, monotonicMs, closeExecutor);
        }
    }

    private static final class Receipt {
        final JsonNode message;
        final long createdAt;
        final LobbyCoordinator.Result result;
        Receipt(JsonNode message, long createdAt, LobbyCoordinator.Result result) { this.message = message; this.createdAt = createdAt; this.result = result; }
    }

    private final class Closure {
        final Connection connection;
        final CloseStatus status;
        final boolean flush;
        Closure(Connection connection, CloseStatus status, boolean flush) { this.connection = connection; this.status = status; this.flush = flush; }
    }
}
