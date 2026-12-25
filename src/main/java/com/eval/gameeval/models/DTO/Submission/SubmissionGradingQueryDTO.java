package com.eval.gameeval.models.DTO.Submission;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

@Data
@Accessors(chain = true)
public class SubmissionGradingQueryDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @Min(value = 1, message = "项目ID必须大于0")
    private Long projectId;

    @Size(max = 20, message = "状态长度不能超过20")
    private String status;

    @Size(max = 100, message = "筛选关键词长度不能超过100")
    private String keyword;

    @Min(value = 1, message = "页码必须大于0")
    private Integer page = 1;

    @Min(value = 1, message = "每页数量必须大于0")
    @Max(value = 100, message = "每页数量不能超过100")
    private Integer size = 10;
}
