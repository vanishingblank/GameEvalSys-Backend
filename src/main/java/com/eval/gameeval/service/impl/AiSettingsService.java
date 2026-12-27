package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.AiSettingsMapper;
import com.eval.gameeval.models.DTO.Ai.AiSettingsUpdateDTO;
import com.eval.gameeval.models.entity.AiSettings;
import com.eval.gameeval.models.VO.AiSettingsVO;
import com.eval.gameeval.service.ScoringClock;
import com.eval.gameeval.service.report.jobs.ReportWorker;
import com.eval.gameeval.service.submission.SubmissionGradeWorker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * AI 运行配置的读写与生效。
 *
 * <p>未保存过界面配置时完全沿用环境变量；首次保存后数据库单行成为配置来源。
 * 保存后立即更新进程内的 {@link AiProperties}，无需重启；工作线程数等启动参数
 * 的调整在下次重启后完全生效。API Key 仅接受写入，使用 {@link AiSettingsCrypto}
 * 加密保存，读取接口永不返回明文或密文。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AiSettingsService implements ApplicationRunner {
    private static final Pattern API_KEY_FORMAT = Pattern.compile("[!-~]{8,512}");
    private static final Pattern MODEL_FORMAT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}");
    private static final long MAX_TOKEN_BUDGET = 2_000_000_000L;

    private final AiProperties settings;
    private final ScoringClock clock;
    private final AiSettingsMapper mapper;
    private final AiSettingsCrypto crypto;
    private final SubmissionGradeWorker submissionWorker;
    private final ReportWorker reportWorker;

    private volatile boolean databaseManaged;
    private volatile String apiKeySource = "none";
    private volatile int revision;
    private volatile Long updatedBy;
    private volatile String updatedByName;
    private volatile LocalDateTime updatedAt;

    @Override
    public void run(ApplicationArguments args) {
        reloadPersisted(false);
    }

    /** 重新读取数据库配置并应用到运行时；供启动与排障测试使用。 */
    public void reloadPersisted() {
        reloadPersisted(true);
    }

    /**
     * 多实例配置同步：其他实例保存后 revision 递增，本实例在轮询间隔内重新读取并应用。
     * 仅比较版本元数据，未变化时不查询完整配置、不解密密钥。
     */
    @Scheduled(initialDelayString = "${app.settings.refresh-initial-delay-ms:15000}",
            fixedDelayString = "${app.settings.refresh-interval-ms:5000}")
    public void refreshIfChanged() {
        AiSettings meta;
        try {
            meta = mapper.selectMeta();
        } catch (RuntimeException unavailable) {
            return;
        }
        if (meta == null || meta.getRevision() == null) return;
        int metaRevision = meta.getRevision();
        if (databaseManaged) {
            // 本实例事务已应用新版本但尚未提交时，其他连接可能读到较小 revision；不能回退到旧配置。
            if (metaRevision < revision) return;
            if (metaRevision == revision && Objects.equals(meta.getUpdatedAt(), updatedAt)) return;
        }
        try {
            reloadPersisted(true);
        } catch (RuntimeException failure) {
            // 保留当前可用配置，下个周期重试；不记录密文或密钥。
            log.warn("Unable to refresh AI settings from database ({})", failure.getClass().getSimpleName());
        }
    }

    private void reloadPersisted(boolean ensureWorkers) {
        AiSettings row;
        try {
            row = mapper.selectSingleton();
        } catch (RuntimeException failure) {
            // 迁移尚未执行或数据库短暂不可用时保留环境变量配置，避免阻断整个服务启动。
            log.warn("AI settings table unavailable at startup ({}); using environment configuration",
                    failure.getClass().getSimpleName());
            databaseManaged = false;
            revision = 0;
            updatedBy = null;
            updatedByName = null;
            updatedAt = null;
            apiKeySource = isBlank(settings.getApiKey()) ? "none" : "runtime";
            return;
        }
        if (row == null) {
            databaseManaged = false;
            revision = 0;
            updatedBy = null;
            updatedByName = null;
            updatedAt = null;
            apiKeySource = isBlank(settings.getApiKey()) ? "none" : "runtime";
            return;
        }
        String effectiveKey = settings.getApiKey() == null ? "" : settings.getApiKey();
        String source = isBlank(effectiveKey) ? "none" : "runtime";
        if (!isBlank(row.getApiKeyCiphertext())) {
            Optional<String> stored = crypto.decrypt(row.getApiKeyCiphertext());
            if (stored.isPresent() && !stored.get().isBlank()) {
                effectiveKey = stored.get();
                source = "database";
            } else {
                // 不明文输出密文/密钥；管理员在界面重新填写 Key 即可覆盖。
                log.warn("Stored AI settings API key cannot be decrypted (encryption key rotated?); re-enter it in AI settings");
            }
        }
        applyRuntime(row, effectiveKey, source, ensureWorkers);
        log.info("AI settings loaded from database (revision={})", revision);
    }

    /** 返回脱敏后的当前配置与运行时就绪状态。 */
    public AiSettingsVO getSettings() {
        AiSettingsVO.Runtime runtime = new AiSettingsVO.Runtime()
                .setRubricDraft(settings.available())
                .setReview(settings.reviewAvailable())
                .setReport(settings.reportAvailable())
                .setSubmission(settings.submissionAvailable());
        return new AiSettingsVO()
                .setSource(databaseManaged ? "database" : "environment")
                .setRevision(revision)
                .setUpdatedBy(updatedBy)
                .setUpdatedByName(updatedByName)
                .setUpdatedAt(updatedAt)
                .setEnabled(settings.isEnabled())
                .setRubricEnabled(settings.isRubricEnabled())
                .setReviewEnabled(settings.isReviewEnabled())
                .setReportEnabled(settings.isReportEnabled())
                .setSubmissionEnabled(settings.isSubmissionEnabled())
                .setProvider(settings.getProvider())
                .setEndpoint(settings.getEndpoint())
                .setModel(settings.getModel())
                .setApiKeyConfigured(!isBlank(settings.getApiKey()))
                .setApiKeySource(currentKeySource())
                .setDailyTokens(settings.getDailyTokens())
                .setReviewDailyTokens(settings.getReviewDailyTokens())
                .setReportDailyTokens(settings.getReportDailyTokens())
                .setSubmissionDailyTokens(settings.getSubmissionDailyTokens())
                .setRequestsPerMinute(settings.getRequestsPerMinute())
                .setMaxOutputTokens(settings.getMaxOutputTokens())
                .setTimeoutSeconds(settings.getTimeoutSeconds())
                .setReviewMaxOutputTokens(settings.getReviewMaxOutputTokens())
                .setReviewTimeoutSeconds(settings.getReviewTimeoutSeconds())
                .setReportMaxOutputTokens(settings.getReportMaxOutputTokens())
                .setReportTimeoutSeconds(settings.getReportTimeoutSeconds())
                .setSubmissionMaxOutputTokens(settings.getSubmissionMaxOutputTokens())
                .setSubmissionTimeoutSeconds(settings.getSubmissionTimeoutSeconds())
                .setRubricBriefMaxChars(settings.getRubricBriefMaxChars())
                .setSubmissionMaterialMaxChars(settings.getSubmissionMaterialMaxChars())
                .setReportWorkerEnabled(settings.isReportWorkerEnabled())
                .setReportWorkers(settings.getReportWorkers())
                .setReportLeaseSeconds(settings.getReportLeaseSeconds())
                .setReportQueueLimit(settings.getReportQueueLimit())
                .setSubmissionWorkerEnabled(settings.isSubmissionWorkerEnabled())
                .setSubmissionWorkers(settings.getSubmissionWorkers())
                .setSubmissionLeaseSeconds(settings.getSubmissionLeaseSeconds())
                .setSubmissionQueueLimit(settings.getSubmissionQueueLimit())
                .setSubmissionUploadDir(settings.getSubmissionUploadDir())
                .setRuntime(runtime);
    }

    /**
     * 保存并立即应用配置。API Key 为空表示保留当前密钥；非空则加密覆盖保存。
     * 任何校验失败都在写库前抛出，不会出现部分生效。
     */
    @Transactional(rollbackFor = Exception.class)
    public AiSettingsVO update(Long userId, AiSettingsUpdateDTO request) {
        if (request == null) throw BusinessException.badRequest("请求体不能为空");
        String endpoint = validateEndpoint(request.getEndpoint());
        String model = validateModel(request.getModel());
        String newKey = normalizeApiKey(request.getApiKey());
        AiSettings existing = mapper.selectSingletonForUpdate();
        completeLimits(request, existing);
        validateValues(request);

        String ciphertext = existing == null ? null : existing.getApiKeyCiphertext();
        String currentKey = settings.getApiKey() == null ? "" : settings.getApiKey();
        String effectiveKey;
        String effectiveSource;

        if (newKey != null) {
            if (!crypto.available()) {
                throw BusinessException.badRequest("服务端未配置配置加密密钥，无法保存 API Key");
            }
            ciphertext = crypto.encrypt(newKey);
            effectiveKey = newKey;
            effectiveSource = "database";
        } else if (!isBlank(ciphertext)) {
            Optional<String> stored = crypto.decrypt(ciphertext);
            if (stored.isPresent() && !stored.get().isBlank()) {
                effectiveKey = stored.get();
                effectiveSource = "database";
            } else {
                // 旧密文已无法解密：保存时清除它，保留当前运行时密钥（若存在）。
                ciphertext = null;
                effectiveKey = currentKey;
                effectiveSource = isBlank(currentKey) ? "none" : "runtime";
            }
        } else {
            effectiveKey = currentKey;
            effectiveSource = isBlank(currentKey) ? "none" : "runtime";
        }

        boolean anyFeature = Boolean.TRUE.equals(request.getEnabled())
                && (Boolean.TRUE.equals(request.getRubricEnabled())
                || Boolean.TRUE.equals(request.getReviewEnabled())
                || Boolean.TRUE.equals(request.getReportEnabled())
                || Boolean.TRUE.equals(request.getSubmissionEnabled()));
        if (anyFeature && isBlank(effectiveKey)) {
            throw BusinessException.badRequest("启用 AI 功能前必须配置 API Key");
        }

        LocalDateTime now = clock.now().toLocalDateTime();
        int nextRevision = existing == null || existing.getRevision() == null ? 1 : existing.getRevision() + 1;
        AiSettings row = new AiSettings()
                .setId(1)
                .setEnabled(request.getEnabled())
                .setRubricEnabled(request.getRubricEnabled())
                .setReviewEnabled(request.getReviewEnabled())
                .setReportEnabled(request.getReportEnabled())
                .setSubmissionEnabled(request.getSubmissionEnabled())
                .setEndpoint(endpoint)
                .setModel(model)
                .setApiKeyCiphertext(ciphertext)
                .setDailyTokens(request.getDailyTokens())
                .setReviewDailyTokens(request.getReviewDailyTokens())
                .setReportDailyTokens(request.getReportDailyTokens())
                .setSubmissionDailyTokens(request.getSubmissionDailyTokens())
                .setRequestsPerMinute(request.getRequestsPerMinute())
                .setMaxOutputTokens(request.getMaxOutputTokens())
                .setTimeoutSeconds(request.getTimeoutSeconds())
                .setReviewMaxOutputTokens(request.getReviewMaxOutputTokens())
                .setReviewTimeoutSeconds(request.getReviewTimeoutSeconds())
                .setReportMaxOutputTokens(request.getReportMaxOutputTokens())
                .setReportTimeoutSeconds(request.getReportTimeoutSeconds())
                .setSubmissionMaxOutputTokens(request.getSubmissionMaxOutputTokens())
                .setSubmissionTimeoutSeconds(request.getSubmissionTimeoutSeconds())
                .setRubricBriefMaxChars(request.getRubricBriefMaxChars())
                .setSubmissionMaterialMaxChars(request.getSubmissionMaterialMaxChars())
                .setReportWorkerEnabled(request.getReportWorkerEnabled())
                .setReportWorkers(request.getReportWorkers())
                .setReportLeaseSeconds(request.getReportLeaseSeconds())
                .setReportQueueLimit(request.getReportQueueLimit())
                .setSubmissionWorkerEnabled(request.getSubmissionWorkerEnabled())
                .setSubmissionWorkers(request.getSubmissionWorkers())
                .setSubmissionLeaseSeconds(request.getSubmissionLeaseSeconds())
                .setSubmissionQueueLimit(request.getSubmissionQueueLimit())
                .setRevision(nextRevision)
                .setUpdatedBy(userId)
                .setCreatedAt(existing == null ? now : existing.getCreatedAt())
                .setUpdatedAt(now);

        if (existing == null) {
            mapper.insert(row);
        } else {
            mapper.update(row);
        }
        AiSettings saved = mapper.selectSingleton();
        if (saved == null) throw new IllegalStateException("AI settings missing after save");
        applyRuntime(saved, effectiveKey, effectiveSource, true);
        log.info("AI settings updated by user {}, revision {}", userId, saved.getRevision());
        return getSettings();
    }

    private void applyRuntime(AiSettings row, String effectiveKey, String source, boolean ensureWorkers) {
        settings.setEnabled(Boolean.TRUE.equals(row.getEnabled()));
        settings.setRubricEnabled(Boolean.TRUE.equals(row.getRubricEnabled()));
        settings.setReviewEnabled(Boolean.TRUE.equals(row.getReviewEnabled()));
        settings.setReportEnabled(Boolean.TRUE.equals(row.getReportEnabled()));
        settings.setSubmissionEnabled(Boolean.TRUE.equals(row.getSubmissionEnabled()));
        settings.setEndpoint(row.getEndpoint());
        settings.setModel(row.getModel());
        // 界面保存即代表超级管理员显式授权该完整地址与模型；仍保持精确匹配白名单。
        settings.setAllowedEndpoints(row.getEndpoint());
        settings.setAllowedModels(row.getModel());
        settings.setApiKey(effectiveKey == null ? "" : effectiveKey);
        settings.setDailyTokens(row.getDailyTokens());
        settings.setReviewDailyTokens(row.getReviewDailyTokens());
        settings.setReportDailyTokens(row.getReportDailyTokens());
        settings.setSubmissionDailyTokens(row.getSubmissionDailyTokens());
        settings.setRequestsPerMinute(row.getRequestsPerMinute());
        settings.setMaxOutputTokens(row.getMaxOutputTokens());
        settings.setTimeoutSeconds(row.getTimeoutSeconds());
        settings.setReviewMaxOutputTokens(row.getReviewMaxOutputTokens());
        settings.setReviewTimeoutSeconds(row.getReviewTimeoutSeconds());
        settings.setReportMaxOutputTokens(row.getReportMaxOutputTokens());
        settings.setReportTimeoutSeconds(row.getReportTimeoutSeconds());
        settings.setSubmissionMaxOutputTokens(row.getSubmissionMaxOutputTokens());
        settings.setSubmissionTimeoutSeconds(row.getSubmissionTimeoutSeconds());
        settings.setRubricBriefMaxChars(row.getRubricBriefMaxChars());
        settings.setSubmissionMaterialMaxChars(row.getSubmissionMaterialMaxChars());
        settings.setReportWorkerEnabled(Boolean.TRUE.equals(row.getReportWorkerEnabled()));
        settings.setReportWorkers(row.getReportWorkers());
        settings.setReportLeaseSeconds(row.getReportLeaseSeconds());
        settings.setReportQueueLimit(row.getReportQueueLimit());
        settings.setSubmissionWorkerEnabled(Boolean.TRUE.equals(row.getSubmissionWorkerEnabled()));
        settings.setSubmissionWorkers(row.getSubmissionWorkers());
        settings.setSubmissionLeaseSeconds(row.getSubmissionLeaseSeconds());
        settings.setSubmissionQueueLimit(row.getSubmissionQueueLimit());

        databaseManaged = true;
        apiKeySource = source;
        revision = row.getRevision() == null ? 1 : row.getRevision();
        updatedBy = row.getUpdatedBy();
        updatedByName = row.getUpdatedByName();
        updatedAt = row.getUpdatedAt();

        if (ensureWorkers) {
            submissionWorker.ensureStarted();
            reportWorker.ensureStarted();
        }
    }

    private String currentKeySource() {
        if (isBlank(settings.getApiKey())) return "none";
        return isBlank(apiKeySource) || "none".equals(apiKeySource) ? "runtime" : apiKeySource;
    }

    private String validateEndpoint(String raw) {
        if (raw == null || raw.isBlank()) throw BusinessException.badRequest("模型地址不能为空");
        String value = raw.trim();
        if (value.length() > 512) throw BusinessException.badRequest("模型地址长度不能超过 512 个字符");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x20 || ch == 0x7f) {
                throw BusinessException.badRequest("模型地址不能包含空格或控制字符");
            }
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                throw BusinessException.badRequest("模型地址仅支持 http/https");
            }
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw BusinessException.badRequest("模型地址格式不正确，请填写完整的 Chat Completions 地址");
            }
            if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw BusinessException.badRequest("模型地址不能包含用户信息、查询参数或片段");
            }
            if (uri.getPort() > 65535) {
                throw BusinessException.badRequest("模型地址端口不合法");
            }
            return value;
        } catch (IllegalArgumentException failure) {
            throw BusinessException.badRequest("模型地址格式不正确，请填写完整的 http/https Chat Completions 地址");
        }
    }

    private String validateModel(String raw) {
        if (raw == null || raw.isBlank()) throw BusinessException.badRequest("模型名称不能为空");
        String value = raw.trim();
        if (!MODEL_FORMAT.matcher(value).matches()) {
            throw BusinessException.badRequest("模型名称格式不正确：需以字母或数字开头，仅允许字母、数字及 . _ : / -，最长 128 个字符");
        }
        return value;
    }

    private String normalizeApiKey(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim();
        if (!API_KEY_FORMAT.matcher(value).matches()) {
            throw BusinessException.badRequest("API Key 格式不正确：需为 8–512 位可打印 ASCII 字符且不含空格");
        }
        return value;
    }

    // V8 客户端没有分业务字段。首次按旧配置保存，此后只更新提交的字段。
    private void completeLimits(AiSettingsUpdateDTO req, AiSettings existing) {
        if (existing == null) {
            boolean legacy = req.getReviewMaxOutputTokens() == null && req.getReviewTimeoutSeconds() == null
                    && req.getReportMaxOutputTokens() == null && req.getReportTimeoutSeconds() == null
                    && req.getSubmissionMaxOutputTokens() == null && req.getSubmissionTimeoutSeconds() == null
                    && req.getRubricBriefMaxChars() == null && req.getSubmissionMaterialMaxChars() == null
                    && req.getTimeoutSeconds() != null && req.getTimeoutSeconds() <= 25
                    && req.getMaxOutputTokens() != null;
            existing = new AiSettings()
                    .setReviewMaxOutputTokens(legacy ? req.getMaxOutputTokens() : settings.getReviewMaxOutputTokens())
                    .setReviewTimeoutSeconds(legacy ? req.getTimeoutSeconds() : settings.getReviewTimeoutSeconds())
                    .setReportMaxOutputTokens(legacy ? req.getMaxOutputTokens() : settings.getReportMaxOutputTokens())
                    .setReportTimeoutSeconds(legacy ? req.getTimeoutSeconds() : settings.getReportTimeoutSeconds())
                    .setSubmissionMaxOutputTokens(legacy ? req.getMaxOutputTokens() : settings.getSubmissionMaxOutputTokens())
                    .setSubmissionTimeoutSeconds(legacy ? req.getTimeoutSeconds() : settings.getSubmissionTimeoutSeconds())
                    .setRubricBriefMaxChars(legacy ? 2000 : settings.getRubricBriefMaxChars())
                    .setSubmissionMaterialMaxChars(legacy ? 20000 : settings.getSubmissionMaterialMaxChars());
        }
        if (req.getReviewMaxOutputTokens() == null) req.setReviewMaxOutputTokens(existing.getReviewMaxOutputTokens());
        if (req.getReviewTimeoutSeconds() == null) req.setReviewTimeoutSeconds(existing.getReviewTimeoutSeconds());
        if (req.getReportMaxOutputTokens() == null) req.setReportMaxOutputTokens(existing.getReportMaxOutputTokens());
        if (req.getReportTimeoutSeconds() == null) req.setReportTimeoutSeconds(existing.getReportTimeoutSeconds());
        if (req.getSubmissionMaxOutputTokens() == null) req.setSubmissionMaxOutputTokens(existing.getSubmissionMaxOutputTokens());
        if (req.getSubmissionTimeoutSeconds() == null) req.setSubmissionTimeoutSeconds(existing.getSubmissionTimeoutSeconds());
        if (req.getRubricBriefMaxChars() == null) req.setRubricBriefMaxChars(existing.getRubricBriefMaxChars());
        if (req.getSubmissionMaterialMaxChars() == null) req.setSubmissionMaterialMaxChars(existing.getSubmissionMaterialMaxChars());
    }

    private void validateValues(AiSettingsUpdateDTO req) {
        if (req.getEnabled() == null || req.getRubricEnabled() == null || req.getReviewEnabled() == null
                || req.getReportEnabled() == null || req.getSubmissionEnabled() == null) {
            throw BusinessException.badRequest("缺少必填的 AI 开关配置");
        }
        if (req.getDailyTokens() == null || req.getReviewDailyTokens() == null
                || req.getReportDailyTokens() == null || req.getSubmissionDailyTokens() == null) {
            throw BusinessException.badRequest("缺少必填的每日 Token 上限");
        }
        requireRange(req.getDailyTokens(), 0, MAX_TOKEN_BUDGET, "打分标准 AI 每日 Token 上限必须在 0–2000000000 之间");
        requireRange(req.getReviewDailyTokens(), 0, MAX_TOKEN_BUDGET, "评审 AI 复核每日 Token 上限必须在 0–2000000000 之间");
        requireRange(req.getReportDailyTokens(), 0, MAX_TOKEN_BUDGET, "统计报告 AI 每日 Token 上限必须在 0–2000000000 之间");
        requireRange(req.getSubmissionDailyTokens(), 0, MAX_TOKEN_BUDGET, "作业 AI 评分每日 Token 上限必须在 0–2000000000 之间");
        if (req.getRequestsPerMinute() == null) throw BusinessException.badRequest("缺少每分钟请求上限");
        requireRange(req.getRequestsPerMinute(), 1, 1000, "每分钟请求上限必须在 1–1000 之间");
        if (req.getMaxOutputTokens() == null) throw BusinessException.badRequest("缺少单次最大输出 Token");
        requireRange(req.getMaxOutputTokens(), 1, 32768, "单次最大输出 Token 必须在 1–32768 之间");
        if (req.getTimeoutSeconds() == null) throw BusinessException.badRequest("缺少模型超时时间");
        requireRange(req.getTimeoutSeconds(), 1, 100, "草稿超时时间必须在 1–100 秒之间");
        requireRange(req.getReviewMaxOutputTokens(), 1, 32768, "互评复核输出 Token 必须在 1–32768 之间");
        requireRange(req.getReportMaxOutputTokens(), 1, 32768, "统计报告输出 Token 必须在 1–32768 之间");
        requireRange(req.getSubmissionMaxOutputTokens(), 1, 32768, "作业评分输出 Token 必须在 1–32768 之间");
        requireRange(req.getReviewTimeoutSeconds(), 1, 30, "互评复核超时时间必须在 1–30 秒之间");
        requireRange(req.getReportTimeoutSeconds(), 1, 300, "统计报告超时时间必须在 1–300 秒之间");
        requireRange(req.getSubmissionTimeoutSeconds(), 1, 300, "作业评分超时时间必须在 1–300 秒之间");
        requireRange(req.getRubricBriefMaxChars(), 20, 8000, "评分标准简述字符数必须在 20–8000 之间");
        requireRange(req.getSubmissionMaterialMaxChars(), 2000, 64000, "作业材料字符数必须在 2000–64000 之间");

        if (req.getReportWorkers() == null || req.getReportLeaseSeconds() == null || req.getReportQueueLimit() == null
                || req.getSubmissionWorkers() == null || req.getSubmissionLeaseSeconds() == null
                || req.getSubmissionQueueLimit() == null || req.getReportWorkerEnabled() == null
                || req.getSubmissionWorkerEnabled() == null) {
            throw BusinessException.badRequest("缺少必填的后台任务配置");
        }
        requireRange(req.getReportWorkers(), 1, 16, "统计报告工作线程数必须在 1–16 之间");
        requireRange(req.getSubmissionWorkers(), 1, 16, "作业评分工作线程数必须在 1–16 之间");
        requireRange(req.getReportLeaseSeconds(), 6, 600, "统计报告租约时长必须在 6–600 秒之间");
        requireRange(req.getSubmissionLeaseSeconds(), 6, 600, "作业评分租约时长必须在 6–600 秒之间");
        requireRange(req.getReportQueueLimit(), 1, 10000, "统计报告队列上限必须在 1–10000 之间");
        requireRange(req.getSubmissionQueueLimit(), 1, 10000, "作业评分队列上限必须在 1–10000 之间");
        if (req.getReportLeaseSeconds() < req.getReportTimeoutSeconds() + 5) {
            throw BusinessException.badRequest("统计报告租约时长必须不少于模型超时时间 + 5 秒");
        }
        if (req.getSubmissionLeaseSeconds() < req.getSubmissionTimeoutSeconds() + 5) {
            throw BusinessException.badRequest("作业评分租约时长必须不少于模型超时时间 + 5 秒");
        }
        if (Boolean.TRUE.equals(req.getEnabled())) {
            requirePositiveBudget(req.getRubricEnabled(), req.getDailyTokens(), "打分标准 AI");
            requirePositiveBudget(req.getReviewEnabled(), req.getReviewDailyTokens(), "评审 AI 复核");
            requirePositiveBudget(req.getReportEnabled(), req.getReportDailyTokens(), "统计报告 AI");
            requirePositiveBudget(req.getSubmissionEnabled(), req.getSubmissionDailyTokens(), "作业 AI 评分");
        }
    }

    private void requirePositiveBudget(Boolean featureEnabled, long budget, String label) {
        if (Boolean.TRUE.equals(featureEnabled) && budget <= 0) {
            throw BusinessException.badRequest("启用" + label + "时，每日 Token 上限必须大于 0");
        }
    }

    private void requireRange(long value, long min, long max, String message) {
        if (value < min || value > max) throw BusinessException.badRequest(message);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
