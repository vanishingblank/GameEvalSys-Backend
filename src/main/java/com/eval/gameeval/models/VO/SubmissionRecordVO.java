package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class SubmissionRecordVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;
    private Long projectId;
    private String projectName;
    private Long userId;
    private String userName;
    private String description;
    private String status;
    private Integer submitCount;
    private BigDecimal finalScore;
    /** 评分标准满分，用于教师评分面板和列表展示。 */
    private BigDecimal totalScore;
    private String reviewComment;
    private Long reviewerId;
    private String filePath;
    private String fileHash;
    private Long fileSize;
    private String fileOriginalName;
    private String pptPath;
    private String pptHash;
    private Long pptSize;
    private String pptOriginalName;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createdAt;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updatedAt;
}
