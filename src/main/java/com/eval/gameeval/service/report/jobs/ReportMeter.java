package com.eval.gameeval.service.report.jobs;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.service.report.jobs.ReportLeases.Lease;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/** Called with the current report and run locked. The original call anchors both budget windows. */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class ReportMeter {
    private final JdbcTemplate db;
    private final AiProperties settings;
    private final InstantSource time;

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(time.instant(), ReportJobs.ZONE).truncatedTo(ChronoUnit.MICROS);
    }

    void reserve(Lease lease, int attempt, long ceiling) {
        if (ceiling <= 0 || attempt < 1 || attempt > 2 || db.update("""
                UPDATE ai_generation_run r JOIN ai_statistics_report p ON p.current_run_id=r.id
                SET r.attempts=?
                WHERE r.id=? AND r.attempts=? AND p.snapshot_json IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM ai_generation_call WHERE run_id=r.id AND status<>'SETTLED')
                """, attempt, lease.runId(), attempt - 1) != 1) throw AiException.unavailable();
        var started = now();
        debit("MINUTE", started.truncatedTo(ChronoUnit.MINUTES), lease.user(), 1, settings.getRequestsPerMinute());
        debit("DAY", started.toLocalDate().atStartOfDay(), 0, ceiling, settings.getReportDailyTokens());
        db.update("""
                INSERT INTO ai_generation_call(run_id,attempt,budget_day,reserved_tokens,status,started_at)
                VALUES (?,?,?,?,'RESERVED',?)
                """, lease.runId(), attempt, started.toLocalDate(), ceiling, started);
    }

    private void debit(String period, LocalDateTime start, long user, long amount, long limit) {
        db.update("""
                INSERT INTO ai_budget_bucket(period_type,period_start,requester_id,feature)
                VALUES (?,?,?,'REPORT') ON DUPLICATE KEY UPDATE amount=amount
                """, period, start, user);
        if (db.update("""
                UPDATE ai_budget_bucket SET amount=amount+? WHERE period_type=? AND period_start=?
                  AND requester_id=? AND feature='REPORT' AND amount<=?-?
                """, amount, period, start, user, limit, amount) != 1) throw AiException.quota();
    }

    private record Reservation(long tokens, LocalDateTime started) {}

    void settle(Lease lease, int attempt, Long input, Long output, boolean unsent) {
        var calls = db.query("""
                SELECT reserved_tokens,started_at FROM ai_generation_call
                WHERE run_id=? AND batch_no=0 AND attempt=? AND status='RESERVED' FOR UPDATE
                """, (rs, i) -> new Reservation(rs.getLong(1), rs.getObject(2, LocalDateTime.class)),
                lease.runId(), attempt);
        if (calls.isEmpty()) return;
        Reservation call = calls.get(0);
        // The reservation covers separate input and output ceilings. Check both before
        // adding untrusted counts, including values near Long.MAX_VALUE.
        int outputLimit = settings.getReportMaxOutputTokens();
        boolean known = !unsent && input != null && input > 0 && input <= call.tokens() - outputLimit
                && output != null && output > 0 && output <= outputLimit;
        db.update("""
                UPDATE ai_generation_call SET status=?,input_tokens=?,output_tokens=?,ended_at=?
                WHERE run_id=? AND batch_no=0 AND attempt=? AND status='RESERVED'
                """, unsent ? "NOT_SENT" : known ? "SETTLED" : "UNKNOWN",
                known ? input : null, known ? output : null, now(), lease.runId(), attempt);
        if (unsent) {
            adjust("MINUTE", call.started().truncatedTo(ChronoUnit.MINUTES), lease.user(), -1);
            adjust("DAY", call.started().toLocalDate().atStartOfDay(), 0, -call.tokens());
        } else if (known) {
            long delta = Math.subtractExact(Math.addExact(input, output), call.tokens());
            if (delta != 0) adjust("DAY", call.started().toLocalDate().atStartOfDay(), 0, delta);
            db.update("""
                    UPDATE ai_generation_run SET input_tokens=input_tokens+?,output_tokens=output_tokens+? WHERE id=?
                    """, input, output, lease.runId());
        }
    }

    private void adjust(String period, LocalDateTime start, long user, long delta) {
        if (db.update("""
                UPDATE ai_budget_bucket SET amount=amount+?
                WHERE period_type=? AND period_start=? AND requester_id=? AND feature='REPORT'
                """, delta, period, start, user) != 1) throw new IllegalStateException("Report budget missing");
    }
}
