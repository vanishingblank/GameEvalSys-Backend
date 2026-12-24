package com.eval.gameeval.models.DTO.Group;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;

/**
 * 小组加入项目请求DTO
 */
@Data
@Accessors(chain = true)
public class GroupAddToProjectDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 小组ID
     */
    @NotNull(message = "小组ID不能为空")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long groupId;

    /**
     * 项目ID
     */
    @NotNull(message = "项目ID不能为空")
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long projectId;
}
