package com.eval.gameeval.models.DTO.Submission;

import java.math.BigDecimal;
import java.util.List;

/** AI 作业评分校验后的规范化结果；指标 ID 保留字符串以避免前端精度丢失。 */
public record AiSubmissionResult(
        List<Dimension> dimensionScores,
        BigDecimal totalScore,
        BigDecimal maxScore,
        String comment,
        String reasoning,
        BigDecimal aiConfidence
) {
    public record Dimension(
            String indicatorId,
            String indicatorName,
            BigDecimal score,
            BigDecimal minScore,
            BigDecimal maxScore,
            String comment,
            String evidence
    ) {}
}
