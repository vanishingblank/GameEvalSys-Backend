package com.eval.gameeval.integration.scoring;

import com.eval.gameeval.mapper.ScoringRecordDetailMapper;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.service.IScoringRecordService;
import com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService;
import com.eval.gameeval.service.impl.ProjectStatisticsSummaryRebuildService;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.RedisBaseUtil;
import com.eval.gameeval.util.RedisKeyUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.eval.gameeval.util.ScoringRecordCacheUtil;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 评分相关真实数据库集成测试基类。
 *
 * <p>特点：</p>
 * <ul>
 *   <li>不使用测试事务（无 {@code @Transactional}）：每次评分提交都真实提交/回滚，
 *       从而可以验证事务原子性、afterCommit 回调与真实并发行为。</li>
 *   <li>每个测试方法前通过 {@code @Sql} 注入 test-fixtures（用户 1~4）与 scoring-fixtures
 *       （项目/标准/指标/小组 9001~9007）；测试后删除夹具数据并清理 Redis 测试键。</li>
 *   <li>统计汇总重算与恶意标记重算以 Mock 替换，避免异步重算写库干扰断言与清理；
 *       缓存工具与明细 Mapper 使用 Spy，默认执行真实逻辑，可按需注入故障。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(ScoringIntegrationTestConfig.class)
