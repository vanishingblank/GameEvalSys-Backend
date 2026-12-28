package com.eval.gameeval.mapper;

import com.eval.gameeval.models.entity.Project;
import com.eval.gameeval.models.entity.ScoringScope;
import org.apache.ibatis.annotations.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface ProjectMapper {
    // 始终以 project_scorer 为前提。名单缺行时两个条件均不成立，不能被当作仅评审。
    String SCORING_SCOPE = """
            SELECT p.id AS projectId, ps.user_id IS NOT NULL AS assigned,
                   pr.project_id IS NOT NULL AS peer,
                   ps.user_id IS NOT NULL AND (pr.project_id IS NULL OR
                      pm.group_info_id IS NOT NULL OR COALESCE(pm.review_only, 0) = 1)
                      AND (p.is_enabled = 1 OR cp.project_id IS NULL) AS eligible,
                   pm.group_info_id AS ownGroupId, cp.project_id IS NOT NULL AS classroom
            FROM project p
            LEFT JOIN project_scorer ps ON ps.project_id = p.id AND ps.user_id = #{userId}
            LEFT JOIN project_peer_roster pr ON pr.project_id = p.id
            LEFT JOIN project_peer_member pm ON pm.project_id = pr.project_id AND pm.user_id = ps.user_id
            LEFT JOIN classroom_project cp ON cp.project_id = p.id
            WHERE p.is_deleted = 0
            """;

    /** 评分事务首条 SQL。与名单和项目编辑的项目排他锁互斥，等待后读取当前授权。 */
    @Select(SCORING_SCOPE + " AND p.id = #{projectId} LOCK IN SHARE MODE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    ScoringScope lockScoringScope(@Param("projectId") Long projectId, @Param("userId") Long userId);

    @Select(SCORING_SCOPE + " AND p.id = #{projectId}")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    ScoringScope selectScoringScope(@Param("projectId") Long projectId, @Param("userId") Long userId);

    @Select(SCORING_SCOPE + " AND ps.user_id IS NOT NULL")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    List<ScoringScope> selectAssignedScopes(@Param("userId") Long userId);

    // ========== 查询 ==========
    @Select("SELECT id, name, description, start_date AS startDate, end_date AS endDate, " +
            "status, is_enabled AS isEnabled, standard_id AS standardId, " +
            "malicious_rule_type AS maliciousRuleType, malicious_score_lower AS maliciousScoreLower, malicious_score_upper AS maliciousScoreUpper, " +
            "allow_submission AS allowSubmission, submission_start_date AS submissionStartDate, submission_end_date AS submissionEndDate, " +
            "submission_file_types AS submissionFileTypes, submission_ppt_types AS submissionPptTypes, " +
            "submission_ppt_mode AS submissionPptMode, " +
            "submission_max_size AS submissionMaxSize, submission_ppt_max_size AS submissionPptMaxSize, " +
            "submission_required AS submissionRequired, enable_ai_scoring AS enableAiScoring, enable_resubmit AS enableResubmit, " +
            "creator_id AS creatorId, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM project WHERE id = #{id} AND is_deleted = 0")
    Project selectById(@Param("id") Long id);

    @Select("SELECT id FROM project " +
            "WHERE status <> CASE " +
            "  WHEN #{now} < start_date THEN 'not_started' " +
            "  WHEN #{now} > end_date THEN 'ended' " +
            "  ELSE 'ongoing' " +
            "END " +
            "AND is_deleted = 0")
    List<Long> selectStatusMismatchProjectIds(@Param("now") LocalDateTime now);

    @Select("SELECT id FROM project WHERE is_deleted = 0 ORDER BY id")
    List<Long> selectAllActiveProjectIds();

    /**
     * 锁定未逻辑删除的项目行（{@code SELECT ... FOR UPDATE}），用于同项目统计摘要重建串行化。
     *
     * <p>返回 {@code null} 表示项目不存在或已逻辑删除（不会匹配到项目行），调用方应跳过重建，
     * 与既有 {@link #selectById(Long)} 为 {@code null} 时的语义一致。注意：返回 {@code null} 并不代表
     * 本次锁定读未持有任何锁——REPEATABLE READ 下唯一索引等值查询未命中时仍可能持有间隙锁直到事务结束。</p>
     *
     * <p>注意：该查询会持有项目行排他锁直到所在事务提交/回滚。统计摘要重建必须把它作为
     * 事务内第一条 SQL：锁等待结束后再执行普通一致性读，可保证读取快照建立在获得锁之后
     * （REPEATABLE READ 下普通 SELECT 才创建 read view，锁定读不会），从而看到所有在此前已提交的评分写入。</p>
     */
    @Select("SELECT id FROM project WHERE id = #{id} AND is_deleted = 0 FOR UPDATE")
    Long lockProjectByIdForUpdate(@Param("id") Long id);

    @Select("<script>" +
            "SELECT id, name, description, start_date AS startDate, end_date AS endDate, " +
            "status, is_enabled AS isEnabled, standard_id AS standardId, " +
            "malicious_rule_type AS maliciousRuleType, malicious_score_lower AS maliciousScoreLower, malicious_score_upper AS maliciousScoreUpper, " +
            "allow_submission AS allowSubmission, submission_start_date AS submissionStartDate, submission_end_date AS submissionEndDate, " +
            "submission_file_types AS submissionFileTypes, submission_ppt_types AS submissionPptTypes, " +
            "submission_ppt_mode AS submissionPptMode, " +
            "submission_max_size AS submissionMaxSize, submission_ppt_max_size AS submissionPptMaxSize, " +
            "submission_required AS submissionRequired, enable_ai_scoring AS enableAiScoring, enable_resubmit AS enableResubmit, " +
            "creator_id AS creatorId, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM project " +
            "WHERE 1=1 AND is_deleted = 0 " +
            "<if test='classroomOwner != null'> AND (creator_id = #{classroomOwner} OR NOT EXISTS " +
            "(SELECT 1 FROM classroom_project cp WHERE cp.project_id = project.id)) </if> " +
            "<if test='status != null and status != \"\"'>" +
            "  AND status = #{status} " +
            "</if>" +
            "<if test='isEnabled != null'>" +
            "  AND is_enabled = #{isEnabled} " +
            "</if>" +
            "<if test='keyWords != null and keyWords != \"\"'>" +
            "  AND (name LIKE CONCAT('%', #{keyWords}, '%') OR description LIKE CONCAT('%', #{keyWords}, '%')) " +
            "</if>" +
            "ORDER BY create_time DESC " +
            "LIMIT #{offset}, #{limit}" +
            "</script>")
    List<Project> selectPage(
            @Param("offset") int offset,
            @Param("limit") int limit,
            @Param("status") String status,
            @Param("isEnabled") Boolean isEnabled,
            @Param("keyWords") String keyWords,
            @Param("classroomOwner") Long classroomOwner
    );

    @Select("<script>" +
            "SELECT COUNT(*) FROM project " +
            "WHERE 1=1 AND is_deleted = 0 " +
            "<if test='classroomOwner != null'> AND (creator_id = #{classroomOwner} OR NOT EXISTS " +
            "(SELECT 1 FROM classroom_project cp WHERE cp.project_id = project.id)) </if> " +
            "<if test='status != null and status != \"\"'>" +
            "  AND status = #{status} " +
            "</if>" +
            "<if test='isEnabled != null'>" +
            "  AND is_enabled = #{isEnabled} " +
            "</if>" +
            "<if test='keyWords != null and keyWords != \"\"'>" +
            "  AND (name LIKE CONCAT('%', #{keyWords}, '%') OR description LIKE CONCAT('%', #{keyWords}, '%')) " +
            "</if>" +
            "</script>")
    Long countTotal(@Param("status") String status, @Param("isEnabled") Boolean isEnabled,
                    @Param("keyWords") String keyWords, @Param("classroomOwner") Long classroomOwner);

    @Select("SELECT id, name, description, start_date AS startDate, end_date AS endDate, " +
            "status, is_enabled AS isEnabled, standard_id AS standardId, " +
            "malicious_rule_type AS maliciousRuleType, malicious_score_lower AS maliciousScoreLower, malicious_score_upper AS maliciousScoreUpper, " +
            "allow_submission AS allowSubmission, submission_start_date AS submissionStartDate, submission_end_date AS submissionEndDate, " +
            "submission_file_types AS submissionFileTypes, submission_ppt_types AS submissionPptTypes, " +
            "submission_ppt_mode AS submissionPptMode, " +
            "submission_max_size AS submissionMaxSize, submission_ppt_max_size AS submissionPptMaxSize, " +
            "submission_required AS submissionRequired, enable_ai_scoring AS enableAiScoring, enable_resubmit AS enableResubmit, " +
            "creator_id AS creatorId, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM project " +
            "WHERE id IN (" +
            "  SELECT DISTINCT project_id FROM project_scorer WHERE user_id = #{userId}" +
            ") " +
            "AND is_deleted = 0 " +
            "ORDER BY create_time DESC")
    List<Project> selectByScorerId(@Param("userId") Long userId);

    @Select("<script>" +
            "SELECT id, name, description, start_date AS startDate, end_date AS endDate, " +
            "status, is_enabled AS isEnabled, standard_id AS standardId, " +
            "malicious_rule_type AS maliciousRuleType, malicious_score_lower AS maliciousScoreLower, malicious_score_upper AS maliciousScoreUpper, " +
            "allow_submission AS allowSubmission, submission_start_date AS submissionStartDate, submission_end_date AS submissionEndDate, " +
            "submission_file_types AS submissionFileTypes, submission_ppt_types AS submissionPptTypes, " +
            "submission_ppt_mode AS submissionPptMode, " +
            "submission_max_size AS submissionMaxSize, submission_ppt_max_size AS submissionPptMaxSize, " +
            "submission_required AS submissionRequired, enable_ai_scoring AS enableAiScoring, enable_resubmit AS enableResubmit, " +
            "creator_id AS creatorId, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM project " +
            "WHERE id IN (" +
            "<foreach collection='projectIds' item='id' separator=','>#{id}</foreach>" +
            ") " +
            "AND is_deleted = 0 " +
            "<if test='status != null and status != \"\"'>" +
            "  AND status = #{status} " +
            "</if>" +
            "<if test='isEnabled != null'>" +
            "  AND is_enabled = #{isEnabled} " +
            "</if>" +
            "<if test='keyWords != null and keyWords != \"\"'>" +
            "  AND (name LIKE CONCAT('%', #{keyWords}, '%') OR description LIKE CONCAT('%', #{keyWords}, '%')) " +
            "</if>" +
            "ORDER BY create_time DESC " +
            "LIMIT #{offset}, #{limit}" +
            "</script>")
    List<Project> selectPageByProjectIds(
            @Param("projectIds") List<Long> projectIds,
            @Param("offset") int offset,
            @Param("limit") int limit,
            @Param("status") String status,
            @Param("isEnabled") Boolean isEnabled,
            @Param("keyWords") String keyWords
    );

    @Select("<script>" +
            "SELECT COUNT(*) FROM project p WHERE p.id IN (" +
            "<foreach collection='projectIds' item='id' separator=','>#{id}</foreach>) " +
            "AND p.is_deleted = 0 " +
            "<if test='status != null and status != \"\"'>" +
            "  AND p.status = #{status} " +
            "</if>" +
            "<if test='isEnabled != null'>" +
            "  AND p.is_enabled = #{isEnabled} " +
            "</if>" +
            "<if test='keyWords != null and keyWords != \"\"'>" +
            "  AND (p.name LIKE CONCAT('%', #{keyWords}, '%') OR p.description LIKE CONCAT('%', #{keyWords}, '%')) " +
            "</if>" +
            "</script>")
    Long countByProjectIds(@Param("projectIds") List<Long> projectIds, @Param("status") String status, @Param("isEnabled") Boolean isEnabled, @Param("keyWords") String keyWords);

    @Select("SELECT id, name, description, start_date AS startDate, end_date AS endDate, " +
            "status, is_enabled AS isEnabled, standard_id AS standardId, " +
            "malicious_rule_type AS maliciousRuleType, malicious_score_lower AS maliciousScoreLower, malicious_score_upper AS maliciousScoreUpper, " +
            "allow_submission AS allowSubmission, submission_start_date AS submissionStartDate, submission_end_date AS submissionEndDate, " +
            "submission_file_types AS submissionFileTypes, submission_ppt_types AS submissionPptTypes, " +
            "submission_ppt_mode AS submissionPptMode, " +
            "submission_max_size AS submissionMaxSize, submission_ppt_max_size AS submissionPptMaxSize, " +
            "submission_required AS submissionRequired, enable_ai_scoring AS enableAiScoring, enable_resubmit AS enableResubmit, " +
            "creator_id AS creatorId, " +
            "create_time AS createTime, update_time AS updateTime " +
            "FROM project " +
            "WHERE is_deleted = 0 AND is_enabled = 1 AND allow_submission = 1 " +
            "AND (NOT EXISTS (SELECT 1 FROM classroom_project cp WHERE cp.project_id = project.id) " +
            "OR EXISTS (SELECT 1 FROM classroom_project_student cs WHERE cs.project_id = project.id AND cs.user_id = #{userId})) " +
            "ORDER BY COALESCE(submission_end_date, end_date) ASC, create_time DESC")
    List<Project> selectSubmissionEnabledProjects(@Param("userId") Long userId);

    @Select("SELECT " +
            "  COUNT(*) AS totalProjects, " +
            "  COALESCE(SUM(CASE WHEN status = 'not_started' THEN 1 ELSE 0 END), 0) AS notStartedProjects, " +
            "  COALESCE(SUM(CASE WHEN status = 'ongoing' THEN 1 ELSE 0 END), 0) AS ongoingProjects, " +
            "  COALESCE(SUM(CASE WHEN status = 'ended' THEN 1 ELSE 0 END), 0) AS endedProjects " +
            "FROM project WHERE is_deleted = 0")
    Map<String, Object> selectProjectOverview();

    /**
     * 查询用户打分概览统计
     */
    @Select("""
            SELECT COUNT(*) AS totalProjects,
                   COALESCE(SUM(progress.status = 'ongoing'), 0) AS ongoingProjects,
                   COALESCE(SUM(progress.targets > 0 AND progress.scored = progress.targets), 0) AS completedProjects,
                   COALESCE(SUM(progress.targets = 0 OR progress.scored < progress.targets), 0) AS pendingProjects
            FROM (
                SELECT p.id, p.status, COUNT(pg.id) AS targets, COUNT(sr.id) AS scored
                FROM (
            """ + SCORING_SCOPE + """
                ) scope
                JOIN project p ON p.id = scope.projectId
                LEFT JOIN project_group pg ON pg.project_id = p.id
                    AND (scope.ownGroupId IS NULL OR pg.group_info_id <> scope.ownGroupId)
                LEFT JOIN scoring_record sr ON sr.project_id = p.id AND sr.group_info_id = pg.group_info_id
                    AND sr.user_id = #{userId}
                WHERE scope.eligible = 1
                GROUP BY p.id, p.status
            ) progress
            """)
    Map<String, Object> selectScoringOverviewByUserId(@Param("userId") Long userId);

    /**
     * 统计某天之前的累计项目总数（用于构建累计趋势基线）
     */
    @Select("SELECT COUNT(*) FROM project WHERE create_time < #{startTime} AND is_deleted = 0")
    Long countProjectsBefore(@Param("startTime") LocalDateTime startTime);

    /**
     * 查询时间段内每日新增项目数
     */
    @Select("SELECT DATE(create_time) AS statDate, COUNT(*) AS cnt " +
            "FROM project " +
            "WHERE create_time >= #{startTime} AND create_time < #{endTime} AND is_deleted = 0 " +
            "GROUP BY DATE(create_time)")
    List<Map<String, Object>> selectDailyProjectCount(
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime
    );

    /**
     * 查询时间段内每日新增评分数
     */
    @Select("SELECT DATE(create_time) AS statDate, COUNT(*) AS cnt " +
            "FROM scoring_record " +
            "WHERE create_time >= #{startTime} AND create_time < #{endTime} " +
            "GROUP BY DATE(create_time)")
    List<Map<String, Object>> selectDailyScoreCount(
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime
    );

    /**
     * 查询时间段内每日平均得分
     */
    @Select("SELECT DATE(create_time) AS statDate, COALESCE(AVG(total_score), 0) AS avgScore " +
            "FROM scoring_record " +
            "WHERE create_time >= #{startTime} AND create_time < #{endTime} " +
            "GROUP BY DATE(create_time)")
    List<Map<String, Object>> selectDailyAverageScore(
            @Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime
    );

    // ========== 插入 ==========
    @Insert("INSERT INTO project(name, description, start_date, end_date, status, is_enabled, is_deleted, " +
            "standard_id, malicious_rule_type, malicious_score_lower, malicious_score_upper, " +
            "allow_submission, submission_start_date, submission_end_date, submission_file_types, submission_ppt_types, " +
            "submission_ppt_mode, " +
            "submission_max_size, submission_ppt_max_size, submission_required, enable_ai_scoring, enable_resubmit, " +
            "creator_id, create_time, update_time) " +
            "VALUES(#{name}, #{description}, #{startDate}, #{endDate}, #{status}, #{isEnabled}, 0, " +
            "#{standardId}, #{maliciousRuleType}, #{maliciousScoreLower}, #{maliciousScoreUpper}, " +
            "#{allowSubmission}, #{submissionStartDate}, #{submissionEndDate}, #{submissionFileTypes}, #{submissionPptTypes}, " +
            "#{submissionPptMode}, " +
            "#{submissionMaxSize}, #{submissionPptMaxSize}, #{submissionRequired}, #{enableAiScoring}, #{enableResubmit}, " +
            "#{creatorId}, #{createTime}, #{updateTime})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Project project);

    // ========== 更新 ==========
    @Update("UPDATE project " +
            "SET name = #{name}, " +
            "    description = #{description}, " +
            "    start_date = #{startDate}, " +
            "    end_date = #{endDate}, " +
            "    status = #{status}, " +
            "    is_enabled = #{isEnabled}, " +
            "    standard_id = #{standardId}, " +
            "    malicious_rule_type = #{maliciousRuleType}, " +
            "    malicious_score_lower = #{maliciousScoreLower}, " +
            "    malicious_score_upper = #{maliciousScoreUpper}, " +
            "    allow_submission = #{allowSubmission}, " +
            "    submission_start_date = #{submissionStartDate}, " +
            "    submission_end_date = #{submissionEndDate}, " +
            "    submission_file_types = #{submissionFileTypes}, " +
            "    submission_ppt_types = #{submissionPptTypes}, " +
            "    submission_ppt_mode = #{submissionPptMode}, " +
            "    submission_max_size = #{submissionMaxSize}, " +
            "    submission_ppt_max_size = #{submissionPptMaxSize}, " +
            "    submission_required = #{submissionRequired}, " +
            "    enable_ai_scoring = #{enableAiScoring}, " +
            "    enable_resubmit = #{enableResubmit}, " +
            "    update_time = #{updateTime} " +
            "WHERE id = #{id} AND is_deleted = 0")
    int updateById(Project project);

    @Update("UPDATE project SET status = 'ended', update_time = #{updateTime} WHERE id = #{id} AND is_deleted = 0")
    int endProject(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);

    @Update("UPDATE project " +
            "SET status = CASE " +
            "  WHEN #{now} < start_date THEN 'not_started' " +
            "  WHEN #{now} > end_date THEN 'ended' " +
            "  ELSE 'ongoing' " +
            "END, " +
            "update_time = #{now} " +
            "WHERE status <> CASE " +
            "  WHEN #{now} < start_date THEN 'not_started' " +
            "  WHEN #{now} > end_date THEN 'ended' " +
            "  ELSE 'ongoing' " +
            "END " +
            "AND is_deleted = 0")
    int syncStatusByNow(@Param("now") LocalDateTime now);

    // ========== 删除 ==========
    @Update("UPDATE project SET is_deleted = 1, is_enabled = 0, update_time = #{updateTime} WHERE id = #{id} AND is_deleted = 0")
    int deleteById(@Param("id") Long id, @Param("updateTime") LocalDateTime updateTime);
}
