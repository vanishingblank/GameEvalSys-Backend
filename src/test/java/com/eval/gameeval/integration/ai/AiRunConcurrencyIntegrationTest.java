package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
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
        return db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM ai_budget_bucket WHERE period_type='DAY' " +
                "AND period_start=? AND requester_id=0 AND feature='RUBRIC'", Long.class, date().atStartOfDay());
    }
}
