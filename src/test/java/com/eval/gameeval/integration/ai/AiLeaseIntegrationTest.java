package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.service.report.jobs.ReportJobs;
import com.eval.gameeval.service.report.jobs.ReportLeases.Lease;
import com.eval.gameeval.service.report.jobs.ReportLeases;
import com.eval.gameeval.service.report.jobs.ReportRow;
import com.eval.gameeval.service.report.jobs.ReportWorker;
import com.eval.gameeval.service.report.snapshot.ReportSnapshotService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@ActiveProfiles("test")
@SpringBootTest
@Import(LoopbackDeepSeek.class)
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"/db/test-fixtures.sql", "/db/scoring-fixtures.sql"},
        statements = "INSERT INTO scoring_record(project_id,group_info_id,user_id,total_score) VALUES (9001,9001,3,20)")
class AiLeaseIntegrationTest {
    private static final Instant BEFORE_MIDNIGHT = Instant.parse("2030-03-31T15:59:58Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(BEFORE_MIDNIGHT);
    private static final long PROJECT = 9001;
    private static final long ADMIN = 2;

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        InstantSource testInstantSource() { return NOW::get; }
    }

    private static final int OUTPUT_LIMIT = 40;
    @Autowired AiProperties settings;
    @Autowired ReportJobs jobs;
    @Autowired ReportLeases leases;
    @Autowired ReportWorker worker;
    @Autowired ReportSnapshotService snapshots;
    @Autowired ObjectMapper json;

    @BeforeEach
    void resetSettings() {
        NOW.set(BEFORE_MIDNIGHT);
        settings.setReportEnabled(true);
        settings.setReportQueueLimit(100);
        settings.setReportDailyTokens(10000);
        settings.setReportMaxOutputTokens(OUTPUT_LIMIT);
        settings.setRequestsPerMinute(30);
        db.update("UPDATE sys_user SET role='admin' WHERE id=?", ADMIN);
        db.update("UPDATE project SET is_deleted=0 WHERE id=?", PROJECT);
        db.update("UPDATE scoring_record SET is_malicious=0 WHERE project_id=?", PROJECT);
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("app.ai.enabled", () -> true);
        registry.add("app.ai.report-enabled", () -> true);
        registry.add("app.ai.report-worker-enabled", () -> false);
        registry.add("app.ai.report-daily-tokens", () -> 10000);
        registry.add("app.ai.requests-per-minute", () -> 30);
        registry.add("app.ai.model", () -> "deepseek-flash");
        registry.add("app.ai.api-key", () -> "synthetic");
        registry.add("app.ai.endpoint", () -> "http://127.0.0.1:1/chat/completions");
    }

