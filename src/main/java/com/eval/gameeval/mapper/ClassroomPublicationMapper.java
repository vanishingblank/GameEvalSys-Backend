package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.ClassroomProjectAccess;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface ClassroomPublicationMapper {
    @Insert("""
            INSERT INTO classroom_project_publication(teacher_id, publication_key) VALUES(#{teacherId}, #{publicationKey})
            ON DUPLICATE KEY UPDATE publication_key = publication_key
            """)
    void reservePublication(@Param("teacherId") Long teacherId, @Param("publicationKey") String publicationKey);

    @Select("""
            SELECT creation_response FROM classroom_project_publication
             WHERE teacher_id = #{teacherId} AND publication_key = #{publicationKey} FOR UPDATE
            """)
    String selectPublicationResponseForUpdate(@Param("teacherId") Long teacherId,
                                             @Param("publicationKey") String publicationKey);

    @Update("""
            UPDATE classroom_project_publication SET project_id = #{projectId}, creation_response = #{response}
             WHERE teacher_id = #{teacherId} AND publication_key = #{publicationKey}
            """)
    void completePublication(@Param("teacherId") Long teacherId, @Param("publicationKey") String publicationKey,
                             @Param("projectId") Long projectId, @Param("response") String response);

    @Insert("INSERT INTO classroom_project(project_id, scoring_mode) VALUES(#{projectId}, #{mode})")
    void insertPublication(@Param("projectId") Long projectId, @Param("mode") String mode);

    @Insert("""
            <script>
            INSERT INTO classroom_project_student(project_id,user_id,group_info_id) VALUES
            <foreach collection="userIds" item="userId" separator=",">
                (#{projectId}, #{userId}, #{groupId})
            </foreach>
            </script>
            """)
    void insertStudents(@Param("projectId") Long projectId, @Param("groupId") Long groupId,
                        @Param("userIds") List<Long> userIds);

    @Select("""
            SELECT p.creator_id AS teacherId, cp.scoring_mode AS scoringMode
              FROM classroom_project cp JOIN project p ON p.id = cp.project_id
             WHERE cp.project_id = #{projectId} AND p.is_deleted = 0
            """)
    ClassroomProjectAccess selectAccess(@Param("projectId") Long projectId);

    @Select("""
            SELECT NOT EXISTS (SELECT 1 FROM classroom_project WHERE project_id = #{projectId})
                OR EXISTS (SELECT 1 FROM classroom_project_student WHERE project_id = #{projectId} AND user_id = #{userId})
            """)
    boolean canSubmit(@Param("projectId") Long projectId, @Param("userId") Long userId);

    @Select("SELECT EXISTS (SELECT 1 FROM classroom_project_student WHERE group_info_id = #{groupId})")
    boolean isClassroomTeam(@Param("groupId") Long groupId);
}
