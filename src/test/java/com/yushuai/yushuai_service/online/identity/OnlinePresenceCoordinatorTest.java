package com.yushuai.yushuai_service.online.identity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yushuai.yushuai_service.online.protocol.ProtocolValidator;
import com.yushuai.yushuai_service.online.transport.OnlinePresenceCoordinator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** This package gives fixtures access to the deliberately non-public principal constructor. */
class OnlinePresenceCoordinatorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ProtocolValidator validator = new ProtocolValidator();
    private OnlineIdentityService identities;
    private OnlinePresenceCoordinator coordinator;
    private ManualExecutor sends;
    private ScheduledExecutorService scheduler;
    private AtomicLong time;

    @BeforeEach void setUp() {
        identities = mock(OnlineIdentityService.class);
        when(identities.isActive(any())).thenReturn(true);
        time = new AtomicLong();
        sends = new ManualExecutor();
        scheduler = mock(ScheduledExecutorService.class);
        coordinator = new OnlinePresenceCoordinator(identities, time::get, () -> 1700000000000L + time.get(), sends, scheduler, false);
    }

    @AfterEach void tearDown() { coordinator.close(); sends.runAll(); }

    @Test void aggregatesConcurrentTabsWithOrderedUniquePlayerDeltas() throws Exception {
        Capture observer = capture("observer");
        join(observer, principal("observer"));
        command(observer, "online.subscribe", "sub0", "{}");
        sends.runAll();
        List<Capture> captures = new ArrayList<>();
        for (int i = 0; i < 32; i++) captures.add(capture("tab" + i));
        IntStream.range(0, 32).parallel().forEach(i -> join(captures.get(i), principal("player" + i / 4)));
        sends.runAll();
        List<JsonNode> deltas = messages(observer, "online.delta");
        assertEquals(8, deltas.size());
        for (int i = 0; i < deltas.size(); i++) {
            assertEquals(i + 1, deltas.get(i).path("payload").path("baseRevision").asLong());
            assertEquals(i + 2, deltas.get(i).path("payload").path("revision").asLong());
        }
        coordinator.disconnected(captures.get(0).session);
        sends.runAll();
        assertEquals(8, messages(observer, "online.delta").size(), "One closed tab must not remove a player");
        for (int i = 1; i < 4; i++) coordinator.disconnected(captures.get(i).session);
        sends.runAll();
        JsonNode removed = messages(observer, "online.delta").get(8);
        assertEquals("player0", removed.path("payload").path("removedPlayerIds").get(0).asText());
        assertEquals(10, removed.path("payload").path("revision").asLong());
    }

    @Test void subscriptionRetriesHaveAckBeforeSnapshotAndNoExtraPresenceRevision() throws Exception {
        Capture socket = capture("one");
        join(socket, principal("p1"));
        command(socket, "online.subscribe", "request1", "{}");
        command(socket, "online.subscribe", "request1", "{}");
        command(socket, "online.sync", "request1", "{}");
        sends.runAll();
        List<JsonNode> frames = textMessages(socket);
        assertEquals("ack", frames.get(1).path("type").asText());
        assertEquals("online.snapshot", frames.get(2).path("type").asText());
        assertFalse(frames.get(1).path("payload").path("duplicate").asBoolean());
        assertTrue(frames.get(3).path("payload").path("duplicate").asBoolean());
        assertEquals(1, frames.get(4).path("payload").path("revision").asLong());
        assertEquals("REQUEST_ID_REUSED", frames.get(5).path("payload").path("code").asText());
    }

    @Test void lostLobbyAckReplaysCurrentRoomWithoutCreatingOrReclaimingIt() throws Exception {
        Capture first = capture("room_first"), second = capture("room_second");
        join(first, principal("owner")); command(first, "online.subscribe", "sub_first", "{}");
        command(first, "room.create", "create_once", "{\"gameId\":\"tank-battle\",\"capacity\":4}"); sends.runAll();
        JsonNode original = messages(first, "room.snapshot").get(0); String roomId = original.path("roomId").asText();
        first.messages.clear(); // Model an ACK/snapshot lost before the client received it.
        join(second, principal("owner")); command(second, "online.subscribe", "sub_second", "{}");
        command(second, "room.create", "create_once", "{\"gameId\":\"tank-battle\",\"capacity\":4}"); sends.runAll();
        assertTrue(messages(second, "ack").stream().filter(frame -> "create_once".equals(frame.path("requestId").asText())).findFirst().get().path("payload").path("duplicate").asBoolean());
        JsonNode recovered = messages(second, "room.snapshot").get(0);
        assertEquals(roomId, recovered.path("roomId").asText());
        assertEquals(1, recovered.path("payload").path("members").size());
        assertFalse(recovered.path("payload").path("selfControl").path("canControl").asBoolean());
        assertEquals(1, recovered.path("payload").path("selfControl").path("controlEpoch").asLong());
        command(second, "room.create", "create_once", "{\"gameId\":\"tank-battle\",\"capacity\":2}"); sends.runAll();
        assertEquals("REQUEST_ID_REUSED", messages(second, "error").get(0).path("payload").path("code").asText());
    }

    @Test void cachedLobbyFailureDoesNotBecomeASuccessAfterSubscription() throws Exception {
        Capture socket = capture("failure_retry"); join(socket, principal("owner"));
        command(socket, "room.create", "before_sub", "{\"gameId\":\"tank-battle\",\"capacity\":4}");
        command(socket, "online.subscribe", "sub", "{}");
        command(socket, "room.create", "before_sub", "{\"gameId\":\"tank-battle\",\"capacity\":4}");
        command(socket, "room.current", "current", "{}"); sends.runAll();
        assertEquals(2, messages(socket, "error").size());
        assertTrue(messages(socket, "error").stream().allMatch(frame -> "NOT_READY".equals(frame.path("payload").path("code").asText())));
        assertTrue(messages(socket, "room.snapshot").isEmpty()); assertEquals(1, messages(socket, "room.absent").size());
    }

    @Test void requestCacheIsBoundedWithoutEvictingLiveReceiptsAndExpiresMonotonically() throws Exception {
        Capture socket = capture("receipt_bound"); join(socket, principal("owner"));
        command(socket, "online.subscribe", "sub", "{}"); sends.runAll();
        for (int i = 0; i < 255; i++) {
            if (i % 8 == 0) time.addAndGet(1000);
            command(socket, "online.sync", "fill_" + i, "{}"); sends.runAll();
        }
        time.addAndGet(1000); command(socket, "online.sync", "overflow", "{}");
        command(socket, "online.sync", "fill_0", "{}"); sends.runAll();
        assertEquals("RATE_LIMITED", messages(socket, "error").get(0).path("payload").path("code").asText());
        assertTrue(messages(socket, "ack").stream().anyMatch(frame -> "fill_0".equals(frame.path("requestId").asText()) && frame.path("payload").path("duplicate").asBoolean()));
        time.set(152001); command(socket, "online.sync", "overflow", "{}"); sends.runAll();
        assertTrue(messages(socket, "ack").stream().anyMatch(frame -> "overflow".equals(frame.path("requestId").asText())));
    }

    @Test void heartbeatUsesMonotonicDeadlineAndPongRefreshesIt() throws Exception {
        Capture socket = capture("heartbeat");
        join(socket, principal("p1"));
        sends.runAll(); // Deliver welcome before advancing 10s; otherwise the new 5s congestion guard correctly closes it.
        time.set(10000); coordinator.maintenance(); sends.runAll();
        assertEquals(1, socket.messages.stream().filter(m -> m instanceof PingMessage).count());
        time.set(29999); coordinator.pong(socket.session);
        time.set(30000); coordinator.maintenance(); sends.runAll();
        assertNull(socket.closed);
        time.set(59999); coordinator.maintenance(); sends.runAll();
        assertEquals(1001, socket.closed.getCode());
        verify(scheduler, never()).scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any());
    }

    @Test void pongCannotExtendTheHelloDeadline() throws Exception {
        Capture socket = capture("nohello");
        coordinator.connected(socket.session, principal("p1"));
        time.set(4999); coordinator.pong(socket.session);
        time.set(5000); coordinator.maintenance(); sends.runAll();
        assertEquals(1001, socket.closed.getCode());
    }

    @Test void accountSwitchEvictsOldPrincipalAndPresenceOnNextCommand() throws Exception {
        Capture observer = capture("watcher");
        Capture old = capture("old");
        OnlinePrincipal oldPrincipal = principal("old_player");
        join(observer, principal("watcher"));
        command(observer, "online.subscribe", "sub1", "{}");
        join(old, oldPrincipal);
        when(identities.isActive(oldPrincipal)).thenReturn(false);
        command(old, "online.subscribe", "old_sub", "{}");
        sends.runAll();
        assertEquals(4001, old.closed.getCode());
        assertTrue(messages(old, "error").isEmpty(), "4001 triggers HTTP identity revalidation; do not send a terminal auth error first");
        List<JsonNode> deltas = messages(observer, "online.delta");
        assertEquals("old_player", deltas.get(1).path("payload").path("removedPlayerIds").get(0).asText());
        assertTrue(messages(old, "ack").isEmpty());
    }

    @Test void maintenanceAlsoEvictsInactivePrincipalsWithoutInput() throws Exception {
        Capture socket = capture("revoked");
        OnlinePrincipal principal = principal("p1");
        join(socket, principal);
        when(identities.isActive(principal)).thenReturn(false);
        coordinator.maintenance(); sends.runAll();
        assertEquals(4001, socket.closed.getCode());
    }

    @Test void connectionCapAndCommandRateAreRealAndFutureFeaturesReject() throws Exception {
        OnlinePrincipal principal = principal("p1");
        List<Capture> sockets = new ArrayList<>();
        for (int i = 0; i < 5; i++) { Capture socket = capture("limit" + i); sockets.add(socket); join(socket, principal); }
        sends.runAll();
        assertEquals(1013, sockets.get(4).closed.getCode());
        Capture socket = sockets.get(0);
        command(socket, "room.create", "room1", "{\"gameId\":\"tank-battle\",\"capacity\":2}");
        command(socket, "online.subscribe", "sub1", "{}");
        for (int i = 0; i < 15; i++) command(socket, "online.sync", "sync" + i, "{}");
        command(socket, "connection.ping", "ping1", "{}");
        sends.runAll();
        assertTrue(messages(socket, "error").stream().anyMatch(e -> "NOT_READY".equals(e.path("payload").path("code").asText())));
        assertEquals(1, messages(socket, "error").stream().filter(e -> "RATE_LIMITED".equals(e.path("payload").path("code").asText())).count());
        assertEquals(1, messages(socket, "connection.pong").size(), "Heartbeats have a separate budget");
        assertTrue(messages(socket, "ack").stream().noneMatch(e -> "room1".equals(e.path("requestId").asText())));
    }

    @Test void commandsBeforeHelloStillHaveACommandBudget() throws Exception {
        Capture socket = capture("prehello");
        coordinator.connected(socket.session, principal("p1"));
        for (int i = 0; i < 15; i++) command(socket, "online.subscribe", "early" + i, "{}");
        sends.runAll();
        List<JsonNode> errors = messages(socket, "error");
        assertEquals(10, errors.stream().filter(e -> "NOT_READY".equals(e.path("payload").path("code").asText())).count());
        assertEquals(1, errors.stream().filter(e -> "RATE_LIMITED".equals(e.path("payload").path("code").asText())).count());
    }

    @Test void invalidFrameAndBinaryCloseWithoutEchoingRawData() throws Exception {
        Capture socket = capture("malformed");
        join(socket, principal("p1"));
        coordinator.text(socket.session, "{secret-invalid-data");
        sends.runAll();
        assertEquals(1002, socket.closed.getCode());
        assertFalse(socket.messages.toString().contains("secret-invalid-data"));
        Capture binary = capture("binary");
        join(binary, principal("p2"));
        coordinator.rejectedBinary(binary.session); sends.runAll();
        assertEquals(1003, binary.closed.getCode());
    }

    @Test void contextCloseStopsWorkersAndSocketsBeforeServerLifecycleAndIsIdempotent() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(2);
        ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
        OnlinePresenceCoordinator managed = new OnlinePresenceCoordinator(identities, time::get, time::get, workers, heartbeat, false);
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        AtomicBoolean running = new AtomicBoolean();
        AtomicBoolean stoppedBeforeServer = new AtomicBoolean();
        Capture socket = capture("shutdown");
        doAnswer(call -> {
            socket.closed = call.getArgument(0); socket.open.set(false);
            managed.disconnected(socket.session); // Native close callbacks must be able to acquire the monitor.
            return null;
        }).when(socket.session).close(any(CloseStatus.class));
        context.registerBean("onlineCoordinator", OnlinePresenceCoordinator.class, () -> managed);
        context.registerBean("serverLifecycleProbe", SmartLifecycle.class, () -> new SmartLifecycle() {
            @Override public void start() { running.set(true); }
            @Override public boolean isRunning() { return running.get(); }
            @Override public void stop() {
                stoppedBeforeServer.set(workers.isTerminated() && heartbeat.isTerminated() && !socket.open.get());
                running.set(false);
            }
        });
        try {
            context.refresh();
            workers.submit(() -> {}).get(1, TimeUnit.SECONDS);
            heartbeat.submit(() -> {}).get(1, TimeUnit.SECONDS);
            managed.connected(socket.session, principal("p1"));
            StaticApplicationContext otherContext = new StaticApplicationContext();
            managed.onApplicationEvent(new ContextClosedEvent(otherContext));
            assertFalse(workers.isShutdown(), "A different context must not stop this registry");
            otherContext.close();
            context.close();
            assertTrue(stoppedBeforeServer.get(), "Online workers must stop before lifecycle/Tomcat stop");
            assertTrue(workers.isTerminated());
            assertTrue(heartbeat.isTerminated());
            managed.close();
            verify(socket.session, times(1)).close(any(CloseStatus.class));
        } finally {
            context.close(); managed.close(); workers.shutdownNow(); heartbeat.shutdownNow();
            assertTrue(workers.awaitTermination(1, TimeUnit.SECONDS));
            assertTrue(heartbeat.awaitTermination(1, TimeUnit.SECONDS));
        }
    }

    @Test void shutdownEscalatesAfterBoundedWaitWithoutHoldingPresenceMonitor() throws Exception {
        ExecutorService slow = mock(ExecutorService.class);
        ScheduledExecutorService timer = mock(ScheduledExecutorService.class);
        when(timer.awaitTermination(anyLong(), any())).thenReturn(true);
        ExecutorService probe = Executors.newSingleThreadExecutor();
        AtomicReference<OnlinePresenceCoordinator> managed = new AtomicReference<>();
        AtomicLong waits = new AtomicLong();
        when(slow.awaitTermination(anyLong(), any())).thenAnswer(call -> {
            // A callback from another thread would deadlock here if shutdown retained the registry monitor.
            probe.submit(() -> managed.get().maintenance()).get(1, TimeUnit.SECONDS);
            return waits.incrementAndGet() > 1;
        });
        managed.set(new OnlinePresenceCoordinator(identities, time::get, time::get, slow, timer, false));
        try {
            managed.get().close();
            managed.get().close();
            org.mockito.InOrder order = inOrder(slow);
            order.verify(slow).shutdown();
            order.verify(slow).awaitTermination(OnlinePresenceCoordinator.SHUTDOWN_GRACE_MS, TimeUnit.MILLISECONDS);
            order.verify(slow).shutdownNow();
            order.verify(slow).awaitTermination(OnlinePresenceCoordinator.SHUTDOWN_FORCE_MS, TimeUnit.MILLISECONDS);
            order.verifyNoMoreInteractions();
        } finally {
            probe.shutdownNow(); assertTrue(probe.awaitTermination(1, TimeUnit.SECONDS));
        }
    }

    @Test void interruptedShutdownForcesStopAndPreservesTheCallerInterrupt() throws Exception {
        ExecutorService sends = mock(ExecutorService.class);
        ScheduledExecutorService timer = mock(ScheduledExecutorService.class);
        when(timer.awaitTermination(anyLong(), any())).thenReturn(true);
        when(sends.awaitTermination(anyLong(), any())).thenThrow(new InterruptedException());
        OnlinePresenceCoordinator managed = new OnlinePresenceCoordinator(identities, time::get, time::get, sends, timer, false);
        try {
            managed.close();
            assertTrue(Thread.currentThread().isInterrupted());
            verify(sends).shutdownNow();
        } finally { Thread.interrupted(); }
    }

    private OnlinePrincipal principal(String id) { return new OnlinePrincipal(new OnlinePlayer(id, "Visitor", "guest"), "private-session", 1, Long.MAX_VALUE); }
    private void join(Capture socket, OnlinePrincipal principal) {
        coordinator.connected(socket.session, principal);
        command(socket, "connection.hello", "hello_" + socket.id, "{\"tabId\":\"tab_same_is_not_identity\"}");
    }
    private void command(Capture socket, String type, String requestId, String payload) {
        coordinator.text(socket.session, "{\"version\":1,\"type\":\"" + type + "\",\"requestId\":\"" + requestId + "\",\"payload\":" + payload + "}");
    }
    private List<JsonNode> messages(Capture socket, String type) throws Exception {
        return textMessages(socket).stream().filter(m -> type.equals(m.path("type").asText())).collect(Collectors.toList());
    }
    private List<JsonNode> textMessages(Capture socket) throws Exception {
        List<JsonNode> result = new ArrayList<>();
        for (WebSocketMessage<?> message : socket.messages) if (message instanceof TextMessage) {
            String raw = ((TextMessage) message).getPayload();
            result.add(validator.parse(raw, "s2c"));
            assertFalse(raw.contains("private-session"));
        }
        return result;
    }
    private Capture capture(String id) throws Exception {
        Capture capture = new Capture(id);
        when(capture.session.getId()).thenReturn(id);
        when(capture.session.isOpen()).thenAnswer(ignored -> capture.open.get());
        doAnswer(call -> { capture.messages.add(call.getArgument(0)); return null; }).when(capture.session).sendMessage(any());
        doAnswer(call -> { capture.closed = call.getArgument(0); capture.open.set(false); return null; }).when(capture.session).close(any(CloseStatus.class));
        return capture;
    }
    private static final class Capture {
        final String id;
        final WebSocketSession session = mock(WebSocketSession.class);
        final List<WebSocketMessage<?>> messages = Collections.synchronizedList(new ArrayList<>());
        final AtomicBoolean open = new AtomicBoolean(true);
        volatile CloseStatus closed;
        Capture(String id) { this.id = id; }
    }
    private static final class ManualExecutor extends AbstractExecutorService {
        private final Deque<Runnable> tasks = new ArrayDeque<>();
        private boolean stopped;
        @Override public synchronized void execute(Runnable runnable) { tasks.addLast(runnable); }
        void runAll() { while (true) { Runnable task; synchronized (this) { task = tasks.pollFirst(); } if (task == null) return; task.run(); } }
        @Override public void shutdown() { stopped = true; }
        @Override public List<Runnable> shutdownNow() { stopped = true; return Collections.emptyList(); }
        @Override public boolean isShutdown() { return stopped; }
        @Override public boolean isTerminated() { return stopped; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return stopped; }
    }
}
