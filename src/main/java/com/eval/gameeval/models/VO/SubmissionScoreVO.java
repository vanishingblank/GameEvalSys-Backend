package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class SubmissionScoreVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    private Long submissionId;
    private String status;
    private BigDecimal totalScore;
    private BigDecimal maxScore;
    private String reviewComment;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime scoredAt;
}
