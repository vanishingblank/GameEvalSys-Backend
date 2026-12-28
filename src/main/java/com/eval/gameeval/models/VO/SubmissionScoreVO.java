package com.eval.gameeval.models.VO;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
public class SubmissionScoreVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long id;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long submissionId;
    /** 提交状态或 AI 任务状态（QUEUED/GENERATING/READY/FAILED），由具体接口语义决定。 */
    private String status;
    private String scorerType;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long scorerId;
    private BigDecimal totalScore;
    private BigDecimal maxScore;
    private String comment;
    private String reviewComment;
    private BigDecimal aiConfidence;
    private String aiReasoning;
    private List<DimensionScoreVO> dimensionScores;
    private Boolean isFinal;
    private String errorCode;
    /** 仅作业 AI 评分返回，重试时原样传回，避免操作已被替换的任务。 */
    private String runId;
    /** 同一提交记录可被覆盖，评分详情必须与教师正在审阅的提交次数一致。 */
    private Integer submitCount;
    private Boolean retryable;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime scoredAt;

    @Data
    @Accessors(chain = true)
    public static class DimensionScoreVO implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        @JsonSerialize(using = ToStringSerializer.class)
        @Schema(type = "string", pattern = "^[1-9][0-9]*$")
        private Long dimensionId;
        private String dimensionName;
        private String categoryId;
        private String categoryName;
        private String categoryDescription;
        private String description;
        private List<RubricLevel> rubricLevels;
        private BigDecimal score;
        private BigDecimal maxScore;
        private BigDecimal minScore;
        private String comment;
        private String aiEvidence;
    }
}
