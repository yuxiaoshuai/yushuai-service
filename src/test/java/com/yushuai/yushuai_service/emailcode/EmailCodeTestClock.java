package com.yushuai.yushuai_service.emailcode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

final class EmailCodeTestClock extends Clock {
    private Instant now;

    EmailCodeTestClock(String instant) {
        now = Instant.parse(instant);
    }

    void advance(Duration duration) { now = now.plus(duration); }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    @Override public Instant instant() { return now; }
}
