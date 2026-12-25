package com.eval.gameeval.models.DTO.Submission;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.List;

@Data
@Accessors(chain = true)
public class SubmissionScoreRequest implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "总分不能为空")
    @DecimalMin(value = "0", message = "总分不能为负数")
    @DecimalMax(value = "99999999.99", message = "总分超出范围")
    private BigDecimal totalScore;

    private BigDecimal maxScore;

    @Size(max = 1000, message = "评语最多1000个字符")
    private String comment;

    @Size(max = 100, message = "指标评分数量超出范围")
    @Valid
    private List<DimensionScore> dimensionScores;

    @Data
    @Accessors(chain = true)
    public static class DimensionScore implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private String dimensionId;
        private String indicatorId;
        @Size(max = 100, message = "指标名称长度不能超过100")
        private String dimensionName;
        @DecimalMin(value = "0", message = "指标分数不能为负数")
        @DecimalMax(value = "99999999.99", message = "指标分数超出范围")
        private BigDecimal score;
        private BigDecimal minScore;
        private BigDecimal maxScore;
        @Size(max = 300, message = "指标评语最多300个字符")
        private String comment;
        @Size(max = 300, message = "指标依据最多300个字符")
        private String aiEvidence;
    }
}
