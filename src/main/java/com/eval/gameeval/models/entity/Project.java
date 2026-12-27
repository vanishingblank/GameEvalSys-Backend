package com.eval.gameeval.models.entity;

import com.eval.gameeval.models.enums.enums;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class Project implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    private Long id;
    private String name;
    private String description;
    private LocalDateTime startDate;
    private LocalDateTime endDate;
    private String status;
    private Boolean isEnabled;
    private Boolean isDeleted;
    private Long standardId;
    private String maliciousRuleType;
    private BigDecimal maliciousScoreLower;
    private BigDecimal maliciousScoreUpper;
    private Boolean allowSubmission;
    private LocalDateTime submissionStartDate;
    private LocalDateTime submissionEndDate;
    private String submissionFileTypes;
    private String submissionPptTypes;
    private String submissionPptMode = "REQUIRED";
    private Long submissionMaxSize;
    private Long submissionPptMaxSize;
    private Boolean submissionRequired;
    private Boolean enableAiScoring;
    private Boolean enableResubmit;
    private Long creatorId;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
