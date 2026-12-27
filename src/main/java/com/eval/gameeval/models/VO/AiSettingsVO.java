package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/** 脱敏后的 AI 运行配置；永不包含 API Key 明文或密文。 */
@Data
@Accessors(chain = true)
public class AiSettingsVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    /** database：界面配置已落库；environment：仅环境变量/启动注入。 */
    private String source;
    private Integer revision;
    private Long updatedBy;
    private String updatedByName;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;

    private Boolean enabled;
    private Boolean rubricEnabled;
    private Boolean reviewEnabled;
    private Boolean reportEnabled;
    private Boolean submissionEnabled;

    private String provider;
    private String endpoint;
    private String model;
    private Boolean apiKeyConfigured;
    /** database：来自加密保存的密钥；runtime：仅来自环境变量/启动注入；none：未配置。 */
    private String apiKeySource;

    private Long dailyTokens;
    private Long reviewDailyTokens;
    private Long reportDailyTokens;
    private Long submissionDailyTokens;
    private Integer requestsPerMinute;
    private Integer maxOutputTokens;
    private Integer timeoutSeconds;
    private Integer reviewMaxOutputTokens;
    private Integer reviewTimeoutSeconds;
    private Integer reportMaxOutputTokens;
    private Integer reportTimeoutSeconds;
    private Integer submissionMaxOutputTokens;
    private Integer submissionTimeoutSeconds;
    private Integer rubricBriefMaxChars;
    private Integer submissionMaterialMaxChars;

    private Boolean reportWorkerEnabled;
    private Integer reportWorkers;
    private Integer reportLeaseSeconds;
    private Integer reportQueueLimit;
    private Boolean submissionWorkerEnabled;
    private Integer submissionWorkers;
    private Integer submissionLeaseSeconds;
    private Integer submissionQueueLimit;

    private String submissionUploadDir;
    private Runtime runtime;

    @Data
    @Accessors(chain = true)
    public static class Runtime implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private Boolean rubricDraft;
        private Boolean review;
        private Boolean report;
        private Boolean submission;
    }
}
