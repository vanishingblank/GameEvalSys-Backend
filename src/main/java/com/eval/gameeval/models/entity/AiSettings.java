package com.eval.gameeval.models.entity;

import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/** 单行 AI 运行配置；{@code apiKeyCiphertext} 仅保存 AES-GCM 密文，禁止回传或记录日志。 */
@Data
@Accessors(chain = true)
public class AiSettings implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    private Integer id;
    private Boolean enabled;
    private Boolean rubricEnabled;
    private Boolean reviewEnabled;
    private Boolean reportEnabled;
    private Boolean submissionEnabled;
    private String endpoint;
    private String model;
    private String apiKeyCiphertext;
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
    private Integer revision;
    private Long updatedBy;
    private String updatedByName;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
