package com.yushuai.yushuai_service.emailcode;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Redis 使用 Lua 同时检查并占用额度，支持多实例部署。 */
public class RedisCodeStore implements CodeStore {
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[2]) == 1 then return 1 end
            local count = tonumber(redis.call('GET', KEYS[3]) or '0')
            if count >= tonumber(ARGV[5]) then return 2 end
            redis.call('HSET', KEYS[1], 'digest', ARGV[1], 'reservation', ARGV[2], 'attempts', '0')
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            redis.call('SET', KEYS[2], '1', 'PX', ARGV[4])
            local current = redis.call('INCR', KEYS[3])
            if current == 1 then redis.call('PEXPIRE', KEYS[3], ARGV[6]) end
            return 0
            """, Long.class);

    private static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            local digest = redis.call('HGET', KEYS[1], 'digest')
            if not digest then return 0 end
            if digest == ARGV[1] then
                redis.call('DEL', KEYS[1])
                return 1
            end
            local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
            if attempts >= tonumber(ARGV[2]) then redis.call('DEL', KEYS[1]) end
            return 0
            """, Long.class);

    private static final DefaultRedisScript<Long> INVALIDATE = new DefaultRedisScript<>("""
            if redis.call('HGET', KEYS[1], 'reservation') == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final EmailCodeProperties properties;
    private final Clock clock;

    public RedisCodeStore(StringRedisTemplate redis, EmailCodeProperties properties, Clock clock) {
        this.redis = redis;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public SendResult reserve(String emailKey, String codeHash, String reservationId) {
        Instant now = clock.instant();
        LocalDate day = now.atZone(properties.getZone()).toLocalDate();
        Instant nextMidnight = day.plusDays(1).atStartOfDay(properties.getZone()).toInstant();
        long dayTtlMillis = Math.max(1, Duration.between(now, nextMidnight).toMillis());
        String base = keyBase(emailKey);
        // 同一邮箱的 key 共用 Redis Cluster hash tag；日期按网站所在时区分片。
        List<String> keys = List.of(base + "code", base + "cooldown",
                base + "daily:" + day.format(DateTimeFormatter.BASIC_ISO_DATE));
        Long result = redis.execute(RESERVE, keys, codeHash, reservationId,
                Long.toString(properties.getTtl().toMillis()),
                Long.toString(properties.getCooldown().toMillis()),
                Integer.toString(properties.getDailyLimit()), Long.toString(dayTtlMillis));
        if (result == null) {
            throw new IllegalStateException("Redis 未返回验证码额度结果");
        }
        return switch (result.intValue()) {
            case 0 -> SendResult.ACCEPTED;
            case 1 -> SendResult.TOO_FREQUENT;
            case 2 -> SendResult.DAILY_LIMIT;
            default -> throw new IllegalStateException("Redis 返回了未知验证码额度结果");
        };
    }

    @Override
    public boolean consume(String emailKey, String codeHash) {
        Long result = redis.execute(CONSUME, List.of(keyBase(emailKey) + "code"), codeHash,
                Integer.toString(properties.getMaxVerifyAttempts()));
        if (result == null) {
            throw new IllegalStateException("Redis 未返回验证码校验结果");
        }
        return result == 1L;
    }

    @Override
    public void invalidate(String emailKey, String reservationId) {
        // SMTP 失败仅撤销本次验证码；保留限流，防止故障期间被重复请求滥发。
        Long result = redis.execute(INVALIDATE, List.of(keyBase(emailKey) + "code"), reservationId);
        if (result == null) {
            throw new IllegalStateException("Redis 未返回验证码撤销结果");
        }
    }

    private static String keyBase(String emailKey) {
        return "email-code:{" + emailKey + "}:";
    }
}
