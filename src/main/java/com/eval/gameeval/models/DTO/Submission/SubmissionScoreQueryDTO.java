package com.eval.gameeval.models.DTO.Submission;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

@Data
@Accessors(chain = true)
public class SubmissionScoreQueryDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "提交记录ID不能为空")
    @Min(value = 1, message = "提交记录ID必须大于0")
    private Long submissionId;
}
