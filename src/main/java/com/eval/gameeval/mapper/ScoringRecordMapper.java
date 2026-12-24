package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.ScoringRecord;
import org.apache.ibatis.annotations.*;


import java.util.List;
import java.util.Map;

@Mapper
public interface ScoringRecordMapper {

    // ========== 查询 ==========
    @Select("SELECT id, project_id AS projectId, group_info_id AS groupInfoId, user_id AS userId, " +
            "total_score AS totalScore, is_malicious AS isMalicious, create_time AS createTime, update_time AS updateTime " +
            "FROM scoring_record WHERE id = #{id}")
    ScoringRecord selectById(@Param("id") Long id);

    @Select("SELECT id, project_id AS projectId, group_info_id AS groupInfoId, user_id AS userId, " +
            "total_score AS totalScore, is_malicious AS isMalicious, create_time AS createTime, update_time AS updateTime " +
            "FROM scoring_record WHERE project_id = #{projectId} ORDER BY create_time DESC")
    List<ScoringRecord> selectByProjectId(@Param("projectId") Long projectId);

    @Select("SELECT id, project_id AS projectId, group_info_id AS groupInfoId, user_id AS userId, " +
            "total_score AS totalScore, is_malicious AS isMalicious, create_time AS createTime, update_time AS updateTime " +
            "FROM scoring_record " +
            "WHERE project_id = #{projectId} AND group_info_id = #{groupInfoId} AND user_id = #{userId} " +
            "LIMIT 1")
    ScoringRecord selectByUniqueKey(
            @Param("projectId") Long projectId,
            @Param("groupInfoId") Long groupInfoId,
            @Param("userId") Long userId
    );

    /**
     * 锁定读：按唯一键查询评分主记录（读取最新已提交版本，不受 REPEATABLE READ 快照影响）。
     *
     * <p>与 {@link #lockProjectGroupForUpdate} 配合，保证同一评分用户对同一项目-小组的
     * 首次提交/修改被串行化：后到事务等待行锁释放后能读到先到事务已提交的记录，从而转为修改。</p>
     */
    @Select("SELECT id, project_id AS projectId, group_info_id AS groupInfoId, user_id AS userId, " +
            "total_score AS totalScore, is_malicious AS isMalicious, create_time AS createTime, update_time AS updateTime " +
            "FROM scoring_record " +
            "WHERE project_id = #{projectId} AND group_info_id = #{groupInfoId} AND user_id = #{userId} " +
            "FOR UPDATE")
    ScoringRecord selectByUniqueKeyForUpdate(
            @Param("projectId") Long projectId,
            @Param("groupInfoId") Long groupInfoId,
            @Param("userId") Long userId
    );

    /**
     * 锁定项目-小组关联行，用于串行化同一项目下同一小组的所有评分写入（首次提交与修改）。
     *
     * <p>锁顺序：先锁 project_group 行，再锁/写 scoring_record 与其明细，避免首次提交时
     * InnoDB 唯一索引 gap lock 互等造成死锁；不同小组、不同项目之间互不阻塞。</p>
     *
     * @return 关联记录 ID；关联不存在时返回 null
     */
    @Select("SELECT id FROM project_group WHERE project_id = #{projectId} AND group_info_id = #{groupInfoId} FOR UPDATE")
    Long lockProjectGroupForUpdate(
            @Param("projectId") Long projectId,
            @Param("groupInfoId") Long groupInfoId
    );

    /**
     * 锁定读：查询指定项目-小组下所有评分记录的总分（读取最新已提交数据），
     * 用于 AUTO 规则事务内重算当前记录的恶意标记。
     */
    @Select("SELECT id AS recordId, user_id AS userId, total_score AS totalScore, is_malicious AS isMalicious, " +
            "create_time AS scoreTime " +
            "FROM scoring_record WHERE project_id = #{projectId} AND group_info_id = #{groupId} " +
            "ORDER BY user_id ASC FOR UPDATE")
    List<Map<String, Object>> selectGroupScoresForUpdate(
            @Param("projectId") Long projectId,
            @Param("groupId") Long groupId
    );

