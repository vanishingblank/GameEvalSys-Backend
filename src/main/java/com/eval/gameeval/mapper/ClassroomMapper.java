package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.Classroom;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ClassroomMapper {
    @Select("""
            <script>
            SELECT id, owner_id AS ownerId, name FROM classroom
            WHERE (#{superAdmin} OR owner_id = #{teacherId})
            <if test="ids != null">
                AND id IN
                <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </if>
            ORDER BY id
            <if test="lock">LOCK IN SHARE MODE</if>
            </script>
            """)
    List<Classroom> selectVisible(@Param("teacherId") Long teacherId, @Param("superAdmin") boolean superAdmin,
                                  @Param("ids") Collection<Long> ids, @Param("lock") boolean lock);

    @Select("""
            SELECT id, owner_id AS ownerId, name FROM classroom
            WHERE id = #{id} AND (#{superAdmin} OR owner_id = #{teacherId})
            FOR UPDATE
            """)
    Classroom lockVisibleForUpdate(@Param("id") Long id, @Param("teacherId") Long teacherId,
                                   @Param("superAdmin") boolean superAdmin);

    @Select("""
            <script>
            SELECT m.classroom_id AS classroomId, u.id AS userId, u.username, u.name,
                   (u.is_deleted = 0 AND COALESCE(u.is_enabled, 0) = 1 AND BINARY u.role = 'normal') AS available
            FROM classroom_member m
            JOIN sys_user u ON u.id = m.user_id
            WHERE m.classroom_id IN
                <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY m.classroom_id, u.id
            <if test="lock">LOCK IN SHARE MODE</if>
            </script>
            """)
    List<RosterMember> selectMembers(@Param("ids") Collection<Long> classroomIds, @Param("lock") boolean lock);

    @Select("""
            <script>
            SELECT id, username
            FROM sys_user
            WHERE is_deleted = 0 AND is_enabled = 1 AND BINARY role = 'normal'
              AND username IN
                <foreach collection="usernames" item="username" open="(" separator="," close=")">#{username}</foreach>
            ORDER BY id
            LOCK IN SHARE MODE
            </script>
            """)
    List<MatchedStudent> lockEnabledStudentsByUsernames(@Param("usernames") Collection<String> usernames);

    @Insert("INSERT INTO classroom (owner_id, name) VALUES (#{ownerId}, #{name})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertClassroom(Classroom classroom);

    @Update("UPDATE classroom SET name = #{name} WHERE id = #{id}")
    int rename(@Param("id") Long classroomId, @Param("name") String name);

    @Delete("DELETE FROM classroom_member WHERE classroom_id = #{id}")
    int deleteMembers(@Param("id") Long classroomId);

    @Insert("""
            <script>
            INSERT INTO classroom_member (classroom_id, user_id) VALUES
            <foreach collection="userIds" item="userId" separator=",">(#{classroomId}, #{userId})</foreach>
            </script>
            """)
    int insertMembers(@Param("classroomId") Long classroomId, @Param("userIds") List<Long> userIds);

    record RosterMember(long classroomId, long userId, String username, String name, boolean available) {}

    record MatchedStudent(Long id, String username) {}
}
