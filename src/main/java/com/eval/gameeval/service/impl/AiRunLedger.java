package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.mapper.AiGenerationMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class AiRunLedger {
    static final String PROMPT_VERSION = "rubric-v1";
    static final String SCHEMA_VERSION = "rubric_draft_v1";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final AiGenerationMapper mapper;
    private final AiProperties settings;
    private final InstantSource time;

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(time.instant(), ZONE);
    }

    public record Reservation(long runId, int attempt, LocalDate day, long tokens) {}

    // Keep client input out of both audit rows and the database driver's duplicate-key warnings.
    static String digest(String value) {
        try {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public long start(long user, String key, String hash) {
        LocalDateTime now = now();
        mapper.insertRun(user, digest(key), hash, settings.getProvider(), settings.getModel(), PROMPT_VERSION, SCHEMA_VERSION, now);
        return mapper.insertedId();
    }

    public String fingerprint(long user, String key) {
        return mapper.fingerprint(user, digest(key));
    }

    public Reservation reserve(long run, int attempt, long user, long tokens) {
        LocalDateTime now = now();
        if (mapper.nextAttempt(run, attempt) != 1) throw AiException.unavailable();
        debit("MINUTE", now.truncatedTo(ChronoUnit.MINUTES), user, 1, settings.getRequestsPerMinute());
        debit("DAY", now.toLocalDate().atStartOfDay(), 0, tokens, settings.getDailyTokens());
        mapper.insertCall(run, attempt, now.toLocalDate(), tokens, now);
        return new Reservation(run, attempt, now.toLocalDate(), tokens);
    }

    private void debit(String period, LocalDateTime start, long user, long amount, long limit) {
        mapper.ensureBucket(period, start, user);
        if (mapper.reserve(period, start, user, amount, limit) != 1) throw AiException.quota();
    }

    public void settle(Reservation call, Long input, Long output) {
        boolean known = input != null && output != null;
        int changed = mapper.settle(call.runId(), call.attempt(), known ? "SETTLED" : "UNKNOWN",
                input, output, now());
        if (changed == 0 || !known) return;
        long delta = Math.subtractExact(Math.addExact(input, output), call.tokens());
        if (delta != 0 && mapper.adjust(call.day().atStartOfDay(), delta) != 1) {
            throw new IllegalStateException("AI budget bucket missing");
        }
        mapper.addUsage(call.runId(), input, output);
    }

    public void finish(long id, String error) {
        LocalDateTime endedAt = now();
        int updated = mapper.finish(id, error == null ? "SUCCEEDED" : "FAILED", error, endedAt);
        // If settlement rolled back, close the unresolved attempt atomically without refunding it.
        if (updated == 1 && error != null) mapper.markUnresolved(id, endedAt);
        if (updated == 0 && error == null) throw AiException.unavailable();
    }

    @Scheduled(fixedDelay = 60000)
    public void expire() {
        // A switch-off after a crash must still close outstanding leases.
        mapper.expire(now());
    }
}
