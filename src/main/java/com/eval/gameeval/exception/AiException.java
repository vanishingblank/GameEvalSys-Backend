package com.eval.gameeval.exception;

import lombok.Getter;

public class AiException extends RuntimeException {
    // Only fixed local codes and numeric HTTP statuses may enter the run ledger.
    public enum ProviderFailure {
        AI_OUTPUT_TRUNCATED, AI_OUTPUT_EMPTY, AI_OUTPUT_REFUSED, AI_CONTENT_FORMAT,
        AI_NO_CHOICE, AI_MULTIPLE_CHOICES, AI_FINISH_MISSING, AI_FINISH_UNEXPECTED,
        AI_PROVIDER_ERROR, AI_RESPONSE_INVALID, AI_RESPONSE_TOO_LARGE, AI_PROVIDER_IO
    }

    @Getter
    private final int status;
    @Getter
    private final String errorCode;
    private final String auditCode;

    private AiException(int status, String errorCode, String message) {
        this(status, errorCode, message, errorCode);
    }

    private AiException(int status, String errorCode, String message, String auditCode) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
        this.auditCode = auditCode;
    }

    public String auditCode() {
        return auditCode;
    }

    public static AiException truncated() {
        return new AiException(422, "AI_OUTPUT_TRUNCATED", "模型输出被截断，请精简要求或联系管理员调整本业务的输出上限");
    }

    public static AiException invalidOutput() {
        return new AiException(422, "AI_OUTPUT_INVALID", "草稿未通过校验，请调整要求后重新生成");
    }

    public static AiException invalidReview() {
        return new AiException(422, "AI_OUTPUT_INVALID", "复核依据未通过校验，未生成结果");
    }

    public static AiException noValidSamples() {
        return new AiException(422, "NO_VALID_SAMPLES", "没有有效评分样本，无法生成统计报告");
    }

    public static AiException quota() {
        return new AiException(429, "AI_QUOTA_EXCEEDED", "已达调用或用量上限，请稍后再试");
    }

    public static AiException timeout() {
        return new AiException(503, "AI_TIMEOUT", "生成超时，请稍后重试或手工填写");
    }

    public static AiException unavailable() {
        return unavailable("AI_UNAVAILABLE");
    }

    public static AiException unavailable(ProviderFailure reason) {
        return unavailable(reason.name());
    }

    public static AiException upstreamHttp(int status) {
        return unavailable("AI_HTTP_" + status);
    }

    private static AiException unavailable(String auditCode) {
        return new AiException(503, "AI_UNAVAILABLE", "生成服务暂不可用，请稍后重试或手工填写", auditCode);
    }
}
