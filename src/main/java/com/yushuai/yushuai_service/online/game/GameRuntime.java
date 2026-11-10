package com.yushuai.yushuai_service.online.game;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One outstanding task per room, two workers, bounded queue; no thread/timer is allocated per match. */
public final class GameRuntime implements AutoCloseable {
    public static final int WORKERS = 2, TASK_CAPACITY = 64;
    private final Set<GameSession> pending = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers;
    private final Supplier<Collection<GameSession>> sessions;
    private final Consumer<GameSession> publish, failed;
    private final LongSupplier monotonic, wall;
    private final ScheduledFuture<?> pulse;
    private volatile boolean closed;

    public GameRuntime(ScheduledExecutorService timer, Supplier<Collection<GameSession>> sessions,
                       Consumer<GameSession> publish, Consumer<GameSession> failed, LongSupplier monotonic, LongSupplier wall, boolean schedule) {
        this.sessions = sessions; this.publish = publish; this.failed = failed; this.monotonic = monotonic; this.wall = wall;
        AtomicInteger sequence = new AtomicInteger();
        workers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(TASK_CAPACITY), task -> {
            Thread thread = new Thread(task, "online-game-" + sequence.incrementAndGet()); thread.setDaemon(true); return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
        pulse = schedule ? timer.scheduleWithFixedDelay(this::pulse, 5, 5, TimeUnit.MILLISECONDS) : null;
    }
    public void pulse() {
        if (closed) return;
        for (GameSession session : sessions.get()) {
            if (!pending.add(session)) continue;
            try { workers.execute(() -> {
                try { if (!closed && session.advance(monotonic.getAsLong(), wall.getAsLong())) publish.accept(session); }
                catch (RuntimeException error) { if (!closed) failed.accept(session); }
                finally { pending.remove(session); }
            }); }
            catch (RejectedExecutionException full) { pending.remove(session); if (!closed) failed.accept(session); }
        }
    }
    /** Deterministic test driver uses the same advance/publication path without changing the fixed step. */
    public void advanceNow() {
        if (closed) return;
        for (GameSession session : sessions.get()) if (session.advance(monotonic.getAsLong(), wall.getAsLong())) publish.accept(session);
    }
    public int pendingTasks() { return pending.size(); }
    @Override public void close() {
        closed = true; if (pulse != null) pulse.cancel(false); workers.shutdownNow();
        try { workers.awaitTermination(2, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        pending.clear();
    }
}
