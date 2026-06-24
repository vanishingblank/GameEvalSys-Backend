package com.eval.gameeval.models.DTO.Submission;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

@Data
@Accessors(chain = true)
public class SubmissionUploadCallbackDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @Size(max = 128, message = "文件ID长度不能超过128")
    private String fileId;

    @Size(max = 255, message = "文件名长度不能超过255")
    private String fileName;

    @NotBlank(message = "原始文件名不能为空")
    @Size(max = 255, message = "原始文件名长度不能超过255")
    private String originalFileName;

    @NotBlank(message = "文件路径不能为空")
    @Size(max = 500, message = "文件路径长度不能超过500")
    private String filePath;

    @NotNull(message = "文件大小不能为空")
    @Min(value = 1, message = "文件大小必须大于0")
    private Long size;

    @NotBlank(message = "文件哈希不能为空")
    @Size(max = 128, message = "文件哈希长度不能超过128")
    private String fileHash;

    @NotBlank(message = "文件类型不能为空")
    @Size(max = 32, message = "文件类型长度不能超过32")
    private String fileType;

    @NotNull(message = "项目ID不能为空")
    @Min(value = 1, message = "项目ID必须大于0")
    private Long projectId;

    @Min(value = 1, message = "用户ID必须大于0")
    private Long userId;
}
