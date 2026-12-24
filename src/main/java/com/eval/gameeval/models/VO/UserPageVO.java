package com.eval.gameeval.models.VO;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
public class UserPageVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    /**
     * 用户列表
     */
    private List<UserVO> list;

    /**
     * 总记录数
     */
    private Long total;

    /**
     * 当前页码
     */
    private Integer page;

    /**
     * 每页条数
     */
    private Integer size;

    /**
     * 用户VO
     */
    @Data
    @Accessors(chain = true)
    public static class UserVO implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        @JsonSerialize(using = ToStringSerializer.class)
        @Schema(type = "string", pattern = "^[1-9][0-9]*$")
        private Long id;
        private String username;
        private String name;
        private String role;
        private Boolean isEnabled;

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private LocalDateTime createTime;

        @JsonSerialize(contentUsing = ToStringSerializer.class)
        @ArraySchema(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
        private List<Long> reviewerGroupIds;
    }
}
