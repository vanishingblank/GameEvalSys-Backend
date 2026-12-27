package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.ArraySchema;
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
public class ProjectCreateVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long id;
    private String name;
    private String description;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime startDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime endDate;

    private String status;
    private Boolean isEnabled;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long standardId;
    private String maliciousRuleType;
    private BigDecimal maliciousScoreLower;
    private BigDecimal maliciousScoreUpper;
    private Boolean allowSubmission;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime submissionStartDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime submissionEndDate;

    private String submissionFileTypes;
    private String submissionPptTypes;
    @Schema(description = "答辩材料提交方式", allowableValues = {"REQUIRED", "OPTIONAL", "DISABLED"})
    private String submissionPptMode;
    private Long submissionMaxSize;
    private Long submissionPptMaxSize;
    private Boolean submissionRequired;
    private Boolean enableAiScoring;
    private Boolean enableResubmit;
    @JsonSerialize(contentUsing = ToStringSerializer.class)
    @ArraySchema(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
    private List<Long> groupIds;
    @JsonSerialize(contentUsing = ToStringSerializer.class)
    @ArraySchema(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
    private List<Long> scorerIds;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long reviewerGroupId;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long creatorId;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;
}