    @Autowired JdbcTemplate db;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void reportHasOneCurrentRunAndClaimIndexIncludesLeaseExpiry() {
        assertThat(db.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name='ai_statistics_report'
                """, String.class))
                .contains("project_id", "current_run_id", "snapshot_json", "content_json", "status");
        assertThat(db.queryForList("""
                SELECT column_name FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name='ai_generation_run' AND index_name='idx_ai_report_claim'
                ORDER BY seq_in_index
                """, String.class)).containsExactly("feature", "status", "lease_until", "id");
        assertThat(db.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name='ai_generation_run'
                """, String.class)).contains("report_id", "lease_token");
    }

    @Test
    void duplicateEnqueueAndRetryAreAtomicAndReplayPrecedesSampleCheck() throws Exception {
        String key = key();
        long before = jobs.count(PROJECT);
        var results = race(() -> jobs.create(ADMIN, PROJECT, key).id(), () -> jobs.create(ADMIN, PROJECT, key).id());
        assertThat(results.get(0)).isEqualTo(results.get(1));
        long reportId = results.get(0);
        assertThat(jobs.count(PROJECT)).isEqualTo(before + 1);
        assertThat(jobs.list(PROJECT, 1, 1).get(0).id()).isEqualTo(reportId);
        assertThat(jobs.get(PROJECT, reportId).createdAt()).endsWith("+08:00");
        db.update("UPDATE scoring_record SET is_malicious=1 WHERE project_id=?", PROJECT);
        assertThat(jobs.create(ADMIN, PROJECT, key).id()).isEqualTo(reportId);
        assertThatThrownBy(() -> jobs.create(ADMIN, 9002, key))
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(409);
                    assertThat(ex.getRetryable()).isFalse();
                });
        assertThatThrownBy(() -> jobs.create(ADMIN, PROJECT, key()))
                .isInstanceOfSatisfying(AiException.class, ex -> assertThat(ex.getStatus()).isEqualTo(422));
        assertThat(jobs.count(PROJECT)).isEqualTo(before + 1);
        var first = leases.claim();
        assertThat(leases.fail(first, "NO_VALID_SAMPLES")).isTrue();
        assertThatThrownBy(() -> jobs.retry(ADMIN, PROJECT, reportId, key()))
                .isInstanceOfSatisfying(AiException.class, ex -> assertThat(ex.getStatus()).isEqualTo(422));
        db.update("UPDATE scoring_record SET is_malicious=0 WHERE project_id=?", PROJECT);
        String a = key(), b = key();
        var retries = race(() -> retry(reportId, a), () -> retry(reportId, b));
        assertThat(retries).containsExactlyInAnyOrder(true, false);
        String winner = retries.get(0) ? a : b;
        assertThat(jobs.retry(ADMIN, PROJECT, reportId, winner).id()).isEqualTo(reportId);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ai_generation_run WHERE report_id=?", Long.class, reportId))
                .isEqualTo(2);
        assertThat(leases.fail(first, "AI_UNAVAILABLE")).isFalse();
        assertThat(jobs.get(PROJECT, reportId).status()).isEqualTo("GENERATING");
        assertThat(leases.fail(leases.claim(), "NO_VALID_SAMPLES")).isTrue();
    }

    @Test
    void onlyTheNewOwnerCanFreezeRenewOrPublishAfterExpiry() throws Exception {
        long report = create().id();
        String snapshot = json.writeValueAsString(snapshots.capture(PROJECT));
        var contenders = race(() -> leases.claim(), () -> leases.claim());
        assertThat(contenders).filteredOn(lease -> lease != null).hasSize(1);
        Lease first = contenders.stream().filter(lease -> lease != null).findFirst().orElseThrow();
        expire(first);
        Lease second = leases.claim();
        assertThat(second.runId()).isEqualTo(first.runId());
        assertThat(second.token()).isGreaterThan(first.token());
        assertThat(leases.renew(first)).isFalse();
        assertThat(leases.freeze(first, snapshot)).isFalse();
        assertThat(leases.renew(second)).isTrue();
        assertThat(leases.freeze(second, snapshot)).isTrue();
        assertThat(leases.freeze(second, snapshot)).isFalse();
        assertThatThrownBy(() -> leases.reserve(first, 1, 100)).isInstanceOf(AiException.class);
        leases.reserve(second, 1, 100);
        leases.settle(second, 1, 20L, 30L, OUTPUT_LIMIT);
        assertThat(leases.publish(first, "{}")).isFalse();
        assertThat(leases.publish(second, "{}")).isTrue();
        assertThat(leases.publish(second, "{}")).isFalse();
        assertThat(jobs.get(PROJECT, report).status()).isEqualTo("READY");
        assertThat(jobs.get(PROJECT, report).snapshotJson()).isEqualTo(snapshot);
        var history = jobs.list(PROJECT, 1, 1).get(0);
        assertThat(history.asOf()).isEqualTo(json.readTree(snapshot).get("asOf").asText());
        assertThat(history.snapshotJson()).isNull();
        assertThat(history.contentJson()).isNull();
        assertThat(retry(report, key())).isFalse();
    }

    @Test
    void dispatchWithoutResultIsNeverReplayedEvenWhenTheOriginalOwnerReturns() throws Exception {
        long id = create().id();
        var lease = freeze();
        long before = day();
        leases.reserve(lease, 1, 200);
        expire(lease);
        assertThat(leases.claim()).isNull();
        assertThat(leases.publish(lease, "{}")).isFalse();
        assertThat(leases.renew(lease)).isFalse();
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("AI_USAGE_UNKNOWN");
        assertThat(jobs.get(PROJECT, id).retryable()).isFalse();
        assertThat(retry(id, key())).isFalse();
        assertThat(callStatus(lease)).isEqualTo("UNKNOWN");
        assertThat(day()).isEqualTo(before + 200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_QUOTA_EXCEEDED", "AI_UNAVAILABLE", "AI_TIMEOUT"})
    void closingAnExternalErrorPreservesReservationsAndDisallowsRetry(String reason) throws Exception {
        long id = create().id();
        var lease = freeze();
        long before = day();
        leases.reserve(lease, 1, 100);
        assertThat(leases.fail(lease, reason)).isTrue();
        assertThat(callStatus(lease)).isEqualTo("UNKNOWN");
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("AI_USAGE_UNKNOWN");
        assertThat(jobs.get(PROJECT, id).retryable()).isFalse();
        assertThat(day()).isEqualTo(before + 100);
        assertThat(runError(lease)).isEqualTo(reason);
    }

    @ParameterizedTest
    @CsvSource({"70,31", "10,41", "61,1", "9223372036854775807,1"})
    void impossibleUsageKeepsTheCeilingAndCannotTriggerARepair(long input, long output) throws Exception {
        long id = create().id();
        var lease = freeze();
        long before = day();
        settings.setReportDailyTokens(before + 100);
        leases.reserve(lease, 1, 100);
        leases.settle(lease, 1, input, output, OUTPUT_LIMIT);
        assertThat(leases.fail(lease, "AI_UNAVAILABLE")).isTrue();
        assertThat(callStatus(lease)).isEqualTo("UNKNOWN");
        assertThat(day()).isEqualTo(before + 100);
        assertThat(runError(lease)).isEqualTo("AI_UNAVAILABLE");
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("AI_USAGE_UNKNOWN");
        assertThat(jobs.get(PROJECT, id).retryable()).isFalse();
        assertThat(db.queryForObject("SELECT input_tokens+output_tokens FROM ai_generation_run WHERE id=?",
                Long.class, lease.runId())).isZero();
    }

    @Test
    void missingUsagePermitsAValidResultButBlocksRepairAndRetryAfterInvalidOutput() throws Exception {
        long id = create().id();
        var lease = freeze();
        long before = day();
        leases.reserve(lease, 1, 100);
        leases.settle(lease, 1, null, null, OUTPUT_LIMIT);
        Throwable repair = catchThrowable(() -> leases.reserve(lease, 2, 100));
        assertThat(leases.fail(lease, "AI_OUTPUT_INVALID")).isTrue();
        assertThat(repair).isInstanceOf(AiException.class);
        assertThat(day()).isEqualTo(before + 100);
        assertThat(runError(lease)).isEqualTo("AI_OUTPUT_INVALID");
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("AI_USAGE_UNKNOWN");
        assertThat(retry(id, key())).isFalse();

        long valid = create().id();
        var other = freeze();
        leases.reserve(other, 1, 100);
        leases.settle(other, 1, null, null, OUTPUT_LIMIT);
        assertThat(leases.publish(other, "{}")).isTrue();
        assertThat(jobs.get(PROJECT, valid).status()).isEqualTo("READY");
        assertThat(callStatus(other)).isEqualTo("UNKNOWN");
        assertThat(day()).isEqualTo(before + 200);
    }

    @Test
    void invalidThresholdsCanBeCorrectedAndRetriedWithoutLosingTheReason() {
        long id = create().id();
        var lease = leases.claim();
        assertThat(leases.fail(lease, "REPORT_THRESHOLDS_INVALID")).isTrue();
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("REPORT_THRESHOLDS_INVALID");
        assertThat(runError(lease)).isEqualTo("REPORT_THRESHOLDS_INVALID");
        assertThat(retry(id, key())).isTrue();
        assertThat(leases.fail(leases.claim(), "AI_UNAVAILABLE")).isTrue();
    }

    @Test
    void waitingOnDailyBucketPastLeaseExpiryRollsBackMinuteAndDispatch() throws Exception {
        create();
        var lease = freeze();
        leases.reserve(lease, 1, 100);
        leases.settle(lease, 1, 10L, 5L, OUTPUT_LIMIT);
        long before = day(), requests = minute();
        var pool = Executors.newSingleThreadExecutor();
        var tx = new TransactionTemplate(transactions);
        try {
            db.update("""
                    UPDATE ai_generation_run SET lease_until=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR+INTERVAL 2 SECOND
                    WHERE id=?
                    """, lease.runId());
            Future<?> waiting = tx.execute(status -> {
                db.queryForObject("""
                        SELECT amount FROM ai_budget_bucket WHERE period_type='DAY' AND feature='REPORT'
                        AND requester_id=0 AND period_start='2030-03-31 00:00:00' FOR UPDATE
                        """, Long.class);
                var reservation = pool.submit(() -> leases.reserve(lease, 2, 100));
                // A second connection can skip the existing minute row only after reserve has locked it.
                await().atMost(2, TimeUnit.SECONDS).until(() -> tx.execute(probe -> db.queryForList("""
                        SELECT amount FROM ai_budget_bucket WHERE period_type='MINUTE' AND feature='REPORT'
                        AND requester_id=? AND period_start='2030-03-31 23:59:00' FOR UPDATE SKIP LOCKED
                        """, Long.class, ADMIN).isEmpty()));
                await().atMost(4, TimeUnit.SECONDS).until(() -> db.queryForObject("""
                        SELECT lease_until<=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR FROM ai_generation_run WHERE id=?
                        """, Boolean.class, lease.runId()));
                assertThat(reservation.isDone()).isFalse();
                return reservation;
            });
            assertThatThrownBy(() -> waiting.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(AiException.class);
        } finally {
            pool.shutdownNow();
        }
        assertThat(day()).isEqualTo(before);
        assertThat(minute()).isEqualTo(requests);
        assertThat(callStatus(lease)).isEqualTo("SETTLED");
        assertThat(db.queryForObject("SELECT attempts FROM ai_generation_run WHERE id=?", Integer.class,
                lease.runId())).isEqualTo(1);
        assertThat(leases.claim()).isNull();
        assertThat(runError(lease)).isEqualTo("AI_LEASE_EXPIRED");
    }

    @Test
    void conservativeChargeOrExactSettlementUsesTheOriginalDayAndMinute() throws Exception {
        create();
        var lease = freeze();
        long before = day(), minute = minute();
        leases.reserve(lease, 1, 100);
        assertThat(minute()).isEqualTo(minute + 1);
        NOW.set(BEFORE_MIDNIGHT.plusSeconds(10));
        leases.settle(lease, 1, 20L, 15L, OUTPUT_LIMIT);
        leases.settle(lease, 1, 1L, 1L, OUTPUT_LIMIT);
        assertThat(day()).isEqualTo(before + 35);
        NOW.set(BEFORE_MIDNIGHT);
        leases.reserve(lease, 2, 100);
        NOW.set(BEFORE_MIDNIGHT.plusSeconds(10));
        leases.cancelUnsent(lease, 2);
        leases.cancelUnsent(lease, 2);
        assertThat(day()).isEqualTo(before + 35);
        assertThat(minute()).isEqualTo(minute + 1);
        assertThat(leases.fail(lease, "AI_UNAVAILABLE")).isTrue();
    }

    @Test
    void queueAndQuotaRejectionsLeaveNoPartialTaskOrMinuteDebit() throws Exception {
        settings.setReportQueueLimit(1);
        long count = jobs.count(PROJECT);
        var attempts = race(this::tryCreate, this::tryCreate);
        assertThat(attempts).containsExactlyInAnyOrder(true, false);
        assertThat(jobs.count(PROJECT)).isEqualTo(count + 1);
        var lease = freeze();
        long before = day(), minute = minute();
        settings.setReportDailyTokens(before + 99);
        assertThatThrownBy(() -> leases.reserve(lease, 1, 100)).isInstanceOfSatisfying(
                AiException.class, ex -> assertThat(ex.getStatus()).isEqualTo(429));
        assertThat(day()).isEqualTo(before);
        assertThat(minute()).isEqualTo(minute);
        assertThat(leases.fail(lease, "AI_QUOTA_EXCEEDED")).isTrue();
    }

    @Test
    void roleRevocationBeforeExecutionAndSwitchOffBeforePublicationCancelBothRecords() throws Exception {
        long id = create().id();
        db.update("UPDATE sys_user SET role='normal' WHERE id=?", ADMIN);
        worker.runNext();
        assertThat(jobs.get(PROJECT, id).status()).isEqualTo("FAILED");
        assertThat(jobs.get(PROJECT, id).snapshotJson()).isNull();
        assertThat(db.queryForObject("SELECT status FROM ai_generation_run WHERE report_id=?", String.class, id))
                .isEqualTo("CANCELLED");
        db.update("UPDATE sys_user SET role='admin' WHERE id=?", ADMIN);
        long second = create().id();
        var lease = freeze();
        leases.reserve(lease, 1, 100);
        leases.settle(lease, 1, 1L, 1L, OUTPUT_LIMIT);
        settings.setReportEnabled(false);
        assertThat(leases.publish(lease, "{}")).isFalse();
        settings.setReportEnabled(true);
        assertThat(jobs.get(PROJECT, second).status()).isEqualTo("FAILED");
        assertThat(jobs.get(PROJECT, second).contentJson()).isNull();
    }

    @Test
    void repeatedlyAbandonedTasksReachATerminalState() {
        long id = create().id();
        for (int i = 0; i < 3; i++) expire(leases.claim());
        assertThat(leases.claim()).isNull();
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("AI_LEASE_EXPIRED");
        assertThat(jobs.get(PROJECT, id).retryable()).isTrue();
    }

    @Test
    void softDeletedProjectIsInvisibleAndCannotPublishOrLoseItsAuditHistory() throws Exception {
        long id = create().id();
        var lease = freeze();
        leases.reserve(lease, 1, 100);
        leases.settle(lease, 1, 1L, 1L, OUTPUT_LIMIT);
        db.update("UPDATE project SET is_deleted=1 WHERE id=?", PROJECT);
        assertThat(leases.publish(lease, "{}")).isFalse();
        assertThatThrownBy(() -> jobs.get(PROJECT, id)).isInstanceOfSatisfying(
                BusinessException.class, ex -> assertThat(ex.getCode()).isEqualTo(404));
        assertThatThrownBy(() -> db.update("DELETE FROM project WHERE id=?", PROJECT))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(db.queryForObject("SELECT status FROM ai_statistics_report WHERE id=?", String.class, id))
                .isEqualTo("FAILED");
    }

    @Test
    void queueTimeoutClosesTheTaskAndReleasesItsSlot() {
        settings.setReportQueueLimit(1);
        long id = create().id();
        leases.reapAbandoned();
        assertThat(jobs.get(PROJECT, id).status()).isEqualTo("GENERATING");
        db.update("""
                UPDATE ai_generation_run SET started_at=UTC_TIMESTAMP()-INTERVAL 1 DAY,
                    lease_until=UTC_TIMESTAMP()-INTERVAL 1 DAY WHERE report_id=?
                """, id);
        leases.reapAbandoned();
        assertThat(jobs.get(PROJECT, id).errorCode()).isEqualTo("AI_QUEUE_TIMEOUT");
        assertThat(create().id()).isNotEqualTo(id);
        assertThat(leases.fail(leases.claim(), "AI_UNAVAILABLE")).isTrue();
    }

    @Test
    void failingTheReportInsertRollsBackRunAndQueueSlot() {
        long runs = db.queryForObject("SELECT COUNT(*) FROM ai_generation_run WHERE feature='REPORT'", Long.class);
        long reports = jobs.count(PROJECT);
        db.execute("""
                CREATE TRIGGER reject_report BEFORE INSERT ON ai_statistics_report
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='synthetic rollback'
                """);
        try {
            assertThatThrownBy(this::create).isInstanceOf(DataAccessException.class);
        } finally {
            db.execute("DROP TRIGGER reject_report");
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ai_generation_run WHERE feature='REPORT'", Long.class))
                .isEqualTo(runs);
        assertThat(jobs.count(PROJECT)).isEqualTo(reports);
        settings.setReportQueueLimit(1);
        assertThat(create().status()).isEqualTo("GENERATING");
        assertThat(leases.fail(leases.claim(), "AI_UNAVAILABLE")).isTrue();
    }

    private static String key() { return UUID.randomUUID().toString(); }
    private ReportRow create() { return jobs.create(ADMIN, PROJECT, key()); }

    private boolean tryCreate() {
        try {
            create();
            return true;
        } catch (AiException ex) {
            assertThat(ex.getStatus()).isEqualTo(503);
            return false;
        }
    }

    private boolean retry(long id, String key) {
        try {
            jobs.retry(ADMIN, PROJECT, id, key);
            return true;
        } catch (BusinessException ex) {
            assertThat(ex.getCode()).isEqualTo(409);
            assertThat(ex.getRetryable()).isFalse();
            return false;
        }
    }

    private Lease freeze() throws Exception {
        var lease = leases.claim();
        assertThat(leases.freeze(lease, json.writeValueAsString(snapshots.capture(PROJECT)))).isTrue();
        return lease;
    }

    private void expire(Lease lease) {
        assertThat(db.update("UPDATE ai_generation_run SET lease_until=UTC_TIMESTAMP()-INTERVAL 1 DAY WHERE id=?",
                lease.runId())).isEqualTo(1);
    }

    private String runError(Lease lease) {
        return db.queryForObject("SELECT error_code FROM ai_generation_run WHERE id=?", String.class, lease.runId());
    }

    private String callStatus(Lease lease) {
        return db.queryForObject("SELECT status FROM ai_generation_call WHERE run_id=?", String.class, lease.runId());
    }

    private long day() {
        return db.queryForObject("""
                SELECT COALESCE(SUM(amount),0) FROM ai_budget_bucket WHERE period_type='DAY'
                AND feature='REPORT' AND requester_id=0 AND period_start='2030-03-31 00:00:00'
                """, Long.class);
    }

    private long minute() {
        return db.queryForObject("""
                SELECT COALESCE(SUM(amount),0) FROM ai_budget_bucket WHERE period_type='MINUTE'
                AND feature='REPORT' AND requester_id=? AND period_start='2030-03-31 23:59:00'
                """, Long.class, ADMIN);
    }

    private static <T> List<T> race(Callable<T> a, Callable<T> b) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var left = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return a.call(); });
            var right = pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return b.call(); });
            return java.util.Arrays.asList(left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
