package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.SubmissionScore;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface SubmissionScoreMapper {
    @Select("SELECT id, submission_id AS submissionId, scorer_id AS scorerId, scorer_type AS scorerType, " +
            "total_score AS totalScore, max_score AS maxScore, comment, dimension_scores AS dimensionScores, " +
            "is_final AS isFinal, ai_confidence AS aiConfidence, ai_reasoning AS aiReasoning, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM submission_score WHERE id = #{id}")
    SubmissionScore selectById(@Param("id") Long id);

    @Select("SELECT id, submission_id AS submissionId, scorer_id AS scorerId, scorer_type AS scorerType, " +
            "total_score AS totalScore, max_score AS maxScore, comment, dimension_scores AS dimensionScores, " +
            "is_final AS isFinal, ai_confidence AS aiConfidence, ai_reasoning AS aiReasoning, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM submission_score WHERE submission_id = #{submissionId} AND scorer_type = #{scorerType} " +
            "ORDER BY update_time DESC, id DESC")
    List<SubmissionScore> selectBySubmissionAndType(@Param("submissionId") Long submissionId,
                                                   @Param("scorerType") String scorerType);

    @Select("SELECT id, submission_id AS submissionId, scorer_id AS scorerId, scorer_type AS scorerType, " +
            "total_score AS totalScore, max_score AS maxScore, comment, dimension_scores AS dimensionScores, " +
            "is_final AS isFinal, ai_confidence AS aiConfidence, ai_reasoning AS aiReasoning, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM submission_score WHERE submission_id = #{submissionId} AND scorer_type = 'teacher' " +
            "AND scorer_id = #{scorerId} ORDER BY id DESC LIMIT 1")
    SubmissionScore selectTeacherScore(@Param("submissionId") Long submissionId, @Param("scorerId") Long scorerId);

    @Insert("INSERT INTO submission_score(submission_id, scorer_id, scorer_type, total_score, max_score, comment, " +
            "dimension_scores, is_final, ai_confidence, ai_reasoning, create_time, update_time) " +
            "VALUES(#{submissionId}, #{scorerId}, #{scorerType}, #{totalScore}, #{maxScore}, #{comment}, " +
            "#{dimensionScores}, #{isFinal}, #{aiConfidence}, #{aiReasoning}, #{createTime}, #{updateTime})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(SubmissionScore score);

    @Update("UPDATE submission_score SET total_score = #{totalScore}, max_score = #{maxScore}, comment = #{comment}, " +
            "dimension_scores = #{dimensionScores}, is_final = #{isFinal}, " +
            "ai_confidence = #{aiConfidence}, ai_reasoning = #{aiReasoning}, update_time = #{updateTime} " +
            "WHERE id = #{id}")
    int updateById(SubmissionScore score);

    @Delete("DELETE FROM submission_score WHERE submission_id = #{submissionId} AND scorer_type = #{scorerType}")
    int deleteBySubmissionAndType(@Param("submissionId") Long submissionId, @Param("scorerType") String scorerType);

    @Update("UPDATE submission_score SET is_final = 0 WHERE submission_id = #{submissionId} AND id <> #{keepId}")
    int clearFinalExcept(@Param("submissionId") Long submissionId, @Param("keepId") Long keepId);
}