    @Select("<script>" +
            "SELECT id, project_id AS projectId, group_info_id AS groupInfoId, user_id AS userId, " +
            "total_score AS totalScore, is_malicious AS isMalicious, create_time AS createTime, update_time AS updateTime " +
            "FROM scoring_record " +
            "WHERE project_id = #{projectId} AND user_id = #{userId} " +
            "<if test='ownGroupId != null'> AND group_info_id != #{ownGroupId} </if>" +
            "<if test='isMalicious != null'>" +
            "  AND is_malicious = #{isMalicious} " +
            "</if>" +
            "ORDER BY update_time DESC " +
            "LIMIT #{offset}, #{limit}" +
            "</script>")
    List<ScoringRecord> selectPageByProjectAndUser(
            @Param("projectId") Long projectId,
            @Param("userId") Long userId,
            @Param("offset") int offset,
            @Param("limit") int limit,
            @Param("isMalicious") Integer isMalicious, @Param("ownGroupId") Long ownGroupId
    );

    @Select("<script>" +
            "SELECT COUNT(*) FROM scoring_record " +
            "WHERE project_id = #{projectId} AND user_id = #{userId} " +
            "<if test='ownGroupId != null'> AND group_info_id != #{ownGroupId} </if>" +
            "<if test='isMalicious != null'>" +
            "  AND is_malicious = #{isMalicious} " +
            "</if>" +
            "</script>")
    Long countByProjectAndUser(@Param("projectId") Long projectId,
                               @Param("userId") Long userId,
                               @Param("isMalicious") Integer isMalicious, @Param("ownGroupId") Long ownGroupId);

    /**
     * 查询小组平均分
     */
    @Select("SELECT " +
            "  pgi.id AS groupId, " +
            "  pgi.name AS groupName, " +
            "  AVG(sr.total_score) AS averageScore " +
            "FROM scoring_record sr " +
            "JOIN project_group_info pgi ON sr.group_info_id = pgi.id " +
            "WHERE sr.project_id = #{projectId} " +
            "GROUP BY pgi.id, pgi.name " +
            "ORDER BY averageScore DESC")
    List<Map<String, Object>> selectGroupAverage(@Param("projectId") Long projectId);

    /**
     * 查询指标平均分
     */
    @Select("SELECT " +
            "  si.id AS indicatorId, " +
            "  si.name AS indicatorName, " +
            "  AVG(srd.score) AS averageScore " +
            "FROM scoring_record_detail srd " +
            "JOIN scoring_indicator si ON srd.indicator_id = si.id " +
            "JOIN scoring_record sr ON srd.record_id = sr.id " +
            "WHERE sr.project_id = #{projectId} " +
            "GROUP BY si.id, si.name " +
            "ORDER BY averageScore DESC")
    List<Map<String, Object>> selectIndicatorAverage(@Param("projectId") Long projectId);

    /**
     * 查询项目下所有小组原始总分明细，用于服务层做标准化与异常检测
     */
    @Select("SELECT " +
            "  sr.id AS recordId, " +
            "  pgi.id AS groupId, " +
            "  pgi.name AS groupName, " +
            "  sr.user_id AS userId, " +
            "  sr.total_score AS totalScore, " +
            "  sr.is_malicious AS isMalicious, " +
            "  sr.create_time AS scoreTime " +
            "FROM scoring_record sr " +
            "JOIN project_group_info pgi ON sr.group_info_id = pgi.id " +
            "WHERE sr.project_id = #{projectId} " +
            "ORDER BY pgi.id ASC, sr.user_id ASC")
    List<Map<String, Object>> selectGroupScoreDetails(@Param("projectId") Long projectId);

    @Select("SELECT " +
            "  sr.id AS recordId, " +
            "  pgi.id AS groupId, " +
            "  pgi.name AS groupName, " +
            "  sr.user_id AS userId, " +
            "  sr.total_score AS totalScore, " +
            "  sr.is_malicious AS isMalicious, " +
            "  sr.create_time AS scoreTime " +
            "FROM scoring_record sr " +
            "JOIN project_group_info pgi ON sr.group_info_id = pgi.id " +
            "WHERE sr.project_id = #{projectId} AND sr.group_info_id = #{groupId} " +
            "ORDER BY sr.user_id ASC")
    List<Map<String, Object>> selectGroupScoreDetailsByProjectAndGroup(@Param("projectId") Long projectId,
                                                                        @Param("groupId") Long groupId);

