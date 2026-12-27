package com.eval.gameeval.models.DTO.Ai;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/** 超级管理员更新 AI 运行配置的请求体；API Key 只入不出，留空表示不修改已有密钥。 */
@Data
@Accessors(chain = true)
public class AiSettingsUpdateDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "AI 总开关不能为空")
    private Boolean enabled;
    @NotNull(message = "打分标准 AI 开关不能为空")
    private Boolean rubricEnabled;
    @NotNull(message = "评审 AI 复核开关不能为空")
    private Boolean reviewEnabled;
    @NotNull(message = "统计报告 AI 开关不能为空")
    private Boolean reportEnabled;
    @NotNull(message = "作业 AI 评分开关不能为空")
    private Boolean submissionEnabled;

    @NotBlank(message = "模型地址不能为空")
    @Size(max = 512, message = "模型地址长度不能超过 512 个字符")
    private String endpoint;
    @NotBlank(message = "模型名称不能为空")
    @Size(max = 128, message = "模型名称长度不能超过 128 个字符")
    private String model;
    @Size(max = 512, message = "API Key 长度不能超过 512 个字符")
    private String apiKey;

    @NotNull(message = "打分标准 AI 每日 Token 上限不能为空")
    @Min(value = 0, message = "打分标准 AI 每日 Token 上限不能小于 0")
    @Max(value = 2_000_000_000L, message = "打分标准 AI 每日 Token 上限过大")
    private Long dailyTokens;
    @NotNull(message = "评审 AI 复核每日 Token 上限不能为空")
    @Min(value = 0, message = "评审 AI 复核每日 Token 上限不能小于 0")
    @Max(value = 2_000_000_000L, message = "评审 AI 复核每日 Token 上限过大")
    private Long reviewDailyTokens;
    @NotNull(message = "统计报告 AI 每日 Token 上限不能为空")
    @Min(value = 0, message = "统计报告 AI 每日 Token 上限不能小于 0")
    @Max(value = 2_000_000_000L, message = "统计报告 AI 每日 Token 上限过大")
    private Long reportDailyTokens;
    @NotNull(message = "作业 AI 评分每日 Token 上限不能为空")
    @Min(value = 0, message = "作业 AI 评分每日 Token 上限不能小于 0")
    @Max(value = 2_000_000_000L, message = "作业 AI 评分每日 Token 上限过大")
    private Long submissionDailyTokens;

    @NotNull(message = "每分钟请求上限不能为空")
    @Min(value = 1, message = "每分钟请求上限必须在 1–1000 之间")
    @Max(value = 1000, message = "每分钟请求上限必须在 1–1000 之间")
    private Integer requestsPerMinute;
    @NotNull(message = "单次最大输出 Token 不能为空")
    @Min(value = 1, message = "单次最大输出 Token 必须在 1–32768 之间")
    @Max(value = 32768, message = "单次最大输出 Token 必须在 1–32768 之间")
    private Integer maxOutputTokens;
    @NotNull(message = "模型超时时间不能为空")
    @Min(value = 1, message = "草稿超时时间必须在 1–100 秒之间")
    @Max(value = 100, message = "草稿超时时间必须在 1–100 秒之间")
    private Integer timeoutSeconds;
    @Min(value = 1, message = "互评复核输出 Token至少为 1")
    @Max(value = 32768, message = "互评复核输出 Token最多为 32768")
    private Integer reviewMaxOutputTokens;
    @Min(value = 1, message = "互评复核超时秒数至少为 1")
    @Max(value = 30, message = "互评复核超时秒数最多为 30")
    private Integer reviewTimeoutSeconds;
    @Min(value = 1, message = "统计报告输出 Token至少为 1")
    @Max(value = 32768, message = "统计报告输出 Token最多为 32768")
    private Integer reportMaxOutputTokens;
    @Min(value = 1, message = "统计报告超时秒数至少为 1")
    @Max(value = 300, message = "统计报告超时秒数最多为 300")
    private Integer reportTimeoutSeconds;
    @Min(value = 1, message = "作业评分输出 Token至少为 1")
    @Max(value = 32768, message = "作业评分输出 Token最多为 32768")
    private Integer submissionMaxOutputTokens;
    @Min(value = 1, message = "作业评分超时秒数至少为 1")
    @Max(value = 300, message = "作业评分超时秒数最多为 300")
    private Integer submissionTimeoutSeconds;
    @Min(value = 20, message = "评分标准简述字符数至少为 20")
    @Max(value = 8000, message = "评分标准简述字符数最多为 8000")
    private Integer rubricBriefMaxChars;
    @Min(value = 2000, message = "作业材料字符数至少为 2000")
    @Max(value = 64000, message = "作业材料字符数最多为 64000")
    private Integer submissionMaterialMaxChars;

    @NotNull(message = "统计报告后台任务开关不能为空")
    private Boolean reportWorkerEnabled;
    @NotNull(message = "统计报告工作线程数不能为空")
    @Min(value = 1, message = "统计报告工作线程数必须在 1–16 之间")
    @Max(value = 16, message = "统计报告工作线程数必须在 1–16 之间")
    private Integer reportWorkers;
    @NotNull(message = "统计报告租约时长不能为空")
    @Min(value = 6, message = "统计报告租约时长必须在 6–600 秒之间")
    @Max(value = 600, message = "统计报告租约时长必须在 6–600 秒之间")
    private Integer reportLeaseSeconds;
    @NotNull(message = "统计报告队列上限不能为空")
    @Min(value = 1, message = "统计报告队列上限必须在 1–10000 之间")
    @Max(value = 10000, message = "统计报告队列上限必须在 1–10000 之间")
    private Integer reportQueueLimit;

    @NotNull(message = "作业评分后台任务开关不能为空")
    private Boolean submissionWorkerEnabled;
    @NotNull(message = "作业评分工作线程数不能为空")
    @Min(value = 1, message = "作业评分工作线程数必须在 1–16 之间")
    @Max(value = 16, message = "作业评分工作线程数必须在 1–16 之间")
    private Integer submissionWorkers;
    @NotNull(message = "作业评分租约时长不能为空")
    @Min(value = 6, message = "作业评分租约时长必须在 6–600 秒之间")
    @Max(value = 600, message = "作业评分租约时长必须在 6–600 秒之间")
    private Integer submissionLeaseSeconds;
    @NotNull(message = "作业评分队列上限不能为空")
    @Min(value = 1, message = "作业评分队列上限必须在 1–10000 之间")
    @Max(value = 10000, message = "作业评分队列上限必须在 1–10000 之间")
    private Integer submissionQueueLimit;
}
