package com.eval.gameeval.models.DTO.Project;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
public class ProjectUpdateDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    private String name;

    private String description;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime startDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime endDate;

    private Boolean isEnabled;

    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long standardId;

    @ArraySchema(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
    private List<Long> groupIds;

    @ArraySchema(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
    private List<Long> scorerIds;

    @Pattern(regexp = "^(AUTO|THRESHOLD)$", message = "恶意判定规则类型不正确，仅支持 AUTO 或 THRESHOLD")
    private String maliciousRuleType;

    private BigDecimal maliciousScoreLower;

    private BigDecimal maliciousScoreUpper;

    private Boolean allowSubmission;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime submissionStartDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime submissionEndDate;

    @Size(max = 255, message = "项目文件类型配置长度不能超过255")
    private String submissionFileTypes;

    @Size(max = 255, message = "答辩文件类型配置长度不能超过255")
    private String submissionPptTypes;

    @JsonSetter(nulls = Nulls.FAIL)
    @Pattern(regexp = "^(REQUIRED|OPTIONAL|DISABLED)$", message = "答辩材料提交方式无效")
    @Schema(description = "答辩材料提交方式，省略时保持原值", allowableValues = {"REQUIRED", "OPTIONAL", "DISABLED"})
    private String submissionPptMode;

    @Min(value = 1, message = "项目文件大小限制必须大于0")
    private Long submissionMaxSize;

    @Min(value = 1, message = "答辩文件大小限制必须大于0")
    private Long submissionPptMaxSize;

    private Boolean submissionRequired;

    private Boolean enableAiScoring;

    private Boolean enableResubmit;
}
