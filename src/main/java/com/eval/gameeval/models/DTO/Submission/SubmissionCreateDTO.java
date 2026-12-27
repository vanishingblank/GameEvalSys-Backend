package com.eval.gameeval.models.DTO.Submission;

import io.swagger.v3.oas.annotations.media.Schema;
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
public class SubmissionCreateDTO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    @NotNull(message = "项目ID不能为空")
    @Min(value = 1, message = "项目ID必须大于0")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long projectId;

    @Size(max = 500, message = "提交说明最多500个字符")
    private String description;

    @NotBlank(message = "项目文件回执不能为空")
    @Size(max = 4096, message = "项目文件回执长度不能超过4096")
    private String fileReceipt;

    @Size(max = 4096, message = "答辩文件回执长度不能超过4096")
    @Schema(description = "答辩材料回执，与 pptPath、pptHash、pptSize、pptOriginalName 一起提交。选交时可整组省略，不收时必须省略。")
    private String pptReceipt;

    @NotBlank(message = "项目文件路径不能为空")
    @Size(max = 500, message = "项目文件路径长度不能超过500")
    private String filePath;

    @NotBlank(message = "项目文件哈希不能为空")
    @Size(max = 128, message = "项目文件哈希长度不能超过128")
    private String fileHash;

    @NotNull(message = "项目文件大小不能为空")
    @Min(value = 1, message = "项目文件大小必须大于0")
    private Long fileSize;

    @NotBlank(message = "项目文件原始名称不能为空")
    @Size(max = 255, message = "项目文件原始名称长度不能超过255")
    private String fileOriginalName;

    @Size(max = 500, message = "答辩文件路径长度不能超过500")
    private String pptPath;

    @Size(max = 128, message = "答辩文件哈希长度不能超过128")
    private String pptHash;

    @Min(value = 1, message = "答辩文件大小必须大于0")
    private Long pptSize;

    @Size(max = 255, message = "答辩文件原始名称长度不能超过255")
    private String pptOriginalName;
}
