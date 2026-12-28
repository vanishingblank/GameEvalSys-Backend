package com.eval.gameeval.models.VO;

import com.eval.gameeval.models.SubmissionInput;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Accessors(chain = true)
public class SubmissionRecordVO implements Serializable, SubmissionInput {
    @Serial
    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long id;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long projectId;
    private String projectName;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long userId;
    private String userName;
    private String description;
    private String status;
    private Integer submitCount;
    private BigDecimal finalScore;
    /** 评分标准满分，用于教师评分面板和列表展示。 */
    private BigDecimal totalScore;
    /** 仅教师评分列表填充，学生自己的提交记录和历史不返回 AI 参考分。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private AiSummary aiSummary;
    private String reviewComment;
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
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

    public record AiSummary(String status, BigDecimal totalScore, BigDecimal maxScore, String comment,
                            String errorCode, BigDecimal aiConfidence, String runId, boolean retryable)
            implements Serializable {}
}
