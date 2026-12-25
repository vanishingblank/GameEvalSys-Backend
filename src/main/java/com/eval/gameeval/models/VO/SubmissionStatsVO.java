package com.eval.gameeval.models.VO;

import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

@Data
@Accessors(chain = true)
public class SubmissionStatsVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    private Long total;
    private Long pending;
    private Long scoring;
    private Long scored;
    private Long returned;
    private BigDecimal averageScore;
}
