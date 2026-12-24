package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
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
    static final String PROMPT_VERSION = "rubric-v2";
    static final String SCHEMA_VERSION = "rubric_draft_v1";
    private static final String RUBRIC = "RUBRIC";
    private static final String REVIEW = "REVIEW";
    private static final String REVIEW_PROMPT_VERSION = "review-v1";
    private static final String REVIEW_SCHEMA_VERSION = "peer_score_review_v1";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final AiGenerationMapper mapper;
    private final AiProperties settings;
    private final InstantSource time;

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(time.instant(), ZONE);
    }

    public record Reservation(long runId, int attempt, long user, LocalDateTime minute, long tokens, String feature) {
        public LocalDate day() { return minute.toLocalDate(); }
    }

    private static double secondsLeft(long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw AiException.timeout();
        // MariaDB interprets a zero max_statement_time as unlimited.
        return Math.max(0.000001, remaining / 1_000_000_000.0);
    }

    // Keep client input out of both audit rows and the database driver's duplicate-key warnings.
    static String digest(String value) {
        try {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public long start(long user, String key, String hash, long deadline) {
        return start(user, digest(key), hash, RUBRIC, PROMPT_VERSION, SCHEMA_VERSION, deadline);
    }

    public long startReview(long user, String key, String hash, long deadline) {
        // Only serialize admission, across requesters and time buckets. Never hold this lock over HTTP.
        mapper.ensureBucket("QUEUE", LocalDateTime.of(1970, 1, 1, 0, 0), 0, REVIEW, secondsLeft(deadline));
        String keyDigest = digest(key);
        if (mapper.hasConcurrentReview(user, keyDigest, hash, secondsLeft(deadline))) {
            throw BusinessException.conflict("此评分快照正在复核，请稍后重试");
        }
        return start(user, keyDigest, hash, REVIEW, REVIEW_PROMPT_VERSION, REVIEW_SCHEMA_VERSION, deadline);
    }

    private long start(long user, String keyDigest, String hash, String feature, String promptVersion,
                       String schemaVersion, long deadline) {
        LocalDateTime now = now();
        mapper.insertRun(user, feature, keyDigest, hash, settings.getProvider(), settings.getModel(),
                promptVersion, schemaVersion, now, secondsLeft(deadline));
        return mapper.insertedId();
    }

    public String fingerprint(long user, String key) {
        return mapper.fingerprint(user, RUBRIC, digest(key));
    }

    public String reviewFingerprint(long user, String key) {
        return mapper.fingerprint(user, REVIEW, digest(key));
    }

    public Reservation reserve(long run, int attempt, long user, long tokens, long deadline) {
        return reserve(run, attempt, user, tokens, RUBRIC, settings.getDailyTokens(), deadline);
    }

    public Reservation reserveReview(long run, int attempt, long user, long tokens, long deadline) {
        return reserve(run, attempt, user, tokens, REVIEW, settings.getReviewDailyTokens(), deadline);
    }

    private Reservation reserve(long run, int attempt, long user, long tokens, String feature, long dailyTokens,
                                long deadline) {
        LocalDateTime now = now();
        var call = new Reservation(run, attempt, user, now.truncatedTo(ChronoUnit.MINUTES), tokens, feature);
        if (mapper.nextAttempt(run, attempt, user, feature, secondsLeft(deadline)) != 1) {
            throw AiException.unavailable();
        }
        debit("MINUTE", call.minute(), user, feature, 1, settings.getRequestsPerMinute(), deadline);
        debit("DAY", call.day().atStartOfDay(), 0, feature, tokens, dailyTokens, deadline);
        mapper.insertCall(run, attempt, call.day(), tokens, now, secondsLeft(deadline));
        secondsLeft(deadline); // Roll back both debits if the last write exhausted the budget.
        return call;
    }

    private void debit(String period, LocalDateTime start, long user, String feature, long amount, long limit,
                       long deadline) {
        mapper.ensureBucket(period, start, user, feature, secondsLeft(deadline));
        if (mapper.reserve(period, start, user, feature, amount, limit, secondsLeft(deadline)) != 1) {
            throw AiException.quota();
        }
    }

    // Only the caller that knows the HTTP request was never submitted can release both debits.
    public void cancelUnsent(Reservation call, long deadline) {
        if (mapper.settle(call.runId(), call.attempt(), "NOT_SENT", null, null, now(), secondsLeft(deadline)) == 0) return;
        if (mapper.adjust("MINUTE", call.minute(), call.user(), call.feature(), -1, secondsLeft(deadline)) != 1 ||
                mapper.adjust("DAY", call.day().atStartOfDay(), 0, call.feature(), -call.tokens(), secondsLeft(deadline)) != 1) {
            throw new IllegalStateException("AI budget bucket missing");
        }
    }

    public void settle(Reservation call, Long input, Long output, long deadline) {
        boolean known = input != null && output != null;
        int changed = mapper.settle(call.runId(), call.attempt(), known ? "SETTLED" : "UNKNOWN",
                input, output, now(), secondsLeft(deadline));
        if (changed == 0 || !known) return;
        long delta = Math.subtractExact(Math.addExact(input, output), call.tokens());
        if (delta != 0 && mapper.adjust("DAY", call.day().atStartOfDay(), 0, call.feature(), delta, secondsLeft(deadline)) != 1) {
            throw new IllegalStateException("AI budget bucket missing");
        }
        mapper.addUsage(call.runId(), input, output, secondsLeft(deadline));
        secondsLeft(deadline);
    }

    public void finish(long id, String error, long deadline) {
        // Sample the clock after any row-lock wait. Failure cleanup remains valid after expiry.
        if (error == null && mapper.lockRunning(id, secondsLeft(deadline)) == null) {
            throw AiException.unavailable();
        }
        LocalDateTime endedAt = now();
        int updated = mapper.finish(id, error == null ? "SUCCEEDED" : "FAILED", error, endedAt, secondsLeft(deadline));
        // If settlement rolled back, close the unresolved attempt atomically without refunding it.
        if (updated == 1 && error != null) mapper.markUnresolved(id, endedAt, secondsLeft(deadline));
        if (updated == 0 && error == null) throw AiException.unavailable();
        secondsLeft(deadline);
    }

    @Scheduled(fixedDelay = 60000)
    public void expire() {
        // A switch-off after a crash must still close outstanding leases.
        mapper.expire(now());
    }
}
