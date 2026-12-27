package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

/** 所有 worker 状态迁移都是独立短事务；模型调用期间不持有事务或数据库锁。 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
        rollbackFor = Exception.class)
public class SubmissionGradeLeases {
    private static final int MAX_CLAIMS = 3;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> KNOWN = Set.of(
            "AI_OUTPUT_INVALID", "AI_OUTPUT_TRUNCATED", "AI_UNAVAILABLE", "AI_TIMEOUT", "AI_QUOTA_EXCEEDED",
            "AI_LEASE_EXPIRED", "AI_QUEUE_TIMEOUT", "AI_QUEUE_FULL", "AI_ACCESS_REVOKED",
            "AI_SOURCE_UNAVAILABLE", "AI_SOURCE_UNVERIFIED", "AI_SOURCE_EMPTY",
            "AI_SOURCE_UNSUPPORTED", "AI_SOURCE_LIMIT", "AI_RUBRIC_UNAVAILABLE",
            "AI_USAGE_UNKNOWN");
    private static final Set<String> RETRYABLE = Set.of(
            "AI_OUTPUT_INVALID", "AI_OUTPUT_TRUNCATED", "AI_UNAVAILABLE", "AI_TIMEOUT", "AI_QUOTA_EXCEEDED",
            "AI_LEASE_EXPIRED", "AI_QUEUE_TIMEOUT", "AI_QUEUE_FULL",
            "AI_SOURCE_UNAVAILABLE", "AI_SOURCE_UNVERIFIED", "AI_SOURCE_EMPTY",
            "AI_SOURCE_UNSUPPORTED", "AI_RUBRIC_UNAVAILABLE");

    private final JdbcTemplate db;
    private final SubmissionGradeJobs jobs;
    private final SubmissionGradeMeter meter;
    private final SubmissionGradeResultWriter results;
    private final AiProperties settings;
    private final InstantSource time;

    public record Lease(long runId, long submissionId, long projectId, long user, int token, String owner,
                        LocalDateTime deadline, String inputHash) {}

    private record Candidate(long run, long user, int token, int calls, boolean tooOld, LocalDateTime now,
                             String model, String provider, String prompt, String schema) {}

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(time.instant(), ZONE).truncatedTo(ChronoUnit.MICROS);
    }

    private Candidate next(String status, int graceMinutes) {
        // 只锁任务行；随后独立锁评分行，避免把提交记录锁卷入 worker 与登记事务的锁序。
        return db.query("""
                SELECT r.id AS run_id,r.requester_id,r.lease_token,r.attempts,r.model,r.provider,
                       r.prompt_version,r.schema_version,
                       (SELECT COUNT(*) FROM ai_generation_call c WHERE c.run_id=r.id) AS calls,
                       UTC_TIMESTAMP(6)+INTERVAL 8 HOUR AS db_now,
                       r.started_at<=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR-INTERVAL 15 MINUTE AS too_old
                FROM ai_generation_run r
                WHERE r.feature='SUBMISSION' AND r.status=?
                  AND r.lease_until<=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR-INTERVAL ? MINUTE
                  AND EXISTS (SELECT 1 FROM ai_submission_grade g WHERE g.current_run_id=r.id)
                ORDER BY r.lease_until,r.id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (rs, i) -> new Candidate(rs.getLong("run_id"), rs.getLong("requester_id"),
                rs.getInt("lease_token"), rs.getInt("calls"), rs.getBoolean("too_old"),
                rs.getObject("db_now", LocalDateTime.class), rs.getString("model"),
                rs.getString("provider"), rs.getString("prompt_version"), rs.getString("schema_version")),
                status, graceMinutes).stream().findFirst().orElse(null);
    }

    public Lease claim() {
        return take(false);
    }

    /** 停止或饱和的 worker 不能让队列永久占满。 */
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
                WHERE period_type='QUEUE' AND period_start='1970-01-01' AND requester_id=0
                  AND feature='SUBMISSION' AND amount>0
                """) != 1) {
            throw new IllegalStateException("Missing submission queue slot");
        }

        int seconds = Math.max(1, Math.min(settings.getSubmissionLeaseSeconds(), 600));
        String owner = UUID.randomUUID().toString();
        if (db.update("""
                UPDATE ai_generation_run SET status='RUNNING',lease_owner=?,lease_token=lease_token+1,
                       lease_until=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR+INTERVAL ? SECOND
                WHERE id=? AND status=? AND lease_token=? AND lease_until<=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, owner, seconds, task.run(), expired == null ? "QUEUED" : "RUNNING", task.token()) != 1) {
            throw new IllegalStateException("Submission claim conflict");
        }
        CurrentGrade grade = db.query("""
                SELECT submission_id,status,input_hash FROM ai_submission_grade
                WHERE current_run_id=? FOR UPDATE
                """, (rs, i) -> new CurrentGrade(rs.getLong("submission_id"),
                rs.getString("status"), rs.getString("input_hash")), task.run())
                .stream().findFirst().orElse(null);
        Long projectId = grade == null ? null : db.query("""
                SELECT project_id FROM submission_record WHERE id=?
                """, rs -> rs.next() ? rs.getLong(1) : null, grade.submissionId());
        if (grade == null || projectId == null) {
            // 覆盖提交已把当前任务切换走，旧排队运行不能继续占用槽位。
            db.update("""
                    UPDATE ai_generation_run SET status='CANCELLED',ended_at=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR,
                           lease_owner=NULL,lease_until=NULL WHERE id=? AND lease_owner=? AND lease_token=?
                    """, task.run(), owner, task.token() + 1);
            if (expired == null) {
                db.update("""
                        UPDATE ai_budget_bucket SET amount=amount-1
                        WHERE period_type='QUEUE' AND period_start='1970-01-01' AND requester_id=0
                          AND feature='SUBMISSION' AND amount>0
                        """);
            }
            return null;
        }
        db.update("""
                UPDATE ai_submission_grade SET status='GENERATING',updated_at=?
                WHERE submission_id=? AND current_run_id=? AND status IN ('QUEUED','GENERATING')
                """, now(), grade.submissionId(), task.run());

        Lease lease = new Lease(task.run(), grade.submissionId(), projectId, task.user(), task.token() + 1,
                owner, task.now().plusSeconds(3L * seconds), grade.inputHash());
        if (expired != null && (cleanupOnly || task.calls() != 0 || task.token() >= MAX_CLAIMS)) {
            // RESERVED 可能已产生可计费调用，不能重发丢失响应的请求。
            close(lease, null, "AI_LEASE_EXPIRED");
        } else if (expired == null && (cleanupOnly || task.tooOld())) {
            close(lease, null, "AI_QUEUE_TIMEOUT");
        } else if (!authorized(lease) || !task.model().equals(settings.getModel())
                || !task.provider().equals(settings.getProvider())
                || !SubmissionGradeJobs.PROMPT.equals(task.prompt())
                || !SubmissionGradeJobs.SCHEMA.equals(task.schema())) {
            close(lease, null, "AI_ACCESS_REVOKED");
        } else {
            return lease;
        }
        return null;
    }

    private record CurrentGrade(long submissionId, String status, String inputHash) {}

    private boolean lock(Lease lease) {
        return !db.queryForList("""
                SELECT r.id FROM ai_generation_run r JOIN ai_submission_grade g ON g.current_run_id=r.id
                WHERE r.id=? AND r.lease_owner=? AND r.lease_token=? AND r.status='RUNNING'
                  AND r.lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                  AND g.submission_id=? AND g.status='GENERATING' AND g.input_hash=?
                FOR UPDATE
                """, Long.class, lease.runId(), lease.owner(), lease.token(), lease.submissionId(),
                lease.inputHash()).isEmpty();
    }

    private boolean authorized(Lease lease) {
        return settings.submissionAvailable() && jobs.submissionActive(lease.submissionId(), lease.inputHash());
    }

    private boolean extend(Lease lease) {
        return db.update("""
                UPDATE ai_generation_run SET lease_until=LEAST(?,UTC_TIMESTAMP(6)+INTERVAL 8 HOUR+INTERVAL ? SECOND)
                WHERE id=? AND lease_owner=? AND lease_token=? AND status='RUNNING'
                  AND lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, lease.deadline(), settings.getSubmissionLeaseSeconds(), lease.runId(),
                lease.owner(), lease.token()) == 1;
    }

    public boolean renew(Lease lease) {
        return lock(lease) && authorized(lease) && extend(lease);
    }

    public void reserve(Lease lease, int attempt, long ceiling) {
        if (!lock(lease) || !authorized(lease)) throw AiException.unavailable();
        meter.reserve(lease, attempt, ceiling);
        if (!settings.submissionAvailable() || !extend(lease)) throw AiException.unavailable();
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

    public boolean publish(Lease lease, String resultJson) {
        if (!lock(lease)) return false;
        if (!authorized(lease)) {
            close(lease, null, "AI_ACCESS_REVOKED");
            return false;
        }
        if (resultJson == null || !db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ai_generation_call c JOIN ai_generation_run r ON c.run_id=r.id
                WHERE r.id=? AND c.attempt=r.attempts AND c.status IN ('SETTLED','UNKNOWN'))
                """, Boolean.class, lease.runId())) {
            throw AiException.unavailable();
        }
        return close(lease, resultJson, null);
    }

    public boolean fail(Lease lease, String errorCode) {
        if (!lock(lease)) return false;
        boolean revoked = !authorized(lease);
        String error = revoked ? "AI_ACCESS_REVOKED"
                : KNOWN.contains(errorCode) ? errorCode : "AI_UNAVAILABLE";
        return close(lease, null, error);
    }

    private boolean close(Lease lease, String content, String error) {
        boolean success = error == null;
        boolean unresolved = !success && db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM ai_generation_call WHERE run_id=? AND status IN ('RESERVED','UNKNOWN'))
                """, Boolean.class, lease.runId());
        String storedError = unresolved ? "AI_USAGE_UNKNOWN" : error;
        String status = success ? "SUCCEEDED" : "FAILED";
        if (db.update("""
                UPDATE ai_generation_run SET status=?,error_code=?,ended_at=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR,
                       lease_owner=NULL,lease_until=NULL
                WHERE id=? AND lease_owner=? AND lease_token=? AND status='RUNNING'
                  AND lease_until>UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                """, status, error, lease.runId(), lease.owner(), lease.token()) != 1) {
            return false;
        }
        if (unresolved) {
            db.update("""
                    UPDATE ai_generation_call SET status='UNKNOWN',ended_at=UTC_TIMESTAMP(6)+INTERVAL 8 HOUR
                    WHERE run_id=? AND status='RESERVED'
                    """, lease.runId());
        }
        if (db.update("""
                UPDATE ai_submission_grade SET status=?,result_json=?,error_code=?,retryable=?,updated_at=?
                WHERE submission_id=? AND current_run_id=? AND status='GENERATING'
                """, success ? "READY" : "FAILED", success ? content : null, storedError,
                !success && RETRYABLE.contains(storedError) ? 1 : 0, now(), lease.submissionId(), lease.runId()) != 1) {
            throw new IllegalStateException("Submission grade version conflict");
        }
        if (success) {
            results.write(lease.submissionId(), content);
        }
        return true;
    }
}
