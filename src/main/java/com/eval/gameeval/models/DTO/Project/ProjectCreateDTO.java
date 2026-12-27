package com.eval.gameeval.models.DTO.Project;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import jakarta.validation.constraints.*;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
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
public class ProjectCreateDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    @NotBlank(message = "项目名称不能为空")
    @Size(max = 200, message = "项目名称长度不能超过200")
    private String name;

    @Size(max = 1000, message = "项目描述长度不能超过1000")
    private String description;

    @NotNull(message = "起始日期不能为空")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime startDate;

    @NotNull(message = "结束日期不能为空")
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime endDate;

    private Boolean isEnabled = true;

    @NotNull(message = "打分标准ID不能为空")
    @Min(value = 1, message = "打分标准ID必须大于0")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long standardId;

    @NotEmpty(message = "小组ID列表不能为空")
    @Size(min = 1, message = "至少需要一个小组")
    @ArraySchema(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
    private List<Long> groupIds;

    @NotNull(message = "评审组ID不能为空")
    @Min(value = 1, message = "评审组ID必须大于0")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long reviewerGroupId;

    @Pattern(regexp = "^(AUTO|THRESHOLD)$", message = "恶意判定规则类型不正确，仅支持 AUTO 或 THRESHOLD")
    private String maliciousRuleType = "AUTO";

    private BigDecimal maliciousScoreLower;

    private BigDecimal maliciousScoreUpper;

    private Boolean allowSubmission = false;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime submissionStartDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm")
    private LocalDateTime submissionEndDate;

    @Size(max = 255, message = "项目文件类型配置长度不能超过255")
    private String submissionFileTypes = "zip,rar,7z";

    @Size(max = 255, message = "答辩文件类型配置长度不能超过255")
    private String submissionPptTypes = "ppt,pptx,pdf";

    @JsonSetter(nulls = Nulls.FAIL)
    @Pattern(regexp = "^(REQUIRED|OPTIONAL|DISABLED)$", message = "答辩材料提交方式无效")
    @Schema(description = "答辩材料提交方式", allowableValues = {"REQUIRED", "OPTIONAL", "DISABLED"}, defaultValue = "REQUIRED")
    private String submissionPptMode = "REQUIRED";

    @Min(value = 1, message = "项目文件大小限制必须大于0")
    private Long submissionMaxSize = 524288000L;

    @Min(value = 1, message = "答辩文件大小限制必须大于0")
    private Long submissionPptMaxSize = 104857600L;

    private Boolean submissionRequired = false;

    private Boolean enableAiScoring = false;

    private Boolean enableResubmit = true;
}
