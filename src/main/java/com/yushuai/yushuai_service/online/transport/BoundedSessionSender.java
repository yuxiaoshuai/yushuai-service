package com.yushuai.yushuai_service.online.transport;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Bounded mailbox: one writer, replaceable game snapshots, and FIFO control barriers. */
public final class BoundedSessionSender {
    public static final int DRAIN_BATCH_MESSAGES = 8;
    public static final long CONGESTION_TIMEOUT_MS = 5000;
    private static final CloseStatus CONGESTED = new CloseStatus(1013, "Online temporarily unavailable");
    private final WebSocketSession session;
    private final Executor executor;
    private final Executor closeExecutor;
    private final Runnable failed;
    private final LongSupplier monotonicMs;
    private final int maxMessages;
    private final int maxBytes;
    private final Deque<Pending> queue = new ArrayDeque<>();
    private int bytes;
    private boolean running;
    private boolean accepting = true;
    private boolean failureNotified;
    private boolean closeQueued;
    private boolean closeStarted;
    private boolean closeComplete;
    private boolean flushOnClose;
    private CloseStatus closing;
    private Pending inFlight;
    private long sendStartedAt;

    /** Compatibility constructor; production uses an independent bounded close executor. */
    public BoundedSessionSender(WebSocketSession session, Executor executor, Runnable failed, int maxMessages, int maxBytes) {
        this(session, executor, failed, maxMessages, maxBytes,
                () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), executor);
    }

    /** All times are monotonic milliseconds from the same clock used by checkCongestion. */
    public BoundedSessionSender(WebSocketSession session, Executor executor, Runnable failed, int maxMessages, int maxBytes,
                                LongSupplier monotonicMs, Executor closeExecutor) {
        if (maxMessages < 1 || maxBytes < 1) throw new IllegalArgumentException("Positive mailbox bounds required");
        this.session = Objects.requireNonNull(session);
        this.executor = Objects.requireNonNull(executor);
        this.failed = Objects.requireNonNull(failed);
        this.monotonicMs = Objects.requireNonNull(monotonicMs);
        this.closeExecutor = Objects.requireNonNull(closeExecutor);
        this.maxMessages = maxMessages;
        this.maxBytes = maxBytes;
    }

    /** Every ordinary message is a barrier. False requires caller unregister + close outside its state lock. */
    public boolean offer(WebSocketMessage<?> message) { return enqueue(null, message); }

    /** Only unsent snapshots for this room/match, after the last control barrier, can be superseded. */
    public boolean offerSnapshot(String key, WebSocketMessage<?> message) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Snapshot key required");
        return enqueue(key, message);
    }

    private boolean enqueue(String key, WebSocketMessage<?> message) {
        Objects.requireNonNull(message);
        boolean launch = false;
        synchronized (this) {
            if (!accepting) return false;
            Pending replaced = null;
            if (key != null) {
                Iterator<Pending> tail = queue.descendingIterator();
                while (tail.hasNext()) {
                    Pending pending = tail.next();
                    if (pending.key == null) break;
                    if (key.equals(pending.key)) { replaced = pending; break; }
                }
            }
            int retainedBytes = bytes - (replaced == null ? 0 : replaced.message.getPayloadLength());
            if ((replaced == null && queue.size() >= maxMessages) || message.getPayloadLength() > maxBytes - retainedBytes) {
                rejectMailbox();
                return false;
            }
            if (replaced != null) queue.remove(replaced);
            // Replacements move to the tail but retain the original wait age: 15Hz updates cannot hide congestion.
            queue.addLast(new Pending(key, message, replaced == null ? monotonicMs.getAsLong() : replaced.queuedAt));
            bytes = retainedBytes + message.getPayloadLength();
            if (!running) { running = true; launch = true; }
        }
        if (!launch) return true;
        try { dispatch(executor, this::drain); return true; }
        catch (RejectedExecutionException ex) {
            synchronized (this) { running = false; rejectMailbox(); }
            return false;
        }
    }

    /**
     * No callback or I/O here. True means the coordinator must unregister and close with 1013.
     * Oldest queued age covers executor starvation; in-flight age covers a blocked socket send.
     */
    public synchronized boolean checkCongestion(long nowMs) {
        if (!accepting || closing != null) return false;
        boolean stalled = inFlight != null && nowMs - sendStartedAt >= CONGESTION_TIMEOUT_MS;
        for (Pending pending : queue) if (nowMs - pending.queuedAt >= CONGESTION_TIMEOUT_MS) { stalled = true; break; }
        if (!stalled) return false;
        rejectMailbox();
        return true;
    }

    /** Caller holds this monitor. Discarding is explicit failure/connection closure, never successful delivery. */
    private void rejectMailbox() {
        accepting = false;
        queue.clear();
        bytes = 0;
        if (closing == null) closing = CONGESTED;
        flushOnClose = false;
    }

    /** Always schedules socket I/O. Repeated calls retry a rejected close task without changing its first close code. */
    public void close(CloseStatus status, boolean flush) {
        boolean launch = false;
        synchronized (this) {
            accepting = false;
            if (closing == null) { closing = Objects.requireNonNull(status); flushOnClose = flush; }
            if (!flush) flushOnClose = false;
            if (!flushOnClose) { queue.clear(); bytes = 0; }
            if (flushOnClose && !queue.isEmpty() && !running) { running = true; launch = true; }
        }
        if (launch) {
            try { dispatch(executor, this::drain); }
            catch (RejectedExecutionException ex) {
                synchronized (this) { running = false; queue.clear(); bytes = 0; flushOnClose = false; }
            }
        }
        requestClose();
    }

    /** Retain this sender in bounded maintenance state if task submission was rejected; close() retries it. */
    public synchronized boolean hasPendingClose() {
        return closing != null && !closeQueued && !closeStarted && !closeComplete
                && (!flushOnClose || (queue.isEmpty() && inFlight == null));
    }

    /** A queued/running close is not complete. Even a failed best-effort socket close releases maintenance ownership. */
    public synchronized boolean isCloseComplete() { return closeComplete; }

    private void requestClose() {
        synchronized (this) {
            if (!hasPendingClose()) return;
            closeQueued = true;
        }
        try { dispatch(closeExecutor, this::closeSocket); }
        catch (RejectedExecutionException ex) {
            synchronized (this) { closeQueued = false; }
            // No caller-runs fallback: this call may originate on the simulation thread.
        }
    }

    private void drain() {
        int sent = 0;
        while (true) {
            Pending pending;
            synchronized (this) {
                pending = queue.pollFirst();
                if (pending == null) running = false;
                else {
                    bytes -= pending.message.getPayloadLength();
                    inFlight = pending;
                    sendStartedAt = monotonicMs.getAsLong();
                }
            }
            if (pending == null) { requestClose(); return; }
            boolean sendFailed = false;
            try {
                if (!session.isOpen()) throw new IllegalStateException("Connection closed");
                session.sendMessage(pending.message);
            } catch (Exception ex) {
                // Never log frames, headers, principals, or exception text, which can contain credentials.
                sendFailed = true;
            } finally {
                synchronized (this) { if (inFlight == pending) inFlight = null; }
            }
            if (sendFailed) {
                synchronized (this) {
                    accepting = false; queue.clear(); bytes = 0; running = false; flushOnClose = false;
                    if (closing == null) closing = CloseStatus.SERVER_ERROR;
                }
                notifyFailure();
                requestClose();
                return;
            }
            if (++sent >= DRAIN_BATCH_MESSAGES && yieldToOtherConnections()) return;
        }
    }

    /** Keep running=true across the handoff so offers never schedule a second writer. */
    private boolean yieldToOtherConnections() {
        synchronized (this) { if (queue.isEmpty()) return false; }
        try { dispatch(executor, this::drain); return true; }
        catch (RejectedExecutionException ex) {
            synchronized (this) { running = false; rejectMailbox(); }
            notifyFailure();
            requestClose();
            return true;
        }
    }

    /** Called only by sender workers, outside the sender/state monitors; at most once for a connection. */
    private void notifyFailure() {
        synchronized (this) { if (failureNotified) return; failureNotified = true; }
        try { failed.run(); }
        catch (RuntimeException ignored) { /* Socket cleanup must still run if owner cleanup fails. */ }
    }

    private void closeSocket() {
        CloseStatus status;
        synchronized (this) {
            closeQueued = false;
            if (closeStarted || closeComplete) return;
            closeStarted = true;
            status = closing;
        }
        try { if (session.isOpen()) session.close(status); }
        catch (Exception ignored) { /* Unregistered already; container timeout also bounds outstanding sends. */ }
        finally { synchronized (this) { closeStarted = false; closeComplete = true; } }
    }

    /** Reject direct/caller-runs executors instead of doing network work on a producer or simulation thread. */
    private static void dispatch(Executor target, Runnable task) {
        Thread caller = Thread.currentThread();
        boolean[] submitting = { true };
        try {
            target.execute(() -> {
                // Same-thread reads occur only before execute returns or after this finally: no cross-thread flag race.
                if (Thread.currentThread() == caller && submitting[0]) throw new RejectedExecutionException("Asynchronous executor required");
                task.run();
            });
        } finally { submitting[0] = false; }
    }

    private static final class Pending {
        final String key;
        final WebSocketMessage<?> message;
        final long queuedAt;
        Pending(String key, WebSocketMessage<?> message, long queuedAt) { this.key = key; this.message = message; this.queuedAt = queuedAt; }
    }
}
