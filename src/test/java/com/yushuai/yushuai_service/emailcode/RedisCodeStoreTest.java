package com.yushuai.yushuai_service.emailcode;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.yushuai.yushuai_service.emailcode.CodeStore.SendResult.ACCEPTED;
import static com.yushuai.yushuai_service.emailcode.CodeStore.SendResult.DAILY_LIMIT;
import static com.yushuai.yushuai_service.emailcode.CodeStore.SendResult.TOO_FREQUENT;
import static org.junit.jupiter.api.Assertions.*;

/** 显式设置 REDIS_TEST_PORT 后，对本机独立 Redis 执行真实 Lua；不连接默认生产 Redis。 */
@EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "[0-9]+")
class RedisCodeStoreTest {
    private static LettuceConnectionFactory connection;
    private static StringRedisTemplate redis;
    private final List<String> ownedKeys = new ArrayList<>();
    private EmailCodeProperties properties;
    private MutableClock clock;
    private RedisCodeStore store;
    private String emailKey;

    @BeforeAll
    static void connect() {
        connection = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv("REDIS_TEST_PORT")));
        connection.afterPropertiesSet();
        redis = new StringRedisTemplate(connection);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void disconnect() {
        if (connection != null) connection.destroy();
    }

    @BeforeEach
    void setUp() {
        properties = new EmailCodeProperties();
        clock = new MutableClock(Instant.parse("2026-11-10T03:00:00Z"));
        store = new RedisCodeStore(redis, properties, clock);
        emailKey = "test-" + UUID.randomUUID();
        ownedKeys.add(base() + "code");
        ownedKeys.add(base() + "cooldown");
        ownedKeys.add(base() + "daily:20261110");
        ownedKeys.add(base() + "daily:20261111");
    }

    @AfterEach
    void cleanOnlyOwnedKeys() {
        // 每次仅清理当前测试的一条随机命名 key；绝不 FLUSHDB 或扫描其他业务数据。
        for (String key : ownedKeys) redis.delete(key);
    }

    @Test
    void storesDigestWithFiveMinuteExpiryAndConsumesOnlyOnce() {
        assertEquals(ACCEPTED, store.reserve(emailKey, "digest-a", "reservation-a"));
        assertEquals("digest-a", redis.opsForHash().get(base() + "code", "digest"));
        long ttl = redis.getExpire(base() + "code", TimeUnit.MILLISECONDS);
        assertTrue(ttl > 290_000 && ttl <= 300_000);
        assertTrue(store.consume(emailKey, "digest-a"));
        assertFalse(store.consume(emailKey, "digest-a"));
        assertEquals(TOO_FREQUENT, store.reserve(emailKey, "digest-b", "reservation-b"));
    }

    @Test
    void concurrentReservationsOnlyGrantOneSlotAcrossServiceInstances() throws Exception {
        RedisCodeStore secondInstance = new RedisCodeStore(redis, properties, clock);
        List<CodeStore.SendResult> results = concurrent(24,
                () -> secondInstance.reserve(emailKey, "digest", UUID.randomUUID().toString()));
        assertEquals(1, results.stream().filter(ACCEPTED::equals).count());
        assertEquals(23, results.stream().filter(TOO_FREQUENT::equals).count());
        assertEquals("1", redis.opsForValue().get(base() + "daily:20261110"));
    }

    @Test
    void concurrentCorrectVerificationsHaveOneWinner() throws Exception {
        store.reserve(emailKey, "digest", "reservation");
        List<Boolean> results = concurrent(24, () -> store.consume(emailKey, "digest"));
        assertEquals(1, results.stream().filter(Boolean.TRUE::equals).count());
    }

    @Test
    void sixthDailySendIsRejectedEvenAfterCooldownExpires() {
        for (int i = 0; i < 5; i++) {
            assertEquals(ACCEPTED, store.reserve(emailKey, "digest-" + i, "reservation-" + i));
            expireCooldown();
        }
        assertEquals(DAILY_LIMIT, store.reserve(emailKey, "digest-sixth", "reservation-sixth"));
        assertEquals("5", redis.opsForValue().get(base() + "daily:20261110"));
        assertTrue(store.consume(emailKey, "digest-4"));
    }

    @Test
    void naturalDayResetsQuotaButKeepsCrossMidnightCooldown() {
        clock.set(Instant.parse("2026-11-10T15:59:50Z")); // 上海 23:59:50。
        for (int i = 0; i < 5; i++) {
            assertEquals(ACCEPTED, store.reserve(emailKey, "digest-" + i, "reservation-" + i));
            if (i < 4) expireCooldown();
        }
        long dailyTtl = redis.getExpire(base() + "daily:20261110", TimeUnit.MILLISECONDS);
        assertTrue(dailyTtl > 0 && dailyTtl <= 10_000);
        clock.set(Instant.parse("2026-11-10T16:00:01Z"));
        assertEquals(TOO_FREQUENT, store.reserve(emailKey, "new-day-digest", "new-day-reservation"));
        expireCooldown();
        assertEquals(ACCEPTED, store.reserve(emailKey, "new-day-digest", "new-day-reservation"));
        assertEquals("1", redis.opsForValue().get(base() + "daily:20261111"));
        assertEquals("5", redis.opsForValue().get(base() + "daily:20261110"));
    }

    @Test
    void fiveWrongAttemptsInvalidateCodeWithoutClearingLimits() {
        store.reserve(emailKey, "correct-digest", "reservation");
        for (int i = 0; i < 5; i++) assertFalse(store.consume(emailKey, "wrong-digest"));
        assertFalse(store.consume(emailKey, "correct-digest"));
        assertEquals(TOO_FREQUENT, store.reserve(emailKey, "new-digest", "new-reservation"));
    }

    @Test
    void oldSmtpFailureCannotInvalidateNewReservation() {
        store.reserve(emailKey, "old-digest", "old-reservation");
        expireCooldown();
        store.reserve(emailKey, "new-digest", "new-reservation");
        store.invalidate(emailKey, "old-reservation");
        assertTrue(store.consume(emailKey, "new-digest"));
    }

    @Test
    void smtpFailureInvalidatesOnlyCodeAndKeepsUsedQuota() {
        store.reserve(emailKey, "digest", "reservation");
        store.invalidate(emailKey, "reservation");
        assertFalse(store.consume(emailKey, "digest"));
        assertEquals(TOO_FREQUENT, store.reserve(emailKey, "new-digest", "new-reservation"));
        assertEquals("1", redis.opsForValue().get(base() + "daily:20261110"));
    }

    @Test
    void redisExpiryMakesCodeInvalid() throws Exception {
        store.reserve(emailKey, "digest", "reservation");
        // 直接推进 Redis TTL，无需等待生产设置的五分钟。
        assertTrue(redis.expire(base() + "code", Duration.ofMillis(1)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (Boolean.TRUE.equals(redis.hasKey(base() + "code")) && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertFalse(store.consume(emailKey, "digest"));
    }

    private void expireCooldown() {
        assertTrue(redis.expire(base() + "cooldown", Duration.ZERO));
    }

    private String base() {
        return "email-code:{" + emailKey + "}:";
    }

    private static <T> List<T> concurrent(int count, Callable<T> call) throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(count);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) futures.add(workers.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("测试启动超时");
                return call.call();
            }));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) results.add(future.get(10, TimeUnit.SECONDS));
            return results;
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;

        private MutableClock(Instant now) { this.now = new AtomicReference<>(now); }
        private void set(Instant value) { now.set(value); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return now.get(); }
    }
}
