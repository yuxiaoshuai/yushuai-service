package com.yushuai.yushuai_service.emailcode;

import org.springframework.scheduling.annotation.Scheduled;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 单实例降级实现；按邮箱 compute，避免先查询后写入造成并发穿透。 */
public class MemoryCodeStore implements CodeStore {
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final EmailCodeProperties properties;
    private final Clock clock;

    public MemoryCodeStore(EmailCodeProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public SendResult reserve(String emailKey, String codeHash, String reservationId) {
        Instant now = clock.instant();
        LocalDate day = now.atZone(properties.getZone()).toLocalDate();
        AtomicReference<SendResult> result = new AtomicReference<>();
        entries.compute(emailKey, (key, current) -> {
            Entry entry = current == null ? new Entry() : current;
            if (entry.cooldownUntil != null && now.isBefore(entry.cooldownUntil)) {
                result.set(SendResult.TOO_FREQUENT);
                return entry;
            }
            if (!day.equals(entry.day)) {
                entry.day = day;
                entry.dailyCount = 0;
                entry.dayEnd = day.plusDays(1).atStartOfDay(properties.getZone()).toInstant();
            }
            if (entry.dailyCount >= properties.getDailyLimit()) {
                result.set(SendResult.DAILY_LIMIT);
                return entry;
            }
            entry.dailyCount++;
            entry.cooldownUntil = now.plus(properties.getCooldown());
            entry.expiresAt = now.plus(properties.getTtl());
            entry.codeHash = codeHash;
            entry.reservationId = reservationId;
            entry.attempts = 0;
            result.set(SendResult.ACCEPTED);
            return entry;
        });
        return result.get();
    }

    @Override
    public boolean consume(String emailKey, String codeHash) {
        Instant now = clock.instant();
        AtomicBoolean matched = new AtomicBoolean();
        entries.computeIfPresent(emailKey, (key, entry) -> {
            if (entry.codeHash == null || !now.isBefore(entry.expiresAt)) {
                entry.clearCode();
            } else if (MessageDigest.isEqual(entry.codeHash.getBytes(StandardCharsets.UTF_8),
                    codeHash.getBytes(StandardCharsets.UTF_8))) {
                matched.set(true);
                entry.clearCode();
            } else if (++entry.attempts >= properties.getMaxVerifyAttempts()) {
                entry.clearCode();
            }
            return entry;
        });
        return matched.get();
    }

    @Override
    public void invalidate(String emailKey, String reservationId) {
        entries.computeIfPresent(emailKey, (key, entry) -> {
            if (reservationId.equals(entry.reservationId)) entry.clearCode();
            return entry;
        });
    }

    /** 清理过期内容；保留尚未跨自然日的次数和跨午夜的冷却窗口。 */
    @Scheduled(fixedDelay = 60_000)
    public void evictExpired() {
        Instant now = clock.instant();
        entries.forEach((key, ignored) -> entries.computeIfPresent(key, (email, entry) -> {
            if (entry.codeHash != null && !now.isBefore(entry.expiresAt)) entry.clearCode();
            boolean dayExpired = entry.dayEnd == null || !now.isBefore(entry.dayEnd);
            boolean cooldownExpired = entry.cooldownUntil == null || !now.isBefore(entry.cooldownUntil);
            return dayExpired && cooldownExpired && entry.codeHash == null ? null : entry;
        }));
    }

    private static class Entry {
        LocalDate day;
        Instant dayEnd;
        int dailyCount;
        Instant cooldownUntil;
        Instant expiresAt;
        String codeHash;
        String reservationId;
        int attempts;

        void clearCode() {
            codeHash = null;
            reservationId = null;
            expiresAt = null;
            attempts = 0;
        }
    }
}
