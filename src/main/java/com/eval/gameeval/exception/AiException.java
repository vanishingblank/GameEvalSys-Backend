package com.eval.gameeval.exception;

import lombok.Getter;

@Getter
public class AiException extends RuntimeException {
    private final int status;
    private final String errorCode;

    private AiException(int status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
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
        return new AiException(503, "AI_UNAVAILABLE", "生成服务暂不可用，请稍后重试或手工填写");
    }
}
