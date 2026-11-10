package com.yushuai.yushuai_service.emailcode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.yushuai.yushuai_service.emailcode.CodeStore.SendResult.*;
import static org.junit.jupiter.api.Assertions.*;

class MemoryCodeStoreTest {
    private EmailCodeTestClock clock;
    private MemoryCodeStore store;

    @BeforeEach
    void setUp() {
        clock = new EmailCodeTestClock("2026-11-10T04:00:00Z");
        store = new MemoryCodeStore(new EmailCodeProperties(), clock);
    }

    @Test
    void enforcesExactCooldownAndFivePerNaturalDay() {
        assertEquals(ACCEPTED, store.reserve("email", "hash", "1"));
        clock.advance(Duration.ofMillis(59_999));
        assertEquals(TOO_FREQUENT, store.reserve("email", "hash", "2"));
        clock.advance(Duration.ofMillis(1));
        for (int i = 2; i <= 5; i++) {
            assertEquals(ACCEPTED, store.reserve("email", "hash", "" + i));
            clock.advance(Duration.ofSeconds(60));
        }
        store.evictExpired();
        assertEquals(DAILY_LIMIT, store.reserve("email", "hash", "6"));
        assertEquals(ACCEPTED, store.reserve("other-email", "hash", "1"));
    }

    @Test
    void cooldownSurvivesMidnightButDailyQuotaResetsAtShanghaiMidnight() {
        clock = new EmailCodeTestClock("2026-11-10T15:55:30Z");
        store = new MemoryCodeStore(new EmailCodeProperties(), clock);
        for (int i = 0; i < 5; i++) {
            assertEquals(ACCEPTED, store.reserve("email", "hash", "" + i));
            if (i < 4) clock.advance(Duration.ofMinutes(1));
        }
        clock.advance(Duration.ofSeconds(30)); // 上海 00:00:00，距上次发送仅 30 秒。
        store.evictExpired();
        assertEquals(TOO_FREQUENT, store.reserve("email", "new", "new"));
        clock.advance(Duration.ofSeconds(30));
        assertEquals(ACCEPTED, store.reserve("email", "new", "new"));
    }

    @Test
    void codeExpiresAtFiveMinutesAndIsConsumedOnlyOnMatch() {
        store.reserve("email", "hash", "1");
        assertFalse(store.consume("email", "wrong"));
        clock.advance(Duration.ofMillis(299_999));
        assertTrue(store.consume("email", "hash"));
        assertFalse(store.consume("email", "hash"));
        store.reserve("email", "hash2", "2");
        clock.advance(Duration.ofMinutes(5));
        assertFalse(store.consume("email", "hash2"));
    }

    @Test
    void fiveWrongAttemptsInvalidateCodeAndResendReplacesPreviousCode() {
        store.reserve("email", "old", "1");
        clock.advance(Duration.ofMinutes(1));
        store.reserve("email", "new", "2");
        assertFalse(store.consume("email", "old"));
        for (int i = 0; i < 4; i++) assertFalse(store.consume("email", "wrong"));
        assertFalse(store.consume("email", "new"));
    }

    @Test
    void lateSmtpFailureCannotDeleteNewReservationOrRefundQuota() {
        store.reserve("email", "old", "1");
        clock.advance(Duration.ofMinutes(1));
        store.reserve("email", "new", "2");
        store.invalidate("email", "1");
        assertTrue(store.consume("email", "new"));
        assertEquals(TOO_FREQUENT, store.reserve("email", "again", "3"));
        clock.advance(Duration.ofMinutes(1));
        store.reserve("email", "third", "3");
        store.invalidate("email", "3");
        assertFalse(store.consume("email", "third"));
    }

    @Test
    void concurrentSendsAndVerificationsAllowOnlyOneWinner() throws Exception {
        assertEquals(1, race(() -> store.reserve("email", "hash", "same") == ACCEPTED));
        assertEquals(1, race(() -> store.consume("email", "hash")));
    }

    private long race(Callable<Boolean> action) throws Exception {
        var pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> tasks = new ArrayList<>();
        try {
            for (int i = 0; i < 32; i++) tasks.add(pool.submit(() -> {
                start.await();
                return action.call();
            }));
            start.countDown();
            int winners = 0;
            for (Future<Boolean> task : tasks) if (task.get(5, TimeUnit.SECONDS)) winners++;
            return winners;
        } finally {
            pool.shutdownNow();
        }
    }
}
