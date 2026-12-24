package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.ScoringIndicator;
import com.eval.gameeval.mapper.type.RubricLevelsTypeHandler;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface ScoringIndicatorMapper {
    String INDICATOR_COLUMNS = "id, standard_id AS standardId, category_id AS categoryId, name, description, " +
            "min_score AS minScore, max_score AS maxScore, rubric_levels, sort, create_time AS createTime";
    String RUBRIC_LEVELS_HANDLER = "com.eval.gameeval.mapper.type.RubricLevelsTypeHandler";
    String INDICATOR_ORDER = " ORDER BY sort ASC, id ASC";

    // ========== 查询 ==========
    @Select("SELECT " + INDICATOR_COLUMNS + " FROM scoring_indicator WHERE id = #{id}")
    @Results(id = "scoringIndicator", value = @Result(
            column = "rubric_levels", property = "rubricLevels", typeHandler = RubricLevelsTypeHandler.class))
    ScoringIndicator selectById(@Param("id") Long id);

    @Select("SELECT " + INDICATOR_COLUMNS + " FROM scoring_indicator WHERE standard_id = #{standardId}" + INDICATOR_ORDER)
    @ResultMap("scoringIndicator")
    List<ScoringIndicator> selectByStandardId(@Param("standardId") Long standardId);

    @Select("SELECT " + INDICATOR_COLUMNS + " FROM scoring_indicator WHERE standard_id = #{standardId}" +
            INDICATOR_ORDER + " FOR UPDATE")
    @ResultMap("scoringIndicator")
    List<ScoringIndicator> selectByStandardIdForUpdate(@Param("standardId") Long standardId);

    @Select("SELECT " + INDICATOR_COLUMNS + " FROM scoring_indicator WHERE id IN " +
            "<foreach collection='indicatorIds' item='id' open='(' separator=',' close=')'>" +
            "  #{id}" +
            "</foreach>")
    @ResultMap("scoringIndicator")
    List<ScoringIndicator> selectByIds(@Param("indicatorIds") List<Long> indicatorIds);

    @Select("SELECT " + INDICATOR_COLUMNS + " FROM scoring_indicator WHERE category_id = #{categoryId}" + INDICATOR_ORDER)
    @ResultMap("scoringIndicator")
    List<ScoringIndicator> selectByCategoryId(@Param("categoryId") Long categoryId);

    // ========== 插入 ==========
    @Insert("INSERT INTO scoring_indicator(standard_id, category_id, name, description, min_score, max_score, sort, " +
            "create_time, rubric_levels) VALUES(#{standardId}, #{categoryId}, #{name}, #{description}, #{minScore}, " +
            "#{maxScore}, #{sort}, #{createTime}, #{rubricLevels,jdbcType=VARCHAR,typeHandler=" + RUBRIC_LEVELS_HANDLER + "})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ScoringIndicator indicator);

    // ========== 批量插入 ==========
    @Insert("<script>" +
            "INSERT INTO scoring_indicator(standard_id, category_id, name, description, min_score, max_score, sort, " +
            "create_time, rubric_levels) " +
            "VALUES " +
            "<foreach collection='indicators' item='item' separator=','>" +
            "  (#{item.standardId}, #{item.categoryId}, #{item.name}, #{item.description}, #{item.minScore}, " +
            "#{item.maxScore}, #{item.sort}, #{item.createTime}, " +
            "#{item.rubricLevels,jdbcType=VARCHAR,typeHandler=" + RUBRIC_LEVELS_HANDLER + "})" +
            "</foreach>" +
            "</script>")
    int insertBatch(@Param("indicators") List<ScoringIndicator> indicators);

    // ========== 更新 ==========
    @Update("UPDATE scoring_indicator " +
            "SET name = #{name}, " +
            "    description = #{description}, " +
            "    min_score = #{minScore}, " +
            "    max_score = #{maxScore}, " +
            "    rubric_levels = #{rubricLevels,jdbcType=VARCHAR,typeHandler=" + RUBRIC_LEVELS_HANDLER + "}, " +
            "    category_id = #{categoryId}, " +
            "    sort = #{sort} " +
            "WHERE id = #{id}")
    int updateById(ScoringIndicator indicator);

    // ========== 删除 ==========
    @Delete("DELETE FROM scoring_indicator WHERE id = #{id}")
    int deleteById(@Param("id") Long id);

    @Delete("DELETE FROM scoring_indicator WHERE standard_id = #{standardId}")
    int deleteByStandardId(@Param("standardId") Long standardId);
}