@Sql(scripts = {"classpath:db/test-fixtures.sql", "classpath:db/scoring-fixtures.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
public abstract class AbstractScoringIntegrationTest {

    // ===== 夹具 ID（与 src/test/resources/db/scoring-fixtures.sql 保持一致） =====
    protected static final long PROJECT_THRESHOLD = 9001L;
    protected static final long PROJECT_AUTO = 9002L;
    protected static final long PROJECT_NOT_STARTED = 9003L;
    protected static final long PROJECT_ENDED = 9004L;
    protected static final long PROJECT_NO_INDICATORS = 9005L;
    protected static final long PROJECT_FUTURE_START = 9006L;
    protected static final long PROJECT_PAST_END = 9007L;

    protected static final long GROUP_IN_PROJECT = 9001L;
    protected static final long GROUP_NOT_IN_PROJECT = 9002L;

    protected static final long SCORER_USER_ID = 3L;
    protected static final long OTHER_SCORER_USER_ID = 2L;
    protected static final long NON_SCORER_USER_ID = 4L;
    protected static final long MISSING_USER_ID = 987654L;

    protected static final long INDICATOR_1 = 9001L;
    protected static final long INDICATOR_2 = 9002L;
    protected static final long INDICATOR_3 = 9003L;

    protected static final long[] FIXTURE_PROJECT_IDS = {
            PROJECT_THRESHOLD, PROJECT_AUTO, PROJECT_NOT_STARTED, PROJECT_ENDED,
            PROJECT_NO_INDICATORS, PROJECT_FUTURE_START, PROJECT_PAST_END
    };
    protected static final long[] FIXTURE_USER_IDS = {OTHER_SCORER_USER_ID, SCORER_USER_ID, NON_SCORER_USER_ID};

    @Resource
    protected IScoringRecordService scoringRecordService;

    @Resource
    protected JdbcTemplate jdbcTemplate;

    @Resource
    protected DataSource dataSource;

    @Resource
    protected PlatformTransactionManager transactionManager;

    @Resource
    protected RedisBaseUtil redisBaseUtil;

    @Resource
    protected ScoringOverviewCacheUtil scoringOverviewCacheUtil;

    @Resource
    protected ProjectCacheUtil projectCacheUtil;

    @SpyBean
    protected ScoringRecordCacheUtil scoringRecordCacheUtil;

    @SpyBean
    protected ScoringRecordDetailMapper scoringRecordDetailMapper;

    @MockBean
    protected ProjectStatisticsSummaryRebuildService projectStatisticsSummaryRebuildService;

    @MockBean
    protected ProjectMaliciousRebuildTaskService projectMaliciousRebuildTaskService;

    protected TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUpScoringIntegrationBase() {
        resetTestDoubles();
        transactionTemplate = new TransactionTemplate(transactionManager);
        clearScoringRedisKeys();
    }

    @AfterEach
    void tearDownScoringIntegrationBase() {
        resetTestDoubles();
        clearScoringRedisKeys();
        cleanupScoringFixtures();
    }

    /**
     * 每个测试方法前重置 Spy/Mock，避免上一个测试的故障注入或 verify 记录残留。
     */
    protected void resetTestDoubles() {
        Mockito.reset(scoringRecordDetailMapper, scoringRecordCacheUtil,
                projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    // ===================== DTO 构造 =====================

    protected ScoringRecordCreateDTO.ScoreDTO score(long indicatorId, String value) {
        return new ScoringRecordCreateDTO.ScoreDTO()
                .setIndicatorId(indicatorId)
                .setScore(new BigDecimal(value));
    }

    protected ScoringRecordCreateDTO request(long projectId, long groupId, ScoringRecordCreateDTO.ScoreDTO... scores) {
        ScoringRecordCreateDTO dto = new ScoringRecordCreateDTO();
        dto.setProjectId(projectId);
        dto.setGroupId(groupId);
        dto.setScores(new ArrayList<>(List.of(scores)));
        return dto;
    }

    /**
     * 构造完整三指标评分请求（指标 9001/9002/9003）。
     */
    protected ScoringRecordCreateDTO fullRequest(long projectId, long groupId,
                                                 String score1, String score2, String score3) {
        return request(projectId, groupId,
                score(INDICATOR_1, score1),
                score(INDICATOR_2, score2),
                score(INDICATOR_3, score3));
    }

    /**
     * 将响应中的分数按指标 ID 映射为字符串（scale 归一化后），便于断言。
     */
    protected Map<Long, BigDecimal> scoreMap(ScoringRecordVO vo) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        if (vo == null || vo.getScores() == null) {
            return result;
        }
        for (ScoringRecordVO.ScoreVO scoreVO : vo.getScores()) {
            result.put(scoreVO.getIndicatorId(), scoreVO.getScore());
        }
        return result;
    }

    // ===================== 数据库断言辅助 =====================

    protected int countRecords(long projectId, long userId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM scoring_record WHERE project_id = ? AND user_id = ?",
                Integer.class, projectId, userId);
        return count == null ? 0 : count;
    }

    protected int countRecordsByProject(long projectId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM scoring_record WHERE project_id = ?",
                Integer.class, projectId);
        return count == null ? 0 : count;
    }

    protected int countDetails(long projectId, long userId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM scoring_record_detail srd " +
                        "JOIN scoring_record sr ON srd.record_id = sr.id " +
                        "WHERE sr.project_id = ? AND sr.user_id = ?",
                Integer.class, projectId, userId);
        return count == null ? 0 : count;
    }

    protected Map<String, Object> findRecord(long projectId, long userId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, project_id AS project_id, group_info_id AS group_info_id, user_id AS user_id, " +
                        "total_score AS total_score, is_malicious AS is_malicious, update_time AS update_time " +
                        "FROM scoring_record WHERE project_id = ? AND user_id = ?",
                projectId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * MariaDB JDBC 对 tinyint(1) 可能返回 Boolean，也可能返回 Number，统一转为 0/1。
     */
    protected int intValue(Object value) {
        if (value instanceof Boolean booleanValue) {
            return booleanValue ? 1 : 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }

    /**
     * 查询某用户在某项目下的明细（indicatorId -> score），按指标 ID 升序。
     */
    protected Map<Long, BigDecimal> findDetails(long projectId, long userId) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT srd.indicator_id AS indicator_id, srd.score AS score " +
                        "FROM scoring_record_detail srd " +
                        "JOIN scoring_record sr ON srd.record_id = sr.id " +
                        "WHERE sr.project_id = ? AND sr.user_id = ? " +
                        "ORDER BY srd.indicator_id ASC",
                projectId, userId);
        for (Map<String, Object> row : rows) {
            result.put(((Number) row.get("indicator_id")).longValue(), (BigDecimal) row.get("score"));
        }
        return result;
    }

    /**
     * 断言某项目下没有任何评分主记录与明细（用于非法请求零数据库变更）。
     */
    protected void assertNoScoringData(long projectId) {
        assertThat(countRecordsByProject(projectId)).as("项目 %s 不应有评分主记录", projectId).isZero();
        Integer detailCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM scoring_record_detail srd " +
                        "JOIN scoring_record sr ON srd.record_id = sr.id WHERE sr.project_id = ?",
                Integer.class, projectId);
        assertThat(detailCount).as("项目 %s 不应有评分明细", projectId).isZero();
    }

    /**
     * 使用独立连接查询已提交的评分记录数（不受当前线程事务影响）。
     */
    protected int countCommittedRecords(long projectId, long userId) {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM scoring_record WHERE project_id = ? AND user_id = ?")) {
            statement.setLong(1, projectId);
            statement.setLong(2, userId);
            try (var resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("独立连接查询评分记录失败", e);
        }
    }

    // ===================== 缓存辅助 =====================

    protected String pageCacheKey(long projectId, long userId) {
        return RedisKeyUtil.buildScoringRecordPageKey(projectId, userId, null, 1, 10);
    }

    protected String overviewCacheKey(long userId) {
        return RedisKeyUtil.buildScoringOverviewKey(userId);
    }

    protected String projectStatisticsCacheKey(long projectId) {
        return RedisKeyUtil.buildProjectStatisticsKey(projectId);
    }

    /**
     * 预置三类缓存键，用于验证提交成功后缓存失效、提交失败/回滚时缓存保持不变。
     */
    protected void seedCaches(long projectId, long userId) {
        assertThat(redisBaseUtil.set(pageCacheKey(projectId, userId), "cached-page", 300)).isTrue();
        assertThat(redisBaseUtil.set(overviewCacheKey(userId), "cached-overview", 120)).isTrue();
        assertThat(redisBaseUtil.set(projectStatisticsCacheKey(projectId), "cached-statistics", 120)).isTrue();
    }

    protected void assertCachesCleared(long projectId, long userId) {
        assertThat(redisBaseUtil.hasKey(pageCacheKey(projectId, userId))).as("打分页缓存应被清除").isFalse();
        assertThat(redisBaseUtil.hasKey(overviewCacheKey(userId))).as("打分概览缓存应被清除").isFalse();
        assertThat(redisBaseUtil.hasKey(projectStatisticsCacheKey(projectId))).as("项目统计缓存应被清除").isFalse();
    }

    protected void assertCachesIntact(long projectId, long userId) {
        assertThat(redisBaseUtil.hasKey(pageCacheKey(projectId, userId))).as("打分页缓存不应被清除").isTrue();
        assertThat(redisBaseUtil.hasKey(overviewCacheKey(userId))).as("打分概览缓存不应被清除").isTrue();
        assertThat(redisBaseUtil.hasKey(projectStatisticsCacheKey(projectId))).as("项目统计缓存不应被清除").isTrue();
    }

    protected void clearScoringRedisKeys() {
        for (long projectId : FIXTURE_PROJECT_IDS) {
            redisBaseUtil.delete(projectStatisticsCacheKey(projectId));
            for (long userId : FIXTURE_USER_IDS) {
                redisBaseUtil.delete(pageCacheKey(projectId, userId));
                redisBaseUtil.delete(RedisKeyUtil.buildScoringRecordPageKey(projectId, userId, 0, 1, 10));
                redisBaseUtil.delete(RedisKeyUtil.buildScoringRecordPageKey(projectId, userId, 1, 1, 10));
            }
        }
        for (long userId : FIXTURE_USER_IDS) {
            redisBaseUtil.delete(overviewCacheKey(userId));
        }
    }

    // ===================== 夹具清理 =====================

    protected void cleanupScoringFixtures() {
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/scoring-fixtures-cleanup.sql"));
        } catch (SQLException e) {
            throw new IllegalStateException("清理评分测试夹具失败", e);
        }
    }
}
