package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.AiSettings;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;


@Mapper
public interface AiSettingsMapper {
    String BASE_COLUMNS = "s.id, s.enabled, s.rubric_enabled AS rubricEnabled, s.review_enabled AS reviewEnabled, " +
            "s.report_enabled AS reportEnabled, s.submission_enabled AS submissionEnabled, " +
            "s.endpoint, s.model, s.api_key_ciphertext AS apiKeyCiphertext, " +
            "s.daily_tokens AS dailyTokens, s.review_daily_tokens AS reviewDailyTokens, " +
            "s.report_daily_tokens AS reportDailyTokens, s.submission_daily_tokens AS submissionDailyTokens, " +
            "s.requests_per_minute AS requestsPerMinute, s.max_output_tokens AS maxOutputTokens, " +
            "s.timeout_seconds AS timeoutSeconds, " +
            "s.review_max_output_tokens AS reviewMaxOutputTokens, s.review_timeout_seconds AS reviewTimeoutSeconds, " +
            "s.report_max_output_tokens AS reportMaxOutputTokens, s.report_timeout_seconds AS reportTimeoutSeconds, " +
            "s.submission_max_output_tokens AS submissionMaxOutputTokens, " +
            "s.submission_timeout_seconds AS submissionTimeoutSeconds, s.rubric_brief_max_chars AS rubricBriefMaxChars, " +
            "s.submission_material_max_chars AS submissionMaterialMaxChars, " +
            "s.report_worker_enabled AS reportWorkerEnabled, s.report_workers AS reportWorkers, " +
            "s.report_lease_seconds AS reportLeaseSeconds, s.report_queue_limit AS reportQueueLimit, " +
            "s.submission_worker_enabled AS submissionWorkerEnabled, s.submission_workers AS submissionWorkers, " +
            "s.submission_lease_seconds AS submissionLeaseSeconds, s.submission_queue_limit AS submissionQueueLimit, " +
            "s.revision, s.updated_by AS updatedBy, s.created_at AS createdAt, s.updated_at AS updatedAt";

    String SELECT_ONE = "SELECT " + BASE_COLUMNS + ", u.name AS updatedByName FROM ai_settings s " +
            "LEFT JOIN sys_user u ON u.id = s.updated_by WHERE s.id = 1";

    @Select(SELECT_ONE)
    AiSettings selectSingleton();

    /** 多实例同步仅读取版本元数据；不读取密文。 */
    @Select("SELECT revision, updated_at AS updatedAt FROM ai_settings WHERE id = 1")
    AiSettings selectMeta();

    @Select("SELECT " + BASE_COLUMNS + " FROM ai_settings s WHERE s.id = 1 FOR UPDATE")
    AiSettings selectSingletonForUpdate();

    @Insert("INSERT INTO ai_settings (id, enabled, rubric_enabled, review_enabled, report_enabled, submission_enabled, " +
            "endpoint, model, api_key_ciphertext, daily_tokens, review_daily_tokens, report_daily_tokens, " +
            "submission_daily_tokens, requests_per_minute, max_output_tokens, timeout_seconds, " +
            "review_max_output_tokens, review_timeout_seconds, report_max_output_tokens, report_timeout_seconds, " +
            "submission_max_output_tokens, submission_timeout_seconds, rubric_brief_max_chars, submission_material_max_chars, " +
            "report_worker_enabled, report_workers, report_lease_seconds, report_queue_limit, " +
            "submission_worker_enabled, submission_workers, submission_lease_seconds, submission_queue_limit, " +
            "revision, updated_by, created_at, updated_at) VALUES (" +
            "1, #{enabled}, #{rubricEnabled}, #{reviewEnabled}, #{reportEnabled}, #{submissionEnabled}, " +
            "#{endpoint}, #{model}, #{apiKeyCiphertext}, #{dailyTokens}, #{reviewDailyTokens}, #{reportDailyTokens}, " +
            "#{submissionDailyTokens}, #{requestsPerMinute}, #{maxOutputTokens}, #{timeoutSeconds}, " +
            "#{reviewMaxOutputTokens}, #{reviewTimeoutSeconds}, #{reportMaxOutputTokens}, #{reportTimeoutSeconds}, " +
            "#{submissionMaxOutputTokens}, #{submissionTimeoutSeconds}, #{rubricBriefMaxChars}, #{submissionMaterialMaxChars}, " +
            "#{reportWorkerEnabled}, #{reportWorkers}, #{reportLeaseSeconds}, #{reportQueueLimit}, " +
            "#{submissionWorkerEnabled}, #{submissionWorkers}, #{submissionLeaseSeconds}, #{submissionQueueLimit}, " +
            "#{revision}, #{updatedBy}, #{createdAt}, #{updatedAt})")
    int insert(AiSettings settings);

    @Update("UPDATE ai_settings SET enabled=#{enabled}, rubric_enabled=#{rubricEnabled}, " +
            "review_enabled=#{reviewEnabled}, report_enabled=#{reportEnabled}, submission_enabled=#{submissionEnabled}, " +
            "endpoint=#{endpoint}, model=#{model}, api_key_ciphertext=#{apiKeyCiphertext}, " +
            "daily_tokens=#{dailyTokens}, review_daily_tokens=#{reviewDailyTokens}, " +
            "report_daily_tokens=#{reportDailyTokens}, submission_daily_tokens=#{submissionDailyTokens}, " +
            "requests_per_minute=#{requestsPerMinute}, max_output_tokens=#{maxOutputTokens}, " +
            "timeout_seconds=#{timeoutSeconds}, report_worker_enabled=#{reportWorkerEnabled}, " +
            "review_max_output_tokens=#{reviewMaxOutputTokens}, review_timeout_seconds=#{reviewTimeoutSeconds}, " +
            "report_max_output_tokens=#{reportMaxOutputTokens}, report_timeout_seconds=#{reportTimeoutSeconds}, " +
            "submission_max_output_tokens=#{submissionMaxOutputTokens}, submission_timeout_seconds=#{submissionTimeoutSeconds}, " +
            "rubric_brief_max_chars=#{rubricBriefMaxChars}, submission_material_max_chars=#{submissionMaterialMaxChars}, " +
            "report_workers=#{reportWorkers}, report_lease_seconds=#{reportLeaseSeconds}, " +
            "report_queue_limit=#{reportQueueLimit}, submission_worker_enabled=#{submissionWorkerEnabled}, " +
            "submission_workers=#{submissionWorkers}, submission_lease_seconds=#{submissionLeaseSeconds}, " +
            "submission_queue_limit=#{submissionQueueLimit}, revision=#{revision}, updated_by=#{updatedBy}, " +
            "updated_at=#{updatedAt} WHERE id=1")
    int update(AiSettings settings);
}
