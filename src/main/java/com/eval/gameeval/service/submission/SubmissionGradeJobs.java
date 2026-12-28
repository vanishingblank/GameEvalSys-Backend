package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.mapper.SubmissionRecordMapper;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.entity.Project;
import com.eval.gameeval.models.entity.SubmissionRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.InstantSource;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * AI 作业评分自动触发与任务登记。
 *
 * <p>在提交事务提交后调用。登记使用独立事务；内容版本摘要用于去重以及阻止旧任务覆盖新提交。
 * 该服务永不调用模型，也不会因为登记失败影响学生提交成功。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED,
        rollbackFor = Exception.class)
public class SubmissionGradeJobs {
    public static final String FEATURE = "SUBMISSION";
    public static final String PROMPT = "submission-v2";
    public static final String SCHEMA = "submission_score_v1";
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final JdbcTemplate db;
    private final AiProperties settings;
    private final SubmissionRecordMapper submissionRecords;
    private final ProjectMapper projects;
    private final InstantSource time;

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(time.instant(), ZONE).truncatedTo(ChronoUnit.MICROS);
    }

    public void enqueue(long studentId, long submissionId) {
        if (!settings.submissionAvailable()) {
            return;
        }
        SubmissionRecord record = submissionRecords.selectByIdForUpdate(submissionId);
        if (record == null || record.getSubmitCount() == null || record.getSubmitCount() <= 0) {
            return;
        }
        Project project = projects.selectById(record.getProjectId());
        if (project == null || !Boolean.TRUE.equals(project.getEnableAiScoring())) {
            return;
        }
        String versionHash = SubmissionGradeHash.of(record);
        String requestKey = SubmissionGradeHash.sha256("submission:" + submissionId + ":" + versionHash);
        String fingerprint = fingerprint(submissionId, versionHash);

        db.update("""
                INSERT INTO ai_budget_bucket(period_type,period_start,requester_id,feature)
                VALUES ('QUEUE','1970-01-01',0,'SUBMISSION') ON DUPLICATE KEY UPDATE amount=amount
                """);
        var prior = db.query("""
                SELECT id, input_hash FROM ai_generation_run
                WHERE requester_id=? AND feature='SUBMISSION' AND idempotency_key=?
                """, (rs, i) -> new Prior(rs.getLong("id"), rs.getString("input_hash")),
                studentId, requestKey);
        if (!prior.isEmpty()) {
            if (!fingerprint.equals(prior.get(0).inputHash())) {
                return;
            }
            // 同一提交版本已经登记过；保留已有状态，自动触发不升级失败结果。
            return;
        }

        CurrentGrade current = currentGrade(submissionId);
        if (current != null && versionHash.equals(current.inputHash())
                && !"FAILED".equals(current.status())) {
            return;
        }
        boolean sameContentAlreadyReady = current != null && versionHash.equals(current.inputHash())
                && "READY".equals(current.status());
        if (sameContentAlreadyReady) {
            return;
        }

        // 新内容会替换旧 AI 参考分；旧版本排队任务不会再运行，已经 RUNNING 的任务由租约栅栏阻止发布。
        db.update("DELETE FROM submission_score WHERE submission_id=? AND scorer_type='ai'", submissionId);
        if (current != null) {
            cancelQueued(current.currentRunId());
        }

        Long runId = acquireQueuedRun(studentId, requestKey, fingerprint);
        if (runId == null) {
            runId = insertFailedRun(studentId, requestKey, fingerprint);
            upsertGrade(submissionId, runId, "FAILED", versionHash, null,
                    "AI_QUEUE_FULL", true, now());
            log.warn("AI 作业评分队列已满: submissionId={}", submissionId);
            return;
        }
        upsertGrade(submissionId, runId, "QUEUED", versionHash, null, null, false, now());
        log.info("已登记 AI 作业评分: submissionId={}, runId={}", submissionId, runId);
    }

    private String fingerprint(long submissionId, String versionHash) {
        return SubmissionGradeHash.sha256(PROMPT + "\n" + SCHEMA + "\n" + submissionId + "\n" + versionHash);
    }

    /** 与教师权限校验及提交行锁共用事务。只替换当前失败引用，保留历次运行、计量和教师成绩。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public SubmissionGradeRow retry(SubmissionRecord record, long failedRunId) {
        long id = record.getId();
        SubmissionGradeRow failed = findForUpdate(id).orElse(null);
        String version = SubmissionGradeHash.of(record);
        if (failed == null || failed.currentRunId() != failedRunId || !failed.canRetry()
                || !version.equals(failed.inputHash())) {
            throw new BusinessException(409, "作业或评分任务已变化，或当前任务不允许重试，请刷新", false);
        }
        Project project = projects.selectById(record.getProjectId());
        if (!settings.submissionAvailable() || project == null || !Boolean.TRUE.equals(project.getEnableAiScoring())) {
            throw new BusinessException(409, "当前项目的 AI 作业评分不可用", false);
        }
        String key = SubmissionGradeHash.sha256("submission-retry:" + id + ":" + failedRunId);
        Long runId = acquireQueuedRun(record.getUserId(), key, fingerprint(id, version));
        if (runId == null) throw BusinessException.conflict("AI 评分队列已满，请稍后重试");
        LocalDateTime queuedAt = now();
        upsertGrade(id, runId, "QUEUED", version, null, null, false, queuedAt);
        return new SubmissionGradeRow(id, runId, "QUEUED", version, null, null, false, queuedAt);
    }

    private void cancelQueued(long runId) {
        int cancelled = db.update("""
                UPDATE ai_generation_run SET status='CANCELLED', ended_at=?, lease_until=NULL
                WHERE id=? AND status='QUEUED'
                """, now(), runId);
        if (cancelled == 1) {
            releaseQueueSlot();
        }
    }

    private Long acquireQueuedRun(long studentId, String requestKey, String fingerprint) {
        if (db.update("""
                UPDATE ai_budget_bucket SET amount=amount+1
                WHERE period_type='QUEUE' AND period_start='1970-01-01' AND requester_id=0
                AND feature='SUBMISSION' AND amount<?
                """, settings.getSubmissionQueueLimit()) != 1) {
            return null;
        }
        LocalDateTime now = now();
        db.update("""
                INSERT INTO ai_generation_run
                  (requester_id,feature,idempotency_key,input_hash,provider,model,prompt_version,schema_version,
                   status,started_at,lease_until)
                VALUES (?, 'SUBMISSION', ?, ?, ?, ?, ?, ?, 'QUEUED', ?, ?)
                """, studentId, requestKey, fingerprint, settings.getProvider(), settings.getModel(),
                PROMPT, SCHEMA, now, now);
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private long insertFailedRun(long studentId, String requestKey, String fingerprint) {
        LocalDateTime now = now();
        db.update("""
                INSERT INTO ai_generation_run
                  (requester_id,feature,idempotency_key,input_hash,provider,model,prompt_version,schema_version,
                   status,error_code,started_at,ended_at)
                VALUES (?, 'SUBMISSION', ?, ?, ?, ?, ?, ?, 'FAILED', 'AI_QUEUE_FULL', ?, ?)
                """, studentId, requestKey, fingerprint, settings.getProvider(), settings.getModel(),
                PROMPT, SCHEMA, now, now);
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void releaseQueueSlot() {
        db.update("""
                UPDATE ai_budget_bucket SET amount=amount-1
                WHERE period_type='QUEUE' AND period_start='1970-01-01' AND requester_id=0
                AND feature='SUBMISSION' AND amount>0
                """);
    }

    private void upsertGrade(long submissionId, long runId, String status, String versionHash,
                             String resultJson, String errorCode, boolean retryable, LocalDateTime now) {
        db.update("""
                INSERT INTO ai_submission_grade
                  (submission_id,current_run_id,status,input_hash,result_json,error_code,retryable,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE
                  current_run_id=VALUES(current_run_id), status=VALUES(status), input_hash=VALUES(input_hash),
                  result_json=VALUES(result_json), error_code=VALUES(error_code), retryable=VALUES(retryable),
                  updated_at=VALUES(updated_at)
                """, submissionId, runId, status, versionHash, resultJson, errorCode, retryable ? 1 : 0, now, now);
    }

    /** 只读取已授权的当前页摘要，详情中的逐项依据、评分标准与长说明不进入列表。 */
    public void attachSummaries(List<SubmissionRecordVO> records) {
        if (records.isEmpty()) return;
        Map<Long, SubmissionRecordVO> page = new HashMap<>();
        records.forEach(row -> page.put(row.getId(), row));
        String placeholders = String.join(",", Collections.nCopies(page.size(), "?"));
        db.query("""
                SELECT submission_id, current_run_id, input_hash, status, error_code, retryable,
                       JSON_VALUE(result_json,'$.totalScore') AS total_score,
                       JSON_VALUE(result_json,'$.maxScore') AS max_score,
                       JSON_VALUE(result_json,'$.comment') AS summary_comment,
                       JSON_VALUE(result_json,'$.aiConfidence') AS confidence
                FROM ai_submission_grade WHERE submission_id IN (%s)
                """.formatted(placeholders), rs -> {
            SubmissionRecordVO record = page.get(rs.getLong("submission_id"));
            if (!SubmissionGradeHash.of(record).equals(rs.getString("input_hash"))) return;
            String status = rs.getString("status");
            boolean ready = "READY".equals(status);
            record.setAiSummary(new SubmissionRecordVO.AiSummary(status,
                    ready ? rs.getBigDecimal("total_score") : null,
                    ready ? rs.getBigDecimal("max_score") : null,
                    ready ? rs.getString("summary_comment") : null,
                    rs.getString("error_code"),
                    ready ? rs.getBigDecimal("confidence") : null,
                    rs.getString("current_run_id"),
                    SubmissionGradeRow.canRetry(status, rs.getString("error_code"), rs.getBoolean("retryable"))));
        }, page.keySet().toArray());
    }

    public Optional<SubmissionGradeRow> find(long submissionId) {
        return db.query("""
                SELECT submission_id,current_run_id,status,input_hash,result_json,error_code,retryable,updated_at
                FROM ai_submission_grade WHERE submission_id=?
                """, (rs, i) -> new SubmissionGradeRow(
                rs.getLong("submission_id"), rs.getLong("current_run_id"), rs.getString("status"),
                rs.getString("input_hash"), rs.getString("result_json"), rs.getString("error_code"),
                rs.getBoolean("retryable"), rs.getObject("updated_at", LocalDateTime.class)),
                submissionId).stream().findFirst();
    }

    public Optional<SubmissionGradeRow> findForUpdate(long submissionId) {
        return db.query("""
                SELECT submission_id,current_run_id,status,input_hash,result_json,error_code,retryable,updated_at
                FROM ai_submission_grade WHERE submission_id=? FOR UPDATE
                """, (rs, i) -> new SubmissionGradeRow(
                rs.getLong("submission_id"), rs.getLong("current_run_id"), rs.getString("status"),
                rs.getString("input_hash"), rs.getString("result_json"), rs.getString("error_code"),
                rs.getBoolean("retryable"), rs.getObject("updated_at", LocalDateTime.class)),
                submissionId).stream().findFirst();
    }

    /** 重新读取当前提交并确认仍指向该摘要，供 worker 在调用前和发布前校验。 */
    public boolean submissionActive(long submissionId, String expectedHash) {
        if (!settings.submissionAvailable() || expectedHash == null) {
            return false;
        }
        SubmissionRecord record = submissionRecords.selectById(submissionId);
        if (record == null || record.getSubmitCount() == null || record.getSubmitCount() <= 0) {
            return false;
        }
        if (!expectedHash.equals(SubmissionGradeHash.of(record))) {
            return false;
        }
        Project project = projects.selectById(record.getProjectId());
        return project != null && Boolean.TRUE.equals(project.getEnableAiScoring());
    }

    public SubmissionRecord currentRecord(long submissionId) {
        return submissionRecords.selectById(submissionId);
    }

    private CurrentGrade currentGrade(long submissionId) {
        return db.query("""
                SELECT current_run_id,status,input_hash FROM ai_submission_grade WHERE submission_id=?
                """, (rs, i) -> new CurrentGrade(rs.getLong("current_run_id"), rs.getString("status"),
                rs.getString("input_hash")), submissionId).stream().findFirst().orElse(null);
    }

    private record Prior(long id, String inputHash) {}
    private record CurrentGrade(long currentRunId, String status, String inputHash) {}
}
