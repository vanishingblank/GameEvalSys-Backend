package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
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

    private Long id;
    private Long submissionId;
    /** 提交状态或 AI 任务状态（QUEUED/GENERATING/READY/FAILED），由具体接口语义决定。 */
    private String status;
    private String scorerType;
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
    private Boolean retryable;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime scoredAt;

    @Data
    @Accessors(chain = true)
    public static class DimensionScoreVO implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        @JsonSerialize(using = ToStringSerializer.class)
        private Long dimensionId;
        private String dimensionName;
        private BigDecimal score;
        private BigDecimal maxScore;
        private BigDecimal minScore;
        private String comment;
        private String aiEvidence;
    }
}
