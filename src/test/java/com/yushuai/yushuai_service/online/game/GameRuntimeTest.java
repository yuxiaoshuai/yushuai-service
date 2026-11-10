package com.yushuai.yushuai_service.online.game;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GameRuntimeTest {
    @Test
    void fixedPulseNeverDuplicatesAnOutstandingSessionTask() throws Exception {
        ScheduledExecutorService timer = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> scheduled = mock(ScheduledFuture.class);
        doReturn(scheduled).when(timer).scheduleWithFixedDelay(any(Runnable.class), eq(5L), eq(5L), eq(TimeUnit.MILLISECONDS));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        FakeSession session = new FakeSession("room-one", () -> { entered.countDown(); return awaitRelease(release); });
        AtomicInteger failed = new AtomicInteger();
        GameRuntime runtime = new GameRuntime(timer, () -> Arrays.asList(session, session), value -> { }, value -> failed.incrementAndGet(), () -> 123, () -> 456, true);
        try {
            ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
            verify(timer).scheduleWithFixedDelay(callback.capture(), eq(5L), eq(5L), eq(TimeUnit.MILLISECONDS));
            callback.getValue().run(); await(entered);
            for (int pulse = 0; pulse < 10; pulse++) callback.getValue().run();
            assertEquals(1, session.calls.get()); assertEquals(1, runtime.pendingTasks()); assertEquals(0, failed.get());
            assertEquals(123, session.now); assertEquals(456, session.wall);
        } finally { runtime.close(); release.countDown(); }
        verify(scheduled).cancel(false);
        assertEquals(0, runtime.pendingTasks()); assertTrue(executor(runtime).isTerminated());
        // Runtime owns the worker pool and scheduled future, not the shared timer or room lifecycle.
        verify(timer, never()).shutdown(); verify(timer, never()).shutdownNow();
        assertEquals(0, session.closes.get());
    }

    @Test
    void aBlockedRoomDoesNotPreventAnotherRoomFromAdvancingAndPublishing() throws Exception {
        CountDownLatch slowEntered = new CountDownLatch(1), release = new CountDownLatch(1), published = new CountDownLatch(1);
        FakeSession slow = new FakeSession("slow", () -> { slowEntered.countDown(); return awaitRelease(release); });
        FakeSession fast = new FakeSession("fast", () -> true);
        List<GameSession> results = Collections.synchronizedList(new ArrayList<>());
        List<GameSession> failures = Collections.synchronizedList(new ArrayList<>());
        GameRuntime runtime = new GameRuntime(null, () -> Arrays.asList(slow, fast), value -> { results.add(value); published.countDown(); }, failures::add, () -> 10, () -> 20, false);
        try {
            runtime.pulse(); await(slowEntered); await(published);
            assertEquals(Collections.singletonList(fast), results); assertTrue(failures.isEmpty());
            assertEquals(1, slow.calls.get()); assertEquals(1, fast.calls.get());
            assertEquals(1, release.getCount()); assertNotEquals(slow.thread, fast.thread);
        } finally { runtime.close(); release.countDown(); }
    }

    @Test
    void twoWorkersAndSixtyFourQueuedTasksRejectOnlyTheExcessSession() throws Exception {
        CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        Set<Thread> executingThreads = ConcurrentHashMap.newKeySet();
        List<FakeSession> sessions = new ArrayList<>();
        int accepted = GameRuntime.WORKERS + GameRuntime.TASK_CAPACITY;
        for (int index = 0; index <= accepted; index++) sessions.add(new FakeSession("room-" + index, () -> {
            executingThreads.add(Thread.currentThread()); entered.countDown(); return awaitRelease(release);
        }));
        List<GameSession> failures = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger publications = new AtomicInteger();
        GameRuntime runtime = new GameRuntime(null, () -> new ArrayList<>(sessions), value -> publications.incrementAndGet(), failures::add, () -> 10, () -> 20, false);
        try {
            runtime.pulse(); await(entered);
            assertEquals(2, GameRuntime.WORKERS); assertEquals(64, GameRuntime.TASK_CAPACITY);
            assertEquals(66, runtime.pendingTasks()); assertEquals(64, executor(runtime).getQueue().size());
            assertEquals(2, executingThreads.size()); assertEquals(2, executor(runtime).getLargestPoolSize());
            assertEquals(Collections.singletonList(sessions.get(accepted)), failures);
            assertEquals(2, sessions.stream().mapToInt(value -> value.calls.get()).sum());
        } finally { runtime.close(); release.countDown(); }
        assertEquals(0, runtime.pendingTasks()); assertTrue(executor(runtime).isTerminated());
        assertEquals(2, sessions.stream().mapToInt(value -> value.calls.get()).sum());
        assertEquals(0, publications.get());
    }

    @Test
    void oneRoomExceptionCallsOnlyItsFailureCallbackAndOtherRoomsStillPublish() throws Exception {
        CountDownLatch failed = new CountDownLatch(1), published = new CountDownLatch(1);
        FakeSession broken = new FakeSession("broken", () -> { throw new IllegalStateException("test room failure"); });
        FakeSession good = new FakeSession("good", () -> true);
        List<GameSession> failures = Collections.synchronizedList(new ArrayList<>()), publications = Collections.synchronizedList(new ArrayList<>());
        GameRuntime runtime = new GameRuntime(null, () -> Arrays.asList(broken, good), value -> { publications.add(value); published.countDown(); },
                value -> { failures.add(value); failed.countDown(); }, () -> 10, () -> 20, false);
        try {
            runtime.pulse(); await(failed); await(published);
            assertEquals(Collections.singletonList(broken), failures); assertEquals(Collections.singletonList(good), publications);
            assertEquals(1, broken.calls.get()); assertEquals(1, good.calls.get());
        } finally { runtime.close(); }
    }

    @Test
    void closeInterruptsWorkersCancelsThePulseAndIsIdempotent() throws Exception {
        ScheduledExecutorService timer = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> scheduled = mock(ScheduledFuture.class);
        doReturn(scheduled).when(timer).scheduleWithFixedDelay(any(Runnable.class), anyLong(), anyLong(), any(TimeUnit.class));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), interrupted = new CountDownLatch(1);
        FakeSession session = new FakeSession("active", () -> {
            entered.countDown();
            try { release.await(); return true; }
            catch (InterruptedException shutdown) { interrupted.countDown(); Thread.currentThread().interrupt(); return false; }
        });
        AtomicInteger published = new AtomicInteger(), failed = new AtomicInteger();
        GameRuntime runtime = new GameRuntime(timer, () -> Collections.singletonList(session), value -> published.incrementAndGet(), value -> failed.incrementAndGet(), () -> 10, () -> 20, true);
        try {
            runtime.pulse(); await(entered); runtime.close(); await(interrupted);
            assertTrue(executor(runtime).isTerminated()); assertEquals(0, runtime.pendingTasks());
            runtime.close(); runtime.pulse(); runtime.advanceNow();
            assertEquals(1, session.calls.get()); assertEquals(0, published.get()); assertEquals(0, failed.get());
            verify(scheduled, atLeastOnce()).cancel(false);
        } finally { runtime.close(); release.countDown(); }
    }

    /** Latch deadlines detect a stuck test; they are not throughput or frame-time assertions. */
    private static void await(CountDownLatch latch) throws InterruptedException { assertTrue(latch.await(2, TimeUnit.SECONDS), "Task did not reach its synchronization point"); }
    private static boolean awaitRelease(CountDownLatch release) {
        try { release.await(); return true; }
        catch (InterruptedException shutdown) { Thread.currentThread().interrupt(); return false; }
    }
    private static ThreadPoolExecutor executor(GameRuntime runtime) throws Exception {
        Field workers = GameRuntime.class.getDeclaredField("workers"); workers.setAccessible(true); return (ThreadPoolExecutor) workers.get(runtime);
    }
    private static final class FakeSession implements GameSession {
        private final String room;
        private final BooleanSupplier step;
        final AtomicInteger calls = new AtomicInteger(), closes = new AtomicInteger();
        volatile Thread thread;
        volatile long now, wall;
        FakeSession(String room, BooleanSupplier step) { this.room = room; this.step = step; }
        @Override public boolean advance(long now, long wall) {
            calls.incrementAndGet(); thread = Thread.currentThread(); this.now = now; this.wall = wall; return step.getAsBoolean();
        }
        @Override public String roomId() { return room; }
        @Override public String matchId() { return "match-" + room; }
        @Override public void control(String playerId, String connectionId, long epoch, boolean connected) { }
        @Override public String loaded(String playerId, String connectionId, long epoch, String rulesVersion, String mapId, long now) { return null; }
        @Override public boolean started() { return true; }
        @Override public String input(String playerId, String connectionId, long epoch, int sequence, String direction, boolean fire, long now) { return null; }
        @Override public void leave(String playerId) { }
        @Override public ObjectNode staticMap() { return null; }
        @Override public View view(long wall) { return null; }
        @Override public void close() { closes.incrementAndGet(); }
    }
}
