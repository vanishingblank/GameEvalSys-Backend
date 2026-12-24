package com.eval.gameeval.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** Project deadlines are wall times in the configured application zone, inclusive for submissions. */
@Component
public class ScoringClock {
    private final InstantSource time;
    private final ZoneId zone;

    public ScoringClock(InstantSource time, @Value("${app.time-zone:Asia/Shanghai}") String zone) {
        this.time = time;
        this.zone = ZoneId.of(zone);
    }

    public OffsetDateTime now() {
        return OffsetDateTime.ofInstant(time.instant(), zone);
    }

    public static boolean pastDeadline(LocalDateTime now, LocalDateTime end) {
        return now.isAfter(end);
    }
}
