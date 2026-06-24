package com.eval.gameeval.mapper;

import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.entity.SubmissionRecord;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface SubmissionRecordMapper {
    @Select("SELECT id, project_id AS projectId, user_id AS userId, description, status, submit_count AS submitCount, " +
            "file_path AS filePath, file_hash AS fileHash, file_size AS fileSize, file_original_name AS fileOriginalName, " +
            "ppt_path AS pptPath, ppt_hash AS pptHash, ppt_size AS pptSize, ppt_original_name AS pptOriginalName, " +
            "reviewer_id AS reviewerId, final_score AS finalScore, review_comment AS reviewComment, reviewed_at AS reviewedAt, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM submission_record WHERE id = #{id} AND user_id = #{userId}")
    SubmissionRecord selectByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);

    @Select("SELECT id, project_id AS projectId, user_id AS userId, description, status, submit_count AS submitCount, " +
            "file_path AS filePath, file_hash AS fileHash, file_size AS fileSize, file_original_name AS fileOriginalName, " +
            "ppt_path AS pptPath, ppt_hash AS pptHash, ppt_size AS pptSize, ppt_original_name AS pptOriginalName, " +
            "reviewer_id AS reviewerId, final_score AS finalScore, review_comment AS reviewComment, reviewed_at AS reviewedAt, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM submission_record WHERE project_id = #{projectId} AND user_id = #{userId} LIMIT 1")
    SubmissionRecord selectByUserAndProjectId(@Param("userId") Long userId, @Param("projectId") Long projectId);

    @Select("SELECT sr.id, sr.project_id AS projectId, p.name AS projectName, sr.description, sr.status, " +
            "sr.submit_count AS submitCount, sr.final_score AS finalScore, sr.review_comment AS reviewComment, sr.reviewer_id AS reviewerId, " +
            "sr.file_path AS filePath, sr.file_hash AS fileHash, sr.file_size AS fileSize, sr.file_original_name AS fileOriginalName, " +
            "sr.ppt_path AS pptPath, sr.ppt_hash AS pptHash, sr.ppt_size AS pptSize, sr.ppt_original_name AS pptOriginalName, " +
            "sr.create_time AS createdAt, sr.update_time AS updatedAt " +
            "FROM submission_record sr " +
            "LEFT JOIN project p ON p.id = sr.project_id " +
            "WHERE sr.user_id = #{userId} AND sr.project_id = #{projectId} AND sr.submit_count > 0 " +
            "ORDER BY sr.update_time DESC LIMIT 1")
    SubmissionRecordVO selectDetailByUserAndProjectId(@Param("userId") Long userId, @Param("projectId") Long projectId);

    @Select("<script>" +
            "SELECT sr.id, sr.project_id AS projectId, p.name AS projectName, sr.description, sr.status, " +
            "sr.submit_count AS submitCount, sr.final_score AS finalScore, sr.review_comment AS reviewComment, sr.reviewer_id AS reviewerId, " +
            "sr.file_path AS filePath, sr.file_hash AS fileHash, sr.file_size AS fileSize, sr.file_original_name AS fileOriginalName, " +
            "sr.ppt_path AS pptPath, sr.ppt_hash AS pptHash, sr.ppt_size AS pptSize, sr.ppt_original_name AS pptOriginalName, " +
            "sr.create_time AS createdAt, sr.update_time AS updatedAt " +
            "FROM submission_record sr " +
            "LEFT JOIN project p ON p.id = sr.project_id " +
            "WHERE sr.user_id = #{userId} AND sr.submit_count > 0 " +
            "<if test='projectId != null'>" +
            "  AND sr.project_id = #{projectId} " +
            "</if>" +
            "ORDER BY sr.update_time DESC " +
            "LIMIT #{offset}, #{limit}" +
            "</script>")
    List<SubmissionRecordVO> selectHistory(
            @Param("userId") Long userId,
            @Param("projectId") Long projectId,
            @Param("offset") int offset,
            @Param("limit") int limit
    );

    @Select("<script>" +
            "SELECT COUNT(*) FROM submission_record sr " +
            "WHERE sr.user_id = #{userId} AND sr.submit_count > 0 " +
            "<if test='projectId != null'>" +
            "  AND sr.project_id = #{projectId} " +
            "</if>" +
            "</script>")
    Long countHistory(@Param("userId") Long userId, @Param("projectId") Long projectId);

    @Insert("INSERT INTO submission_record(project_id, user_id, description, status, submit_count, " +
            "file_path, file_hash, file_size, file_original_name, " +
            "ppt_path, ppt_hash, ppt_size, ppt_original_name, " +
            "reviewer_id, final_score, review_comment, reviewed_at, create_time, update_time) " +
            "VALUES(#{projectId}, #{userId}, #{description}, #{status}, #{submitCount}, " +
            "#{filePath}, #{fileHash}, #{fileSize}, #{fileOriginalName}, " +
            "#{pptPath}, #{pptHash}, #{pptSize}, #{pptOriginalName}, " +
            "#{reviewerId}, #{finalScore}, #{reviewComment}, #{reviewedAt}, #{createTime}, #{updateTime})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(SubmissionRecord record);

    @Update("UPDATE submission_record SET " +
            "description = #{description}, " +
            "status = #{status}, " +
            "submit_count = #{submitCount}, " +
            "file_path = #{filePath}, " +
            "file_hash = #{fileHash}, " +
            "file_size = #{fileSize}, " +
            "file_original_name = #{fileOriginalName}, " +
            "ppt_path = #{pptPath}, " +
            "ppt_hash = #{pptHash}, " +
            "ppt_size = #{pptSize}, " +
            "ppt_original_name = #{pptOriginalName}, " +
            "reviewer_id = #{reviewerId}, " +
            "final_score = #{finalScore}, " +
            "review_comment = #{reviewComment}, " +
            "reviewed_at = #{reviewedAt}, " +
            "update_time = #{updateTime} " +
            "WHERE id = #{id}")
    int updateById(SubmissionRecord record);
}
