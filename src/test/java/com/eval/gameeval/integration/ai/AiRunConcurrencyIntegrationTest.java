package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.service.impl.AiRunLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

@ActiveProfiles("test")
@SpringBootTest(properties = {"app.ai.model=synthetic", "app.ai.requests-per-minute=2"})
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AiRunConcurrencyIntegrationTest {
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2030-03-31T15:59:58Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(BEFORE_MIDNIGHT);

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        InstantSource testInstantSource() { return NOW::get; }
    }

    @BeforeEach
    void beforeMidnight() {
        NOW.set(BEFORE_MIDNIGHT);
        db.update("""
                INSERT INTO sys_user (id, username, password, name, role, is_enabled)
                VALUES (?, ?, 'synthetic', 'Synthetic reviewer', 'admin', 1)
                """, actor, "ledger-" + actor);
    }

    @Autowired AiRunLedger ledger;
    @Autowired AiProperties settings;
    @Autowired JdbcTemplate db;
    private final long actor = ThreadLocalRandom.current().nextLong(1000000, Long.MAX_VALUE);

    @Test
    void simultaneousDuplicatesHaveOneOwnerAndAnotherUserCanUseSameKey() throws Exception {
        String key = UUID.randomUUID().toString();
        Callable<Long> operation = () -> {
            try {
                return ledger.start(actor, key, "sample", deadline());
            } catch (DuplicateKeyException ex) {
                return 0L;
            }
        };
        Long[] ids = race(operation, operation);
        assertThat(ids).containsOnlyOnce(0L);
        assertThat(ledger.fingerprint(actor, key)).isEqualTo("sample");
        assertThat(ledger.start(actor - 1, key, "other", deadline())).isPositive();
        assertThat(ledger.fingerprint(actor - 1, key)).isEqualTo("other");
    }

    @Test
    void lastBudgetSlotIsAtomicAndRepeatedSettlementCannotRefundTwice() throws Exception {
        long before = today();
        settings.setDailyTokens(before + 100);
        long a = start(), b = start();
        Long[] result = race(() -> attempt(a), () -> attempt(b));
        assertThat(result).containsOnlyOnce(0L);
        long winner = result[0] + result[1];
        assertThat(today()).isEqualTo(before + 100);
        assertThat(db.queryForObject("SELECT SUM(attempts) FROM ai_generation_run WHERE id IN (?,?)",
                Long.class, a, b)).isEqualTo(1L);
        var charge = winnerCharge.get();
        assertThat(charge.runId()).isEqualTo(winner);
        ledger.settle(charge, 10L, 20L, deadline());
        ledger.settle(charge, 1L, 2L, deadline());
        assertThat(today()).isEqualTo(before + 30);
        assertThat(db.queryForObject("SELECT input_tokens+output_tokens FROM ai_generation_run WHERE id=?",
                Long.class, winner)).isEqualTo(30);
        var repair = ledger.reserve(winner, 2, actor, 50, deadline());
        ledger.settle(repair, null, null, deadline());
        assertThat(today()).isEqualTo(before + 80);
        assertThat(db.queryForObject("SELECT status FROM ai_generation_call WHERE run_id=? AND attempt=2",
                String.class, winner)).isEqualTo("UNKNOWN");
        long third = start();
        assertThatThrownBy(() -> ledger.reserve(third, 1, actor, 1, deadline())).isInstanceOf(AiException.class);
        assertThat(today()).isEqualTo(before + 80);
    }

    @Test
    void settlementAfterShanghaiMidnightChargesTheReservationDayAndExpiredCallsRemainCharged() {
        long before = today();
        settings.setDailyTokens(before + 200);
        var first = ledger.reserve(start(), 1, actor, 100, deadline());
        assertThat(first.day()).isEqualTo(LocalDate.of(2030, 3, 31));
        var lost = ledger.reserve(start(), 1, actor, 100, deadline());
        NOW.set(BEFORE_MIDNIGHT.plusSeconds(3));
        long nextDay = today();
        ledger.settle(first, 20L, 10L, deadline());
        ledger.finish(first.runId(), null, deadline());
        assertThat(today()).isEqualTo(nextDay);
        NOW.set(BEFORE_MIDNIGHT.plusSeconds(121));
        ledger.expire();
        assertThat(db.queryForObject("SELECT status FROM ai_generation_call WHERE run_id=?", String.class,
                lost.runId())).isEqualTo("UNKNOWN");
        assertThat(db.queryForObject("SELECT error_code FROM ai_generation_run WHERE id=?", String.class,
                lost.runId())).isEqualTo("AI_EXPIRED");
        ledger.settle(lost, 1L, 2L, deadline());
        NOW.set(BEFORE_MIDNIGHT);
        assertThat(today()).isEqualTo(before + 130);
    }

    private Long[] race(Callable<Long> a, Callable<Long> b) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var left = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return a.call(); });
            var right = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return b.call(); });
            return new Long[]{left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS)};
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cancellationBeforeDispatchReturnsBothDebitsOnlyOnce() {
        long before = today();
        settings.setDailyTokens(before + 100);
        var call = ledger.reserve(start(), 1, actor, 100, deadline());
        ledger.cancelUnsent(call, deadline());
        ledger.cancelUnsent(call, deadline());
        assertThat(today()).isEqualTo(before);
        assertThat(db.queryForObject("SELECT amount FROM ai_budget_bucket WHERE period_type='MINUTE' AND requester_id=?",
                Long.class, actor)).isZero();
        assertThat(db.queryForObject("SELECT status FROM ai_generation_call WHERE run_id=?", String.class,
                call.runId())).isEqualTo("NOT_SENT");
        var sent = ledger.reserve(start(), 1, actor, 100, deadline());
        ledger.settle(sent, null, null, deadline());
        ledger.cancelUnsent(sent, deadline());
        assertThat(today()).isEqualTo(before + 100);
    }

    @Test
    void reviewAndRubricCanOwnTheSameKeyAndUseIndependentBuckets() throws Exception {
        String key = UUID.randomUUID().toString();
        settings.setDailyTokens(today() + 100);
        long reviewBefore = today("REVIEW");
        settings.setReviewDailyTokens(reviewBefore + 200);

        Callable<Long> review = () -> {
            try {
                return ledger.startReview(actor, key, "review", deadline());
            } catch (DuplicateKeyException ex) {
                return 0L;
            }
        };
        long rubric = ledger.start(actor, key, "rubric", deadline());
        Long[] reviews = race(review, review);
        assertThat(reviews).containsOnlyOnce(0L);
        long reviewRun = reviews[0] + reviews[1];
        assertThat(reviewRun).isPositive().isNotEqualTo(rubric);
        assertThat(ledger.fingerprint(actor, key)).isEqualTo("rubric");
        assertThat(ledger.reviewFingerprint(actor, key)).isEqualTo("review");
        assertThat(db.queryForMap("SELECT feature, prompt_version, schema_version FROM ai_generation_run WHERE id=?",
                reviewRun)).containsEntry("feature", "REVIEW").containsEntry("prompt_version", "review-v1")
                .containsEntry("schema_version", "peer_score_review_v1");

        assertThatThrownBy(() -> ledger.reserveReview(rubric, 1, actor, 100, deadline()))
                .isInstanceOf(AiException.class);
        assertThatThrownBy(() -> ledger.reserve(reviewRun, 1, actor, 100, deadline()))
                .isInstanceOf(AiException.class);
        var rubricCharge = ledger.reserve(rubric, 1, actor, 100, deadline());
        var reviewCharge = ledger.reserveReview(reviewRun, 1, actor, 100, deadline());
        long rubricReserved = today();
        ledger.settle(reviewCharge, 10L, 20L, deadline());
        ledger.settle(reviewCharge, 1L, 2L, deadline());
        assertThat(today("REVIEW")).isEqualTo(reviewBefore + 30);
        assertThat(today()).isEqualTo(rubricReserved);

        var canceled = ledger.reserveReview(reviewRun, 2, actor, 100, deadline());
        ledger.cancelUnsent(canceled, deadline());
        ledger.cancelUnsent(canceled, deadline());
        assertThat(today("REVIEW")).isEqualTo(reviewBefore + 30);
        assertThat(today()).isEqualTo(rubricReserved);
        assertThat(minuteAmount("REVIEW")).isEqualTo(1);
        assertThat(minuteAmount("RUBRIC")).isEqualTo(1);
        ledger.finish(reviewRun, null, deadline());
        assertThat(db.queryForObject("SELECT status FROM ai_generation_run WHERE id=?", String.class, reviewRun))
                .isEqualTo("SUCCEEDED");
        ledger.cancelUnsent(rubricCharge, deadline());
    }

    @Test
    void lastReviewBudgetSlotIsAtomicAndExpiryPreservesTheWinningCharge() throws Exception {
        long reviewBefore = today("REVIEW");
        settings.setReviewDailyTokens(reviewBefore + 100);
        long rubricBefore = today();
        long left = ledger.startReview(actor, UUID.randomUUID().toString(), "left-snapshot", deadline());
        long right = ledger.startReview(actor, UUID.randomUUID().toString(), "right-snapshot", deadline());
        Long[] winners = race(() -> reviewAttempt(left), () -> reviewAttempt(right));
        assertThat(winners).containsOnlyOnce(0L);
        long winner = winners[0] + winners[1];
        assertThat(today("REVIEW")).isEqualTo(reviewBefore + 100);
        assertThat(minuteAmount("REVIEW")).isEqualTo(1);
        assertThat(db.queryForObject("SELECT SUM(attempts) FROM ai_generation_run WHERE id IN (?,?)",
                Long.class, left, right)).isEqualTo(1L);

        NOW.set(BEFORE_MIDNIGHT.plusSeconds(121));
        ledger.expire();
        assertThat(db.queryForObject("SELECT status FROM ai_generation_call WHERE run_id=?", String.class, winner))
                .isEqualTo("UNKNOWN");
        assertThat(db.queryForObject("SELECT error_code FROM ai_generation_run WHERE id=?", String.class, winner))
                .isEqualTo("AI_EXPIRED");
        NOW.set(BEFORE_MIDNIGHT);
        assertThat(today("REVIEW")).isEqualTo(reviewBefore + 100);
        assertThat(today()).isEqualTo(rubricBefore);
    }

    @Test
    void synchronousResultsRequireALiveLeaseEvenBeforeTheExpirySweep() {
        long onTime = ledger.startReview(actor, UUID.randomUUID().toString(), "live", deadline());
        long review = ledger.startReview(actor, UUID.randomUUID().toString(), "expired", deadline());
        long draft = start();
        NOW.set(BEFORE_MIDNIGHT.plusSeconds(119));
        ledger.finish(onTime, null, deadline());
        assertThat(db.queryForObject("SELECT status FROM ai_generation_run WHERE id=?", String.class, onTime))
                .isEqualTo("SUCCEEDED");

        NOW.set(BEFORE_MIDNIGHT.plusSeconds(120));
        for (long run : new long[]{review, draft}) {
            assertThatThrownBy(() -> ledger.finish(run, null, deadline())).isInstanceOf(AiException.class);
            ledger.finish(run, "AI_UNAVAILABLE", deadline());
            assertThat(db.queryForObject("SELECT status FROM ai_generation_run WHERE id=?", String.class, run))
                    .isEqualTo("FAILED");
        }
    }

    @Test
    void sameSnapshotWithDifferentKeysHasOnlyOneRunningReview() throws Exception {
        Callable<Long> operation = () -> {
            try {
                return ledger.startReview(actor, UUID.randomUUID().toString(), "shared-snapshot", deadline());
            } catch (BusinessException ex) {
                assertThat(ex.getCode()).isEqualTo(409);
                return 0L;
            }
        };
        Long[] runs = race(operation, operation);
        assertThat(runs).containsOnlyOnce(0L);
        long winner = runs[0] + runs[1];
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ai_generation_run WHERE requester_id=? AND feature='REVIEW'",
                Long.class, actor)).isEqualTo(1);
        ledger.finish(winner, null, deadline());
        assertThat(operation.call()).isPositive().isNotEqualTo(winner);
    }

    @Test
    void differentTeachersCannotGenerateTheSameGroupVersionConcurrently() throws Exception {
        long peer = actor - 1;
        db.update("INSERT INTO sys_user (id,username,password,name,role,is_enabled) VALUES(?,?,'synthetic','Teacher','admin',1)",
                peer, "peer-" + peer);
        String version = UUID.randomUUID().toString();
        Long[] runs = race(() -> tryStartReview(actor, version), () -> tryStartReview(peer, version));
        assertThat(runs).containsOnlyOnce(0L);
        long winner = runs[0] + runs[1];
        ledger.finish(winner, null, deadline());
        assertThat(tryStartReview(peer, version)).isPositive().isNotEqualTo(winner);
    }

    private long tryStartReview(long teacher, String version) {
        try {
            return ledger.startReview(teacher, UUID.randomUUID().toString(), version, deadline());
        } catch (BusinessException conflict) {
            assertThat(conflict.getCode()).isEqualTo(409);
            return 0;
        }
    }

    private long reviewAttempt(long run) {
        try {
            return ledger.reserveReview(run, 1, actor, 100, deadline()).runId();
        } catch (AiException ex) {
            assertThat(ex.getStatus()).isEqualTo(429);
            return 0;
        }
    }

    private long minuteAmount(String feature) {
        return db.queryForObject("SELECT amount FROM ai_budget_bucket WHERE period_type='MINUTE' "
                + "AND requester_id=? AND feature=?", Long.class, actor, feature);
    }

    private final AtomicReference<AiRunLedger.Reservation> winnerCharge = new AtomicReference<>();

    private static long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(10); }
    private long start() { return ledger.start(actor, UUID.randomUUID().toString(), "sample", deadline()); }
    private long attempt(long id) {
        try {
            var charge = ledger.reserve(id, 1, actor, 100, deadline());
            winnerCharge.set(charge);
            return charge.runId();
        } catch (AiException ex) {
            assertThat(ex.getStatus()).isEqualTo(429);
            return 0;
        }
    }

    private LocalDate date() { return NOW.get().atZone(ZoneId.of("Asia/Shanghai")).toLocalDate(); }
    private long today() {
        return today("RUBRIC");
    }

    private long today(String feature) {
        return db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM ai_budget_bucket WHERE period_type='DAY' " +
                "AND period_start=? AND requester_id=0 AND feature=?", Long.class, date().atStartOfDay(), feature);
    }
}
