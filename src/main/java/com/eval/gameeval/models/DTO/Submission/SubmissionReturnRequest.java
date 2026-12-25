package com.eval.gameeval.models.DTO.Submission;

import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

@Data
@Accessors(chain = true)
public class SubmissionReturnRequest implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @Size(max = 1000, message = "打回说明最多1000个字符")
    private String comment;
}
