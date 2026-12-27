package com.eval.gameeval.models.DTO.Submission;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;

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
            String evidence,
            RubricSnapshot rubric
    ) {}

    /** 由服务端评分标准填充。旧结果没有此快照，读取时只能按指标 ID 补齐。 */
    public record RubricSnapshot(
            String categoryId,
            String categoryName,
            String categoryDescription,
            String description,
            List<RubricLevel> rubricLevels
    ) {}
}
