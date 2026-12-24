package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 小组信息VO
 */
@Data
@Accessors(chain = true)
public class GroupVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 小组ID（来自project_group_info）
     */
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long id;

    /**
     * 小组名称
     */
    private String name;

    /**
     * 小组描述
     */
    private String description;

    /**
     * 项目ID
     */
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long projectId;

    /**
     * 关联ID（来自project_group）
     */
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string", pattern = "^[1-9][0-9]*$")
    private Long relationId;

    /**
     * 是否启用
     */
    private Integer isEnabled;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;
}
