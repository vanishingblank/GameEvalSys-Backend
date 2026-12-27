package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class SubmissionProjectVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long id;
    private String name;
    private String status;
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
}
