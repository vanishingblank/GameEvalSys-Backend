package com.eval.gameeval.service.report.jobs;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
public class ReportJobs {
    static final String PROMPT = "report-v2";
    static final String SCHEMA = "statistics_report_v1";
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final RowMapper<ReportRow> ROW = (rs, i) -> new ReportRow(
            rs.getLong("id"), rs.getLong("project_id"), rs.getString("status"),
            rs.getObject("created_at", LocalDateTime.class).atZone(ZONE).toOffsetDateTime().toString(),
            rs.getString("snapshot_json"), rs.getString("content_json"),
            rs.getString("error_code"), rs.getBoolean("retryable"), rs.getString("as_of"));

    private final JdbcTemplate db;
    private final AiProperties settings;

    public ReportRow create(long user, long projectId, String key) {
        return submit(user, projectId, null, key);
    }

    public ReportRow retry(long user, long projectId, long reportId, String key) {
        return submit(user, projectId, reportId, key);
    }

    private ReportRow submit(long user, long project, Long retryId, String key) {
        if (key == null || key.isBlank() || key.length() > 96) throw BusinessException.badRequest("请求标识无效");
        if (!settings.reportAvailable()) throw AiException.unavailable();
        if (!allowed(user)) throw BusinessException.forbidden("无权生成统计报告");
        requireProject(project);
        String request = digest(key);
        String fingerprint = digest(PROMPT + "\n" + SCHEMA + "\n" + project + "\n"
                + (retryId == null ? "create" : "retry:" + retryId));

        // Serialize admission only. The queue singleton also protects two users retrying
        // the same resource. Replays do not need a free slot or fresh score samples.
        db.update("""
                INSERT INTO ai_budget_bucket(period_type,period_start,requester_id,feature)
                VALUES ('QUEUE','1970-01-01',0,'REPORT') ON DUPLICATE KEY UPDATE amount=amount
                """);
        var prior = db.query("""
                SELECT report_id, input_hash FROM ai_generation_run
                WHERE requester_id=? AND feature='REPORT' AND idempotency_key=?
                """, (rs, i) -> {
            if (!fingerprint.equals(rs.getString("input_hash")))
                throw new BusinessException(409, "请求标识已用于其他操作", false);
            return rs.getLong("report_id");
        }, user, request);
        if (!prior.isEmpty()) return get(project, prior.get(0));
        boolean frozen = false;
        if (retryId != null) {
            ReportRow current = get(project, retryId);
            if (!"FAILED".equals(current.status()) || !current.retryable()) throw cannotRetry();
            frozen = current.snapshotJson() != null;
        }
        if (!frozen && !db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM scoring_record WHERE project_id=? AND is_malicious=0)
                """, Boolean.class, project)) throw AiException.noValidSamples();
        if (db.update("""
                UPDATE ai_budget_bucket SET amount=amount+1
                WHERE period_type='QUEUE' AND period_start='1970-01-01' AND requester_id=0
                AND feature='REPORT' AND amount<?
                """, settings.getReportQueueLimit()) != 1) {
            log.warn("AI report queue full");
            throw AiException.unavailable();
        }
        db.update("""
                INSERT INTO ai_generation_run
                  (requester_id,feature,idempotency_key,input_hash,provider,model,prompt_version,schema_version,
                   status,started_at,lease_until,report_id)
                VALUES (?,'REPORT',?,?,?,?,?,?,'QUEUED',UTC_TIMESTAMP(6)+INTERVAL 8 HOUR,
                        UTC_TIMESTAMP(6)+INTERVAL 8 HOUR,?)
                """, user, request, fingerprint, settings.getProvider(), settings.getModel(), PROMPT, SCHEMA, retryId);
        long run = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        long id;
        if (retryId == null) {
            db.update("""
                    INSERT INTO ai_statistics_report(project_id,current_run_id,status,created_at)
                    VALUES (?,?,'GENERATING',UTC_TIMESTAMP(6)+INTERVAL 8 HOUR)
                    """, project, run);
            id = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            db.update("UPDATE ai_generation_run SET report_id=? WHERE id=?", id, run);
        } else {
            id = retryId;
            if (db.update("""
                    UPDATE ai_statistics_report SET current_run_id=?,status='GENERATING',error_code=NULL,retryable=0
                    WHERE id=? AND project_id=? AND status='FAILED' AND retryable=1
                    """, run, id, project) != 1) throw cannotRetry();
        }
        return get(project, id);
    }

    public ReportRow get(long projectId, long reportId) {
        requireProject(projectId);
        return db.query("""
                SELECT r.*, JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.asOf')) AS as_of
                FROM ai_statistics_report r WHERE project_id=? AND id=?
                """, ROW, projectId, reportId)
                .stream().findFirst().orElseThrow(() -> BusinessException.notFound("报告不存在"));
    }

    public long count(long projectId) {
        requireProject(projectId);
        return db.queryForObject("SELECT COUNT(*) FROM ai_statistics_report WHERE project_id=?", Long.class, projectId);
    }

    public List<ReportRow> list(long projectId, int page, int size) {
        requireProject(projectId);
        return db.query("""
                SELECT id, project_id, status, created_at, error_code, retryable,
                       NULL AS snapshot_json, NULL AS content_json,
                       JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.asOf')) AS as_of
                FROM ai_statistics_report WHERE project_id=?
                ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?
                """, ROW, projectId, size, (page - 1L) * size);
    }

    boolean allowed(long user) {
        return !db.queryForList("""
                SELECT id FROM sys_user WHERE id=? AND is_enabled=1 AND is_deleted=0
                AND role IN ('admin','super_admin') LOCK IN SHARE MODE
                """, Long.class, user).isEmpty();
    }

    boolean active(long projectId) {
        return !db.queryForList("""
                SELECT id FROM project WHERE id=? AND is_deleted=0 AND is_enabled=1 LOCK IN SHARE MODE
                """, Long.class, projectId).isEmpty();
    }

    private void requireProject(long projectId) {
        if (!active(projectId)) throw BusinessException.notFound("项目不存在");
    }

    private static BusinessException cannotRetry() {
        return new BusinessException(409, "该报告当前不可重试", false);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
