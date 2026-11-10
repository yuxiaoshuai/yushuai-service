package com.yushuai.yushuai_service.online.transport;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BoundedSessionSenderTest {
    @Test void yieldsBetweenBatchesSoOtherConnectionsCanSend() throws Exception {
        WebSocketSession first = mock(WebSocketSession.class);
        WebSocketSession second = mock(WebSocketSession.class);
        when(first.isOpen()).thenReturn(true);
        when(second.isOpen()).thenReturn(true);
        Deque<Runnable> tasks = new ArrayDeque<>();
        BoundedSessionSender busy = new BoundedSessionSender(first, tasks::addLast, () -> {}, 32, 4096);
        BoundedSessionSender other = new BoundedSessionSender(second, tasks::addLast, () -> {}, 32, 4096);
        for (int i = 0; i < 12; i++) assertTrue(busy.offer(new TextMessage("busy" + i)));
        assertTrue(other.offer(new TextMessage("other")));
        tasks.removeFirst().run();
        verify(first, times(BoundedSessionSender.DRAIN_BATCH_MESSAGES)).sendMessage(any());
        verify(second, never()).sendMessage(any());
        tasks.removeFirst().run();
        verify(second).sendMessage(any());
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        verify(first, times(12)).sendMessage(any());
    }

    @Test void serializesConcurrentProducersThroughOneDrain() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.isOpen()).thenReturn(true);
        ExecutorService executor = Executors.newFixedThreadPool(4);
        CountDownLatch delivered = new CountDownLatch(100);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        doAnswer(call -> {
            int current = active.incrementAndGet(); maximum.accumulateAndGet(current, Math::max);
            active.decrementAndGet(); delivered.countDown(); return null;
        }).when(socket).sendMessage(any());
        BoundedSessionSender sender = new BoundedSessionSender(socket, executor, () -> fail("Unexpected send failure"), 128, 4096);
        try {
            java.util.stream.IntStream.range(0, 100).parallel().forEach(i -> assertTrue(sender.offer(new TextMessage("frame" + i))));
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            assertEquals(1, maximum.get());
        } finally { sender.close(CloseStatus.NORMAL, false); executor.shutdown(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test void boundsMailboxByCountAndEncodedBytesWithoutCallerIo() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.isOpen()).thenReturn(true);
        Deque<Runnable> tasks = new ArrayDeque<>();
        BoundedSessionSender sender = new BoundedSessionSender(socket, tasks::addLast, () -> {}, 2, 6);
        assertTrue(sender.offer(new TextMessage("汉")));
        assertTrue(sender.offer(new TextMessage("汉")));
        assertFalse(sender.offer(new TextMessage("x")));
        verify(socket, never()).sendMessage(any());
        sender.close(new CloseStatus(1013), false);
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        verify(socket).close(any(CloseStatus.class));
        verify(socket, never()).sendMessage(any());

        BoundedSessionSender bytesOnly = new BoundedSessionSender(socket, tasks::addLast, () -> {}, 10, 3);
        assertTrue(bytesOnly.offer(new TextMessage("汉")));
        assertFalse(bytesOnly.offer(new TextMessage("x")), "UTF-8 byte bound applies before the message-count bound");
        bytesOnly.close(new CloseStatus(1013), false);
        while (!tasks.isEmpty()) tasks.removeFirst().run();
    }

    @Test void rejectsGlobalExecutorSaturationAndClosesOnIoFailure() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.isOpen()).thenReturn(true);
        BoundedSessionSender rejected = new BoundedSessionSender(socket, task -> { throw new RejectedExecutionException(); }, () -> {}, 2, 20);
        assertFalse(rejected.offer(new TextMessage("x")));
        rejected.close(new CloseStatus(1013), false);
        assertTrue(rejected.hasPendingClose(), "Maintenance owns retry after executor rejection, never caller-runs I/O");
        assertFalse(rejected.isCloseComplete());
        verify(socket, never()).close(any(CloseStatus.class));

        WebSocketSession broken = mock(WebSocketSession.class);
        when(broken.isOpen()).thenReturn(true);
        doThrow(new java.io.IOException("never surface this" )).when(broken).sendMessage(any());
        AtomicInteger failures = new AtomicInteger();
        Deque<Runnable> tasks = new ArrayDeque<>();
        BoundedSessionSender sender = new BoundedSessionSender(broken, tasks::addLast, failures::incrementAndGet, 2, 20);
        assertTrue(sender.offer(new TextMessage("x")));
        tasks.removeFirst().run();
        assertEquals(1, failures.get());
        assertFalse(sender.offer(new TextMessage("y")));
        while (!tasks.isEmpty()) tasks.removeFirst().run();
        verify(broken).close(CloseStatus.SERVER_ERROR);
    }

    @Test void coalescesOnlyMatchingUnsentRoomMatchAndKeepsOtherKeys() throws Exception {
        Fixture f = new Fixture(3, 100);
        assertTrue(f.sender.offerSnapshot("room-a/match-1", new TextMessage("a1")));
        assertTrue(f.sender.offerSnapshot("room-b/match-1", new TextMessage("b1")));
        assertTrue(f.sender.offerSnapshot("room-a/match-2", new TextMessage("next-match")));
        assertTrue(f.sender.offerSnapshot("room-a/match-1", new TextMessage("a2")), "Replacement consumes no extra slot");
        assertEquals(1, f.sends.size());
        f.drainSends();
        assertEquals(Arrays.asList("b1", "next-match", "a2"), f.delivered);
        assertEquals(0, f.failures.get());
    }

    @Test void controlsRemainFifoAndSnapshotsCannotReplaceAcrossTheirBarrier() throws Exception {
        Fixture f = new Fixture(8, 100);
        f.sender.offerSnapshot("r/m", new TextMessage("tick-1"));
        f.sender.offerSnapshot("r/m", new TextMessage("tick-2"));
        f.sender.offer(new TextMessage("invite"));
        f.sender.offerSnapshot("r/m", new TextMessage("tick-3"));
        f.sender.offerSnapshot("r/m", new TextMessage("tick-4"));
        f.sender.offer(new TextMessage("finished"));
        f.sender.offerSnapshot("r/m", new TextMessage("tick-5"));
        f.drainSends();
        assertEquals(Arrays.asList("tick-2", "invite", "tick-4", "finished", "tick-5"), f.delivered);
    }

    @Test void replacementRecomputesUtf8BytesAndOverLimitFailsInsteadOfDroppingAControl() throws Exception {
        Fixture f = new Fixture(2, 6);
        assertTrue(f.sender.offerSnapshot("r/m", new TextMessage("汉")));
        assertTrue(f.sender.offerSnapshot("r/m", new TextMessage("汉字")));
        assertTrue(f.sender.offerSnapshot("r/m", new TextMessage("a")));
        assertTrue(f.sender.offer(new TextMessage("12345")), "Replacing with fewer bytes frees the previous byte budget");
        f.drainSends();
        assertEquals(Arrays.asList("a", "12345"), f.delivered);

        Fixture overflow = new Fixture(2, 6);
        assertTrue(overflow.sender.offer(new TextMessage("control".substring(0, 1))));
        assertTrue(overflow.sender.offerSnapshot("r/m", new TextMessage("a")));
        assertFalse(overflow.sender.offerSnapshot("r/m", new TextMessage("汉字")));
        assertFalse(overflow.sender.offer(new TextMessage("new")));
        assertTrue(overflow.sender.hasPendingClose());
        verify(overflow.socket, never()).sendMessage(any());
        overflow.sender.close(new CloseStatus(1013), false);
        overflow.drainCloses();
        assertEquals(1013, overflow.closed.get().getCode());
    }

    @Test void anInflightSnapshotIsNeverReplacedAndThereIsStillOnlyOneWriter() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.isOpen()).thenReturn(true);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1), deliveredAll = new CountDownLatch(4);
        List<String> delivered = new CopyOnWriteArrayList<>();
        AtomicInteger active = new AtomicInteger(), maximum = new AtomicInteger();
        doAnswer(call -> {
            active.incrementAndGet(); maximum.accumulateAndGet(active.get(), Math::max);
            String message = ((TextMessage) call.getArgument(0)).getPayload();
            if (message.equals("first")) { blocked.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); }
            delivered.add(message); active.decrementAndGet(); deliveredAll.countDown(); return null;
        }).when(socket).sendMessage(any());
        Deque<Runnable> closeTasks = new ArrayDeque<>();
        BoundedSessionSender sender = new BoundedSessionSender(socket, workers, () -> fail("Unexpected failure"), 3, 100, () -> 0L, closeTasks::addLast);
        try {
            assertTrue(sender.offerSnapshot("r/m", new TextMessage("first")));
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            assertTrue(sender.offerSnapshot("r/m", new TextMessage("second")));
            assertTrue(sender.offerSnapshot("r/m", new TextMessage("latest")));
            assertTrue(sender.offer(new TextMessage("control")));
            assertTrue(sender.offerSnapshot("r/m", new TextMessage("after-control")));
            release.countDown();
            assertTrue(deliveredAll.await(5, TimeUnit.SECONDS));
            assertEquals(Arrays.asList("first", "latest", "control", "after-control"), delivered);
            assertEquals(1, maximum.get());
        } finally {
            release.countDown(); sender.close(CloseStatus.NORMAL, false);
            while (!closeTasks.isEmpty()) closeTasks.removeFirst().run();
            workers.shutdown(); assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test void queueWaitTimeoutCannotBeHiddenByContinuallyReplacingItsSnapshot() throws Exception {
        Fixture f = new Fixture(2, 100);
        assertTrue(f.sender.offerSnapshot("r/m", new TextMessage("old")));
        f.clock.set(4999);
        assertTrue(f.sender.offerSnapshot("r/m", new TextMessage("new")));
        assertFalse(f.sender.checkCongestion(f.clock.get()));
        f.clock.set(5000);
        assertTrue(f.sender.checkCongestion(f.clock.get()));
        assertFalse(f.sender.checkCongestion(6000), "Report congestion once");
        assertEquals(0, f.failures.get(), "Maintenance check only returns a decision; it must not callback under caller locks");
        verify(f.socket, never()).sendMessage(any());
        verify(f.socket, never()).close(any());
        f.sender.close(CloseStatus.NORMAL, false);
        f.drainCloses(); f.drainSends();
        assertEquals(1013, f.closed.get().getCode(), "Later cleanup must not overwrite the congestion code");
        assertTrue(f.sender.isCloseComplete());
    }

    @Test void completedSendResetsTheWaitAgeForANewSnapshot() throws Exception {
        Fixture f = new Fixture(2, 100);
        f.sender.offerSnapshot("r/m", new TextMessage("first"));
        f.drainSends();
        f.clock.set(6000);
        assertFalse(f.sender.checkCongestion(6000));
        f.sender.offerSnapshot("r/m", new TextMessage("next"));
        assertFalse(f.sender.checkCongestion(10999));
        assertTrue(f.sender.checkCongestion(11000));
    }

    @Test void blockedSendClosesOnIndependentExecutorAtFiveSecondsWithoutIoOrCallbackInCheck() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        AtomicBoolean open = new AtomicBoolean(true);
        when(socket.isOpen()).thenAnswer(call -> open.get());
        AtomicLong clock = new AtomicLong(100);
        AtomicInteger failures = new AtomicInteger();
        AtomicReference<BoundedSessionSender> reference = new AtomicReference<>();
        AtomicReference<CloseStatus> status = new AtomicReference<>();
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(call -> { assertFalse(Thread.holdsLock(reference.get())); blocked.countDown(); assertTrue(release.await(5, TimeUnit.SECONDS)); return null; }).when(socket).sendMessage(any());
        doAnswer(call -> { assertFalse(Thread.holdsLock(reference.get())); status.set(call.getArgument(0)); open.set(false); release.countDown(); return null; }).when(socket).close(any());
        ExecutorService workers = Executors.newSingleThreadExecutor();
        Deque<Runnable> closes = new ArrayDeque<>();
        BoundedSessionSender sender = new BoundedSessionSender(socket, workers, failures::incrementAndGet, 2, 100, clock::get, closes::addLast);
        reference.set(sender);
        try {
            sender.offerSnapshot("r/m", new TextMessage("blocked"));
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            assertFalse(sender.checkCongestion(5099));
            synchronized (sender) { assertTrue(sender.checkCongestion(5100)); }
            assertEquals(0, failures.get());
            assertNull(status.get());
            sender.close(new CloseStatus(1013), false);
            assertFalse(sender.isCloseComplete());
            assertEquals(1, closes.size());
            closes.removeFirst().run();
            assertEquals(1013, status.get().getCode());
            assertTrue(sender.isCloseComplete());
            sender.close(CloseStatus.NORMAL, false);
            assertTrue(closes.isEmpty());
        } finally { release.countDown(); workers.shutdown(); assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test void rejectedCloseIsVisibleAndRetryDoesNotExecuteOnProducerOrChangeTheFirstStatus() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.isOpen()).thenReturn(true);
        AtomicBoolean reject = new AtomicBoolean(true);
        Deque<Runnable> sends = new ArrayDeque<>(), closes = new ArrayDeque<>();
        BoundedSessionSender sender = new BoundedSessionSender(socket, sends::addLast, () -> fail("Caller owns removal"), 2, 100,
                () -> 0L, task -> { if (reject.get()) throw new RejectedExecutionException(); closes.addLast(task); });
        sender.close(new CloseStatus(1013), false);
        assertTrue(sender.hasPendingClose()); assertFalse(sender.isCloseComplete());
        verify(socket, never()).close(any());
        reject.set(false);
        sender.close(CloseStatus.NORMAL, false);
        sender.close(CloseStatus.NORMAL, false);
        assertFalse(sender.hasPendingClose()); assertFalse(sender.isCloseComplete());
        assertEquals(1, closes.size());
        closes.removeFirst().run();
        verify(socket).close(argThat(status -> status.getCode() == 1013));
        assertTrue(sender.isCloseComplete());
    }

    @Test void flushRetainsControlOrderAndSocketCloseCompletesOnlyAfterItsTaskActuallyRuns() throws Exception {
        Fixture f = new Fixture(3, 100);
        f.sender.offer(new TextMessage("error"));
        f.sender.offer(new TextMessage("last-control"));
        f.sender.close(CloseStatus.POLICY_VIOLATION, true);
        assertTrue(f.closes.isEmpty());
        f.drainSends();
        assertEquals(Arrays.asList("error", "last-control"), f.delivered);
        assertFalse(f.sender.isCloseComplete());
        assertEquals(1, f.closes.size());
        f.drainCloses();
        assertEquals(CloseStatus.POLICY_VIOLATION, f.closed.get());
        assertTrue(f.sender.isCloseComplete());
    }

    @Test void directOrCallerRunsExecutorsNeverPerformNetworkIoOnProducer() throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        BoundedSessionSender sender = new BoundedSessionSender(socket, Runnable::run, () -> fail("Unexpected callback"), 2, 100, () -> 0L, Runnable::run);
        assertFalse(sender.offerSnapshot("r/m", new TextMessage("frame")));
        sender.close(new CloseStatus(1013), false);
        assertTrue(sender.hasPendingClose());
        assertFalse(sender.isCloseComplete());
        verify(socket, never()).sendMessage(any());
        verify(socket, never()).close(any());
    }

    @Test void sendFailureNotifiesOnceOutsideMonitorAndCloseFailureStillCompletesCleanup() throws Exception {
        Fixture f = new Fixture(3, 100);
        doThrow(new java.io.IOException("private diagnostics")).when(f.socket).sendMessage(any());
        doAnswer(call -> { assertFalse(Thread.holdsLock(f.sender)); throw new java.io.IOException("private diagnostics"); }).when(f.socket).close(any());
        f.sender.offer(new TextMessage("one")); f.sender.offer(new TextMessage("two"));
        f.drainSends();
        assertEquals(1, f.failures.get());
        assertFalse(f.sender.isCloseComplete());
        f.drainCloses();
        assertTrue(f.sender.isCloseComplete());
        f.sender.close(CloseStatus.NORMAL, false); f.drainCloses();
        assertEquals(1, f.failures.get());
        verify(f.socket, times(1)).close(any());
    }

    private static final class Fixture {
        final WebSocketSession socket = mock(WebSocketSession.class);
        final AtomicLong clock = new AtomicLong();
        final AtomicInteger failures = new AtomicInteger();
        final AtomicReference<CloseStatus> closed = new AtomicReference<>();
        final Deque<Runnable> sends = new ArrayDeque<>(), closes = new ArrayDeque<>();
        final List<String> delivered = new ArrayList<>();
        BoundedSessionSender sender;
        Fixture(int maxMessages, int maxBytes) throws Exception {
            when(socket.isOpen()).thenAnswer(call -> closed.get() == null);
            sender = new BoundedSessionSender(socket, sends::addLast, () -> { assertFalse(Thread.holdsLock(this.sender)); failures.incrementAndGet(); }, maxMessages, maxBytes, clock::get, closes::addLast);
            doAnswer(call -> { assertFalse(Thread.holdsLock(sender)); delivered.add(((TextMessage) call.getArgument(0)).getPayload()); return null; }).when(socket).sendMessage(any());
            doAnswer(call -> { assertFalse(Thread.holdsLock(sender)); closed.set(call.getArgument(0)); return null; }).when(socket).close(any());
        }
        void drainSends() { while (!sends.isEmpty()) sends.removeFirst().run(); }
        void drainCloses() { while (!closes.isEmpty()) closes.removeFirst().run(); }
    }
}
