package com.eval.gameeval.models.entity;

import com.eval.gameeval.models.SubmissionInput;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class SubmissionRecord implements Serializable, SubmissionInput {
    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;
    private Long projectId;
    private Long userId;
    private String description;
    private String status;
    private Integer submitCount;
    private String filePath;
    private String fileHash;
    private Long fileSize;
    private String fileOriginalName;
    private String pptPath;
    private String pptHash;
    private Long pptSize;
    private String pptOriginalName;
    private Long reviewerId;
    private BigDecimal finalScore;
    private String reviewComment;
    private LocalDateTime reviewedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
