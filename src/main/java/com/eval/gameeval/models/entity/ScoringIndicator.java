package com.eval.gameeval.models.entity;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
public class ScoringIndicator implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    private Long id;
    private Long standardId;
    private Long categoryId;
    private String name;
    private String description;
    private Integer minScore;
    private Integer maxScore;
    private List<RubricLevel> rubricLevels;
    private Integer sort;
    private LocalDateTime createTime;
}
