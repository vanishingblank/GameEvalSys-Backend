package com.eval.gameeval.models.DTO.Scoring;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.List;

/**
 * 打分记录创建DTO
 */
@Data
@Accessors(chain = true)
public class ScoringRecordCreateDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "项目ID不能为空")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long projectId;

    @NotNull(message = "小组信息ID不能为空")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long groupId;

    /**
     * 各指标打分列表。
     *
     * <p>服务端规则（与前端“所有指标必填”一致）：不能为空、指标不能重复、必须包含项目当前
     * 评分标准下的全部指标；每个分数必须在指标 [minScore, maxScore] 范围内，且最多 2 位小数
     * （去除末尾无意义的 0 后判断，超过则拒绝，不做静默舍入）。总分由服务端使用 BigDecimal
     * 从明细汇总；DTO 不提供 totalScore 字段，客户端传入的 totalScore 会被忽略。</p>
     */
    @Valid
    @NotEmpty(message = "打分列表不能为空")
    private List<ScoreDTO> scores;

    @Data
    @Accessors(chain = true)
    public static class ScoreDTO implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @NotNull(message = "指标ID不能为空")
        @Schema(type = "string", pattern = "^[1-9][0-9]*$")
        private Long indicatorId;

        @NotNull(message = "打分值不能为空")
        private BigDecimal score;
    }
}
