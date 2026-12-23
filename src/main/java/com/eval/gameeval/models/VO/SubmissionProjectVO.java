package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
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
    private Long submissionMaxSize;
    private Long submissionPptMaxSize;
    private Boolean submissionRequired;
    private Boolean enableAiScoring;
    private Boolean enableResubmit;
}
