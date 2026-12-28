package com.eval.gameeval.service.submission;

import java.time.LocalDateTime;

public record SubmissionGradeRow(
        long submissionId,
        long currentRunId,
        String status,
        String inputHash,
        String resultJson,
        String errorCode,
        boolean retryable,
        LocalDateTime updatedAt
) {
    /** 旧版目录限额可能在依赖过滤前触发，允许教师按新规则重新提取。 */
    public static boolean canRetry(String status, String error, boolean retryable) {
        return "FAILED".equals(status) && error != null
                && !"AI_USAGE_UNKNOWN".equals(error) && !"AI_ACCESS_REVOKED".equals(error)
                && (retryable || "AI_SOURCE_LIMIT".equals(error));
    }

    public boolean canRetry() {
        return canRetry(status, errorCode, retryable);
    }
}
