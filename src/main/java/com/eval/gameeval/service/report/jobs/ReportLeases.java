package com.eval.gameeval.service.report.jobs;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

/** All worker transitions are short, independent transactions. Never hold one during generation. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
        rollbackFor = Exception.class)
public class ReportLeases {
    private static final int MAX_CLAIMS = 3;
    private static final Set<String> RETRYABLE = Set.of("AI_OUTPUT_INVALID", "AI_OUTPUT_TRUNCATED", "AI_UNAVAILABLE", "AI_TIMEOUT",
            "AI_QUOTA_EXCEEDED", "FLAGS_NOT_READY", "NO_VALID_SAMPLES", "AI_LEASE_EXPIRED", "AI_QUEUE_TIMEOUT",
            "REPORT_THRESHOLDS_INVALID");
    private final JdbcTemplate db;
    private final ReportJobs jobs;
    private final ReportMeter meter;
    private final AiProperties settings;

    public record Lease(long runId, long reportId, long projectId, long user, int token, String owner,
                        LocalDateTime deadline, String snapshotJson) {}

    private record Candidate(long run, long report, long user, int token, int calls, boolean tooOld,
                             LocalDateTime now, String model, String provider, String prompt, String schema) {}

    private Candidate next(String status, int graceMinutes) {
        return db.query("""
                SELECT id,report_id,requester_id,lease_token,attempts,model,provider,prompt_version,schema_version,
                       UTC_TIMESTAMP(6)+INTERVAL 8 HOUR AS db_now,
                       started_at <= UTC_TIMESTAMP(6)+INTERVAL 8 HOUR-INTERVAL 15 MINUTE AS too_old
                FROM ai_generation_run WHERE feature='REPORT' AND status=?
                  AND lease_until<=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR-INTERVAL ? MINUTE
                ORDER BY lease_until,id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (rs, i) -> new Candidate(rs.getLong("id"), rs.getLong("report_id"),
                rs.getLong("requester_id"), rs.getInt("lease_token"), rs.getInt("attempts"),
                rs.getBoolean("too_old"), rs.getObject("db_now", LocalDateTime.class),
                rs.getString("model"), rs.getString("provider"), rs.getString("prompt_version"),
                rs.getString("schema_version")), status, graceMinutes).stream().findFirst().orElse(null);
    }

    public Lease claim() {
        return take(false);
    }

    /** A stopped or saturated worker pool must not leave the queue permanently full. */
    public void reapAbandoned() {
        take(true);
    }

    private Lease take(boolean cleanupOnly) {
        int graceMinutes = cleanupOnly ? 15 : 0;
        Candidate expired = next("RUNNING", graceMinutes);
        Candidate task = expired == null ? next("QUEUED", graceMinutes) : expired;
        if (task == null) return null;
        if (expired == null && db.update("""
                UPDATE ai_budget_bucket SET amount=amount-1
                WHERE period_type='QUEUE' AND period_start='1970-01-01' AND requester_id=0 AND feature='REPORT'
                AND amount>0
                """) != 1) throw new IllegalStateException("Missing report queue slot");

        // Use the database clock across all instances. Cap each owner's extensions even on a stalled worker.
        int seconds = Math.max(1, Math.min(settings.getReportLeaseSeconds(), 600));
        String owner = UUID.randomUUID().toString();
        if (db.update("""
                UPDATE ai_generation_run SET status='RUNNING',lease_owner=?,lease_token=lease_token+1,
                       lease_until=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR+INTERVAL ? SECOND
                WHERE id=? AND status=? AND lease_token=? AND lease_until<=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, owner, seconds, task.run(), expired == null ? "QUEUED" : "RUNNING", task.token()) != 1)
            throw new IllegalStateException("Report claim conflict");
        var lease = db.queryForObject("""
                SELECT project_id,snapshot_json FROM ai_statistics_report
                WHERE id=? AND current_run_id=? AND status='GENERATING' FOR UPDATE
                """, (rs, i) -> new Lease(task.run(), task.report(), rs.getLong("project_id"), task.user(),
                task.token() + 1, owner, task.now().plusSeconds(3L * seconds), rs.getString("snapshot_json")),
                task.report(), task.run());

        if (expired != null && (cleanupOnly || task.calls() != 0 || task.token() >= MAX_CLAIMS)) {
            // A RESERVED row could already be billable. Never redispatch a lost response.
            close(lease, null, "AI_LEASE_EXPIRED", false);
        } else if (expired == null && (cleanupOnly || task.tooOld())) {
            close(lease, null, "AI_QUEUE_TIMEOUT", false);
        } else if (!authorized(lease) || !task.model().equals(settings.getModel())
                || !task.provider().equals(settings.getProvider()) || !ReportJobs.PROMPT.equals(task.prompt())
                || !ReportJobs.SCHEMA.equals(task.schema())) {
            close(lease, null, "AI_ACCESS_REVOKED", true);
        } else {
            return lease;
        }
        return null;
    }

    // The ownership lock and every mutation share a transaction. Check the clock again
    // at the final write so that waiting on another lock cannot extend an expired lease.
    private boolean lock(Lease lease) {
        return !db.queryForList("""
                SELECT r.id FROM ai_generation_run r JOIN ai_statistics_report p
                   ON p.id=r.report_id AND p.current_run_id=r.id
                WHERE r.id=? AND r.lease_owner=? AND r.lease_token=? AND r.status='RUNNING'
                  AND r.lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                  AND p.id=? AND p.project_id=? AND r.requester_id=? AND p.status='GENERATING'
                FOR UPDATE
                """, Long.class, lease.runId(), lease.owner(), lease.token(), lease.reportId(),
                lease.projectId(), lease.user()).isEmpty();
    }

    private boolean authorized(Lease lease) {
        return settings.reportAvailable() && jobs.allowed(lease.user()) && jobs.active(lease.projectId());
    }

    private boolean extend(Lease lease) {
        return db.update("""
                UPDATE ai_generation_run SET lease_until=LEAST(?,UTC_TIMESTAMP(6)+INTERVAL 8 HOUR+INTERVAL ? SECOND)
                WHERE id=? AND lease_owner=? AND lease_token=? AND status='RUNNING'
                  AND lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, lease.deadline(), settings.getReportLeaseSeconds(), lease.runId(), lease.owner(), lease.token()) == 1;
    }

    public boolean renew(Lease lease) {
        return lock(lease) && authorized(lease) && extend(lease);
    }

    public boolean freeze(Lease lease, String snapshot) {
        if (!lock(lease) || !authorized(lease)) return false;
        return db.update("""
                UPDATE ai_statistics_report p JOIN ai_generation_run r ON r.id=p.current_run_id
                SET p.snapshot_json=?
                WHERE p.id=? AND p.status='GENERATING' AND p.snapshot_json IS NULL AND r.id=?
                  AND r.lease_owner=? AND r.lease_token=? AND r.status='RUNNING'
                  AND r.lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, snapshot, lease.reportId(), lease.runId(), lease.owner(), lease.token()) == 1;
    }

    public void reserve(Lease lease, int attempt, long ceiling) {
        if (!lock(lease) || !authorized(lease)) throw AiException.unavailable();
        meter.reserve(lease, attempt, ceiling);
        if (!settings.reportAvailable() || !extend(lease)) throw AiException.unavailable();
    }

    public void settle(Lease lease, int attempt, Long input, Long output, int outputLimit) {
        if (!lock(lease)) throw AiException.unavailable();
        meter.settle(lease, attempt, input, output, false, outputLimit);
        if (!lock(lease)) throw AiException.unavailable();
    }

    public void cancelUnsent(Lease lease, int attempt) {
        if (!lock(lease)) return;
        meter.settle(lease, attempt, null, null, true, 0);
        if (!lock(lease)) throw AiException.unavailable();
    }

    public boolean publish(Lease lease, String content) {
        if (!lock(lease)) return false;
        if (!authorized(lease)) {
            close(lease, null, "AI_ACCESS_REVOKED", true);
            return false;
        }
        if (content == null || !db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ai_generation_call c JOIN ai_generation_run r ON c.run_id=r.id
                WHERE r.id=? AND c.attempt=r.attempts AND c.status IN ('SETTLED','UNKNOWN'))
                """, Boolean.class, lease.runId())) throw AiException.unavailable();
        return close(lease, content, null, false);
    }

    public boolean fail(Lease lease, String errorCode) {
        if (!lock(lease)) return false;
        boolean revoked = !authorized(lease);
        String error = revoked ? "AI_ACCESS_REVOKED"
                : RETRYABLE.contains(errorCode) ? errorCode : "AI_UNAVAILABLE";
        return close(lease, null, error, revoked);
    }

    private boolean close(Lease lease, String content, String error, boolean cancelled) {
        // A valid result can lack usage data. On failure, keep the actual reason on the
        // run for operations, but prevent another dispatch until uncertain billing is resolved.
        boolean success = error == null;
        boolean unresolved = !success && db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ai_generation_call WHERE run_id=? AND status IN ('RESERVED','UNKNOWN'))
                """, Boolean.class, lease.runId());
        String reportError = unresolved ? "AI_USAGE_UNKNOWN" : error;
        String status = success ? "SUCCEEDED" : cancelled ? "CANCELLED" : "FAILED";
        if (db.update("""
                UPDATE ai_generation_run SET status=?,error_code=?,ended_at=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR,
                       lease_owner=NULL,lease_until=NULL
                WHERE id=? AND lease_owner=? AND lease_token=? AND status='RUNNING'
                  AND lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, status, error, lease.runId(), lease.owner(), lease.token()) != 1) return false;
        if (unresolved) db.update("""
                UPDATE ai_generation_call SET status='UNKNOWN',ended_at=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                WHERE run_id=? AND status='RESERVED'
                """, lease.runId());
        if (db.update("""
                UPDATE ai_statistics_report SET status=?,content_json=?,error_code=?,retryable=?
                WHERE id=? AND current_run_id=? AND status='GENERATING'
                """, success ? "READY" : "FAILED", success ? content : null, reportError,
                !success && RETRYABLE.contains(reportError), lease.reportId(), lease.runId()) != 1)
            throw new IllegalStateException("Report version conflict");
        return true;
    }
}