    /**
     * 查询项目下所有指标原始分明细，用于服务层做标准化与异常检测
     */
    @Select("SELECT " +
            "  si.id AS indicatorId, " +
            "  si.name AS indicatorName, " +
            "  sr.group_info_id AS groupId, " +
            "  sr.user_id AS userId, " +
            "  sr.is_malicious AS isMalicious, " +
            "  srd.score AS score " +
            "FROM scoring_record_detail srd " +
            "JOIN scoring_record sr ON srd.record_id = sr.id " +
            "JOIN scoring_indicator si ON srd.indicator_id = si.id " +
            "WHERE sr.project_id = #{projectId} " +
            "ORDER BY si.id ASC, sr.user_id ASC, sr.group_info_id ASC")
    List<Map<String, Object>> selectIndicatorScoreDetails(@Param("projectId") Long projectId);


    /**
     * 查询打分用户分布
     */
    @Select("SELECT " +
            "  u.id AS userId, " +
            "  u.name AS userName, " +
            "  MIN(sr.total_score) AS minScore, " +
            "  MAX(sr.total_score) AS maxScore, " +
            "  COUNT(*) AS count " +
            "FROM scoring_record sr " +
            "JOIN sys_user u ON sr.user_id = u.id " +
            "WHERE sr.project_id = #{projectId} " +
            "GROUP BY u.id, u.name " +
            "ORDER BY u.id")
    List<Map<String, Object>> selectScorerDistribution(@Param("projectId") Long projectId);

    /**
     * 查询项目内指定小组的各指标平均分
     */
    @Select("SELECT " +
            "  si.id AS indicatorId, " +
            "  si.name AS indicatorName, " +
            "  AVG(srd.score) AS averageScore " +
            "FROM scoring_record sr " +
            "JOIN scoring_record_detail srd ON sr.id = srd.record_id " +
            "JOIN scoring_indicator si ON srd.indicator_id = si.id " +
            "WHERE sr.project_id = #{projectId} AND sr.group_info_id = #{groupId} " +
            "GROUP BY si.id, si.name " +
            "ORDER BY si.id ASC")
    List<Map<String, Object>> selectIndicatorAverageByProjectAndGroup(
            @Param("projectId") Long projectId,
            @Param("groupId") Long groupId
    );

    // ========== 插入 ==========
    @Insert("INSERT INTO scoring_record(project_id, group_info_id, user_id, total_score, is_malicious, create_time, update_time) " +
            "VALUES(#{projectId}, #{groupInfoId}, #{userId}, #{totalScore}, #{isMalicious}, #{createTime}, #{updateTime})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ScoringRecord record);

    // ========== 更新 ==========
    @Update("UPDATE scoring_record " +
            "SET total_score = #{totalScore}, is_malicious = #{isMalicious}, update_time = #{updateTime} " +
            "WHERE id = #{id}")
    int updateById(ScoringRecord record);

    @Update("UPDATE scoring_record SET is_malicious = 0 WHERE project_id = #{projectId}")
    int clearMaliciousFlagByProjectId(@Param("projectId") Long projectId);

    @Update("UPDATE scoring_record SET is_malicious = 0 WHERE project_id = #{projectId} AND group_info_id = #{groupId}")
    int clearMaliciousFlagByProjectAndGroup(@Param("projectId") Long projectId, @Param("groupId") Long groupId);

    @Update("<script>" +
            "UPDATE scoring_record SET is_malicious = 1 WHERE id IN " +
            "<foreach collection='recordIds' item='recordId' open='(' separator=',' close=')'>" +
            "  #{recordId}" +
            "</foreach>" +
            "</script>")
    int markMaliciousByRecordIds(@Param("recordIds") List<Long> recordIds);

    @Update("UPDATE scoring_record " +
            "SET is_malicious = CASE WHEN total_score < #{lower} OR total_score > #{upper} THEN 1 ELSE 0 END " +
            "WHERE project_id = #{projectId}")
    int markMaliciousByThreshold(@Param("projectId") Long projectId,
                                 @Param("lower") java.math.BigDecimal lower,
                                 @Param("upper") java.math.BigDecimal upper);

    // ========== 删除 ==========
    @Delete("DELETE FROM scoring_record WHERE id = #{id}")
    int deleteById(@Param("id") Long id);
}
