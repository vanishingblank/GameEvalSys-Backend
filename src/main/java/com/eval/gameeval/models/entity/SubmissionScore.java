package com.eval.gameeval.models.entity;

import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class SubmissionScore implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;
    private Long submissionId;
    private Long scorerId;
    private String scorerType;
    private BigDecimal totalScore;
    private BigDecimal maxScore;
    private String comment;
    private String dimensionScores;
    private Boolean isFinal;
    private BigDecimal aiConfidence;
    private String aiReasoning;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
