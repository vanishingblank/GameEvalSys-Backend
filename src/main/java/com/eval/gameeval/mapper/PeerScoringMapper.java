package com.eval.gameeval.mapper;

import com.eval.gameeval.models.DTO.Project.PeerRosterRequest.PeerRosterAssignment;
import com.eval.gameeval.models.VO.PeerRosterVO.PeerRosterGroup;
import com.eval.gameeval.models.VO.PeerRosterVO.PeerRosterMember;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PeerScoringMapper {
    @Select("SELECT id FROM project WHERE id=#{projectId} AND is_deleted=0 LOCK IN SHARE MODE")
    Long lockProjectForShare(@Param("projectId") Long projectId);

    // 必须在取得项目行锁后读取当前版本，不能复用同一事务内较早的查询结果。
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    @Select("SELECT revision FROM project_peer_roster WHERE project_id=#{projectId} LOCK IN SHARE MODE")
    Long selectRevision(@Param("projectId") Long projectId);

    @Select("SELECT id FROM scoring_record WHERE project_id=#{projectId} LIMIT 1 LOCK IN SHARE MODE")
    Long selectAnyScore(@Param("projectId") Long projectId);

    @Select("""
            SELECT pg.group_info_id AS groupId, g.name
              FROM project_group pg
              JOIN project_group_info g ON g.id=pg.group_info_id AND g.is_deleted=0
             WHERE pg.project_id=#{projectId}
             ORDER BY pg.group_info_id LOCK IN SHARE MODE
            """)
    List<PeerRosterGroup> selectGroups(@Param("projectId") Long projectId);

    @Select("""
            SELECT ps.user_id AS userId, COALESCE(u.username, '') AS username, COALESCE(u.name, '已删除用户') AS name,
                   COALESCE(u.is_enabled, 0) AS available, pm.group_info_id AS groupId, COALESCE(pm.review_only, 0) AS reviewOnly
              FROM project_scorer ps
              LEFT JOIN sys_user u ON u.id=ps.user_id AND u.is_deleted=0
              LEFT JOIN project_peer_member pm ON pm.project_id=ps.project_id AND pm.user_id=ps.user_id
             WHERE ps.project_id=#{projectId}
             ORDER BY ps.user_id LOCK IN SHARE MODE
            """)
    List<PeerRosterMember> selectMembers(@Param("projectId") Long projectId);

    @Insert("""
            INSERT INTO project_peer_roster(project_id, revision) VALUES(#{projectId}, 1)
            ON DUPLICATE KEY UPDATE revision=revision+1
            """)
    void advanceRevision(@Param("projectId") Long projectId);

    @Delete("DELETE FROM project_peer_member WHERE project_id=#{projectId}")
    void deleteMembers(@Param("projectId") Long projectId);

    @Insert("""
            <script>
            INSERT INTO project_peer_member(project_id, user_id, group_info_id, review_only) VALUES
            <foreach collection="members" item="member" separator=",">
                (#{projectId}, #{member.userId}, #{member.groupId}, #{member.reviewOnly})
            </foreach>
            </script>
            """)
    void insertMembers(@Param("projectId") Long projectId, @Param("members") List<PeerRosterAssignment> members);
}
