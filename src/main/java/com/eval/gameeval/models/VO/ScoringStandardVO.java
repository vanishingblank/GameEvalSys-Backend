package com.eval.gameeval.models.VO;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.experimental.Accessors;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

@Data
@Accessors(chain = true)
public class ScoringStandardVO implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    /**
     * 标准ID
     */
    @JsonSerialize(using = ToStringSerializer.class)
    @Schema(type = "string")
    private Long id;

    private String name;

    /**
     * 指标列表
     */
    private List<IndicatorVO> indicators;

    /**
     * 分类列表
     */
    private List<CategoryVO> categories;

    /**
     * 创建时间
     */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    /**
     * 指标VO
     */
    @Data
    @Accessors(chain = true)
    public static class IndicatorVO implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 指标ID
         */
        @JsonSerialize(using = ToStringSerializer.class)
        @Schema(type = "string")
        private Long id;

        /**
         * 指标所属分类ID
         */
        @JsonSerialize(using = ToStringSerializer.class)
        @Schema(type = "string")
        private Long categoryId;

        /**
         * 指标名称
         */
        private String name;

        /**
         * 指标说明
         */
        private String description;

        /**
         * 分值最小值
         */
        private Integer minScore;

        /**
         * 分值最大值
         */
        private Integer maxScore;

        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<RubricLevel> rubricLevels;
    }

    /**
     * 分类VO
     */
    @Data
    @Accessors(chain = true)
    public static class CategoryVO implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * 分类ID
         */
        @JsonSerialize(using = ToStringSerializer.class)
        @Schema(type = "string")
        private Long id;

        /**
         * 分类名称
         */
        private String name;

        /**
         * 分类说明
         */
        private String description;

        /**
         * 分类排序号
         */
        private Integer sort;

        /**
         * 分类下指标
         */
        private List<IndicatorVO> indicators;
    }
}
