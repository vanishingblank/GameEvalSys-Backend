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
) {}
