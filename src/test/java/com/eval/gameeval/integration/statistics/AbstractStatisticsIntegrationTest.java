package com.eval.gameeval.integration.statistics;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.mapper.ProjectStatisticsSummaryMapper;
import com.eval.gameeval.mapper.ScoringRecordMapper;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordPageQueryDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.ProjectStatisticsGroupSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsIndicatorSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsScorerDistributionSummary;
import com.eval.gameeval.service.IProjectStatisticsService;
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
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisTemplate;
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
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B08 统计 / 异常标记 / 缓存一致性集成测试基类（真实隔离 MariaDB + Redis，非测试事务）。
 *
 * <p>特点：</p>
 * <ul>
 *   <li>每个测试方法前通过 {@code @Sql} 注入 test-fixtures（用户 1~4）与 statistics-fixtures
 *       （标准/指标/小组/项目/评分 9301~9318，合成评审用户 9301）；测试后清理夹具数据与 Redis 测试键。</li>
 *   <li>{@code @Async} 使用 {@link StatisticsIntegrationTestConfig} 的同步执行器，afterCommit 触发的
 *       汇总重算/恶意标记重算在测试线程内确定执行；真实异步由
 *       {@code AsyncRebuildConsistencyIntegrationTest} 单独覆盖。</li>
 *   <li>统计期望值由 {@link StatisticsOracle} 从原始 {@code scoring_record} / {@code scoring_record_detail}
 *       独立重算，避免直接信任被测实现。</li>
 * </ul>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Sql(scripts = {"classpath:db/test-fixtures.sql", "classpath:db/statistics-fixtures.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_METHOD)
public abstract class AbstractStatisticsIntegrationTest {

    // ===== 夹具常量（与 src/test/resources/db/statistics-fixtures.sql 保持一致） =====
    protected static final long PROJECT_THRESHOLD = 9301L;
    protected static final long PROJECT_AUTO = 9302L;

    protected static final long GROUP_A = 9311L;
    protected static final long GROUP_B = 9312L;
    protected static final long GROUP_C = 9313L;
    protected static final long GROUP_EMPTY = 9314L;

    protected static final long INDICATOR_1 = 9301L;
    protected static final long INDICATOR_2 = 9302L;
    protected static final long INDICATOR_3 = 9303L;

    protected static final long USER_1 = 1L;
    protected static final long USER_2 = 2L;
    protected static final long USER_3 = 3L;
    protected static final long USER_4 = 4L;
    protected static final long STATS_SCORER = 9301L;

    protected static final long[] FIXTURE_PROJECT_IDS = {PROJECT_THRESHOLD, PROJECT_AUTO};
    protected static final long[] FIXTURE_USER_IDS = {USER_1, USER_2, USER_3, USER_4, STATS_SCORER};

    @Resource
    protected IScoringRecordService scoringRecordService;

    @Resource
    protected IProjectStatisticsService projectStatisticsService;

    @Resource
    protected ProjectStatisticsSummaryRebuildService projectStatisticsSummaryRebuildService;

    @Resource
    protected ProjectMaliciousRebuildTaskService projectMaliciousRebuildTaskService;

    @Resource
    protected ProjectStatisticsSummaryMapper summaryMapper;

    @Resource
    protected ScoringRecordMapper scoringRecordMapper;

    @Resource
    protected JdbcTemplate jdbcTemplate;

    @Resource
    protected DataSource dataSource;

    @Resource
    protected PlatformTransactionManager transactionManager;

    @Resource
    protected RedisBaseUtil redisBaseUtil;

    @Resource
    protected RedisTemplate<String, Object> redisTemplate;

    @Resource
    protected ProjectCacheUtil projectCacheUtil;

    @Resource
    protected ScoringRecordCacheUtil scoringRecordCacheUtil;

    @Resource
    protected ScoringOverviewCacheUtil scoringOverviewCacheUtil;

    protected TransactionTemplate transactionTemplate;

    private final List<LogAttachment> logAttachments = new ArrayList<>();

    @BeforeEach
    void setUpStatisticsIntegrationBase() {
        resetTestDoubles();
        transactionTemplate = new TransactionTemplate(transactionManager);
        clearStatisticsRedisKeys();
    }

    @AfterEach
    void tearDownStatisticsIntegrationBase() {
        detachLogs();
        resetTestDoubles();
        clearStatisticsRedisKeys();
        cleanupStatisticsFixtures();
    }

    /**
     * 子类可覆盖：重置测试替身（@MockBean/@SpyBean）的调用记录与桩。
     */
    protected void resetTestDoubles() {
        // 默认无需处理
    }

    // ===================== 评分请求构造 / 提交 =====================

    protected ScoringRecordCreateDTO scoreRequest(long projectId, long groupId, String score1, String score2, String score3) {
        ScoringRecordCreateDTO dto = new ScoringRecordCreateDTO();
        dto.setProjectId(projectId);
        dto.setGroupId(groupId);
        dto.setScores(new ArrayList<>(List.of(
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(INDICATOR_1).setScore(new BigDecimal(score1)),
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(INDICATOR_2).setScore(new BigDecimal(score2)),
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(INDICATOR_3).setScore(new BigDecimal(score3)))));
        return dto;
    }

    protected ResponseVO<ScoringRecordVO> submitScore(long projectId, long groupId, long userId,
                                                      String score1, String score2, String score3) {
        return scoringRecordService.submitScore(userId, scoreRequest(projectId, groupId, score1, score2, score3));
    }

    protected ScoringRecordPageQueryDTO pageQuery(Integer isMalicious, int page, int size) {
        ScoringRecordPageQueryDTO query = new ScoringRecordPageQueryDTO();
        query.setIsMalicious(isMalicious);
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    // ===================== Redis 键 / 缓存辅助 =====================

    protected String pageKey(long projectId, long userId, Integer isMalicious, int page, int size) {
        return RedisKeyUtil.buildScoringRecordPageKey(projectId, userId, isMalicious, page, size);
    }

    protected String overviewKey(long userId) {
        return RedisKeyUtil.buildScoringOverviewKey(userId);
    }

    protected String statsKey(long projectId) {
        return RedisKeyUtil.buildProjectStatisticsKey(projectId);
    }

    protected String taskKey(long projectId) {
        return RedisKeyUtil.buildProjectMaliciousRebuildTaskKey(projectId);
    }

    /**
     * 预置三类缓存标记值：用户项目打分页（all/0/1 三种筛选）、用户概览、项目统计。
     */
    protected void seedCaches(long projectId, long userId) {
        assertThat(redisBaseUtil.set(pageKey(projectId, userId, null, 1, 10), "cached-page-all", 300)).isTrue();
        assertThat(redisBaseUtil.set(pageKey(projectId, userId, 0, 1, 10), "cached-page-ok", 300)).isTrue();
        assertThat(redisBaseUtil.set(pageKey(projectId, userId, 1, 1, 10), "cached-page-malicious", 300)).isTrue();
        assertThat(redisBaseUtil.set(overviewKey(userId), "cached-overview", 120)).isTrue();
        assertThat(redisBaseUtil.set(statsKey(projectId), "cached-statistics", 120)).isTrue();
    }

    protected void assertCachesCleared(long projectId, long userId) {
        assertThat(redisBaseUtil.hasKey(pageKey(projectId, userId, null, 1, 10))).as("打分页缓存(all)应被清除").isFalse();
        assertThat(redisBaseUtil.hasKey(pageKey(projectId, userId, 0, 1, 10))).as("打分页缓存(非恶意)应被清除").isFalse();
        assertThat(redisBaseUtil.hasKey(pageKey(projectId, userId, 1, 1, 10))).as("打分页缓存(恶意)应被清除").isFalse();
        assertThat(redisBaseUtil.hasKey(overviewKey(userId))).as("用户打分概览缓存应被清除").isFalse();
        assertThat(redisBaseUtil.hasKey(statsKey(projectId))).as("项目统计缓存应被清除").isFalse();
    }

    protected void assertCachesIntact(long projectId, long userId) {
        assertThat(redisBaseUtil.hasKey(pageKey(projectId, userId, null, 1, 10))).as("打分页缓存(all)不应被清除").isTrue();
        assertThat(redisBaseUtil.hasKey(pageKey(projectId, userId, 0, 1, 10))).as("打分页缓存(非恶意)不应被清除").isTrue();
        assertThat(redisBaseUtil.hasKey(pageKey(projectId, userId, 1, 1, 10))).as("打分页缓存(恶意)不应被清除").isTrue();
        assertThat(redisBaseUtil.hasKey(overviewKey(userId))).as("用户打分概览缓存不应被清除").isTrue();
        assertThat(redisBaseUtil.hasKey(statsKey(projectId))).as("项目统计缓存不应被清除").isTrue();
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> taskStatus(long projectId) {
        Object value = projectCacheUtil.getProjectMaliciousRebuildTaskStatus(projectId);
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    protected Long taskStatusTtlSeconds(long projectId) {
        return redisTemplate.getExpire(taskKey(projectId), TimeUnit.SECONDS);
    }

    protected void clearStatisticsRedisKeys() {
        for (long projectId : FIXTURE_PROJECT_IDS) {
            redisBaseUtil.delete(statsKey(projectId));
            redisBaseUtil.delete(taskKey(projectId));
            for (String pattern : List.of("scoring:record:page:" + projectId + ":*")) {
                Set<String> keys = redisTemplate.keys(pattern);
                if (keys != null && !keys.isEmpty()) {
                    redisTemplate.delete(keys);
                }
            }
        }
        for (long userId : FIXTURE_USER_IDS) {
            redisBaseUtil.delete(overviewKey(userId));
            Set<String> pageKeys = redisTemplate.keys("scoring:record:page:*:" + userId + ":*");
            if (pageKeys != null && !pageKeys.isEmpty()) {
                redisTemplate.delete(pageKeys);
            }
        }
    }

    // ===================== 摘要 / 统计断言辅助 =====================

    /**
     * 清空项目摘要表（用于模拟“摘要缺失 → 统计接口回退实时计算”或“摘要过期”场景）。
     */
    protected void clearSummaryRows(long projectId) {
        summaryMapper.deleteProjectSummaryByProjectId(projectId);
        summaryMapper.deleteGroupSummaryByProjectId(projectId);
        summaryMapper.deleteIndicatorSummaryByProjectId(projectId);
        summaryMapper.deleteScorerDistributionSummaryByProjectId(projectId);
        projectCacheUtil.clearProjectStatisticsCache(projectId);
    }

    protected int summaryRowCount(long projectId) {
        int count = 0;
        count += summaryMapper.selectProjectSummaryByProjectId(projectId) != null ? 1 : 0;
        count += summaryMapper.selectGroupSummaryByProjectId(projectId).size();
        count += summaryMapper.selectIndicatorSummaryByProjectId(projectId).size();
        count += summaryMapper.selectScorerDistributionSummaryByProjectId(projectId).size();
        return count;
    }

    protected StatisticsOracle.ExpectedSummary oracle(long projectId) {
        return StatisticsOracle.compute(jdbcTemplate, projectId);
    }

    /**
     * 断言摘要表与原始评分记录（{@link StatisticsOracle} 独立重算）完全一致（BigDecimal 按数值比较）。
     */
    protected void assertSummaryMatchesOracle(long projectId) {
        StatisticsOracle.ExpectedSummary expected = oracle(projectId);

        ProjectStatisticsProjectSummary projectSummary = summaryMapper.selectProjectSummaryByProjectId(projectId);
        if (expected.project == null) {
            assertThat(projectSummary).as("无评分记录时不应有项目摘要行").isNull();
        } else {
            assertThat(projectSummary).as("项目摘要行应存在").isNotNull();
            assertSubject("项目", expected.project,
                    projectSummary.getRawAverageScore(), projectSummary.getNormalizedAverageScore(),
                    projectSummary.getProcessedAverageScore(), projectSummary.getAbnormalCount(),
                    projectSummary.getSampleSize(), projectSummary.getValidSampleSize());
        }

        List<ProjectStatisticsGroupSummary> groupRows = summaryMapper.selectGroupSummaryByProjectId(projectId);
        assertThat(groupRows).as("小组摘要行数").hasSize(expected.groups.size());
        Map<Long, ProjectStatisticsGroupSummary> groupById = new LinkedHashMap<>();
        for (ProjectStatisticsGroupSummary row : groupRows) {
            groupById.put(row.getGroupId(), row);
        }
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.groups.entrySet()) {
            ProjectStatisticsGroupSummary row = groupById.get(entry.getKey());
            assertThat(row).as("小组 %s 摘要行应存在", entry.getKey()).isNotNull();
            assertThat(row.getGroupName()).isEqualTo(expected.groupNames.get(entry.getKey()));
            assertSubject("小组 " + entry.getKey(), entry.getValue(),
                    row.getRawAverageScore(), row.getNormalizedAverageScore(), row.getProcessedAverageScore(),
                    row.getAbnormalCount(), row.getSampleSize(), row.getValidSampleSize());
        }

        List<ProjectStatisticsIndicatorSummary> indicatorRows = summaryMapper.selectIndicatorSummaryByProjectId(projectId);
        assertThat(indicatorRows).as("指标摘要行数").hasSize(expected.indicators.size());
        Map<Long, ProjectStatisticsIndicatorSummary> indicatorById = new LinkedHashMap<>();
        for (ProjectStatisticsIndicatorSummary row : indicatorRows) {
            indicatorById.put(row.getIndicatorId(), row);
        }
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.indicators.entrySet()) {
            ProjectStatisticsIndicatorSummary row = indicatorById.get(entry.getKey());
            assertThat(row).as("指标 %s 摘要行应存在", entry.getKey()).isNotNull();
            assertThat(row.getIndicatorName()).isEqualTo(expected.indicatorNames.get(entry.getKey()));
            assertSubject("指标 " + entry.getKey(), entry.getValue(),
                    row.getRawAverageScore(), row.getNormalizedAverageScore(), row.getProcessedAverageScore(),
                    row.getAbnormalCount(), row.getSampleSize(), row.getValidSampleSize());
            assertThat(row.getTotalAbnormalCount()).as("指标 %s totalAbnormalCount", entry.getKey())
                    .isEqualTo(entry.getValue().abnormalCount);
        }

        List<ProjectStatisticsScorerDistributionSummary> scorerRows =
                summaryMapper.selectScorerDistributionSummaryByProjectId(projectId);
        assertThat(scorerRows).as("评委分布摘要行数").hasSize(expected.scorers.size());
        Map<Long, ProjectStatisticsScorerDistributionSummary> scorerById = new LinkedHashMap<>();
        for (ProjectStatisticsScorerDistributionSummary row : scorerRows) {
            scorerById.put(row.getUserId(), row);
        }
        for (Map.Entry<Long, StatisticsOracle.ExpectedScorer> entry : expected.scorers.entrySet()) {
            ProjectStatisticsScorerDistributionSummary row = scorerById.get(entry.getKey());
            assertThat(row).as("评委 %s 分布摘要行应存在", entry.getKey()).isNotNull();
            assertThat(row.getUserName()).isEqualTo(entry.getValue().userName);
            assertThat(row.getScoreRange()).isEqualTo(entry.getValue().scoreRange);
            assertThat(row.getCount()).isEqualTo(entry.getValue().count);
        }
    }

    private void assertSubject(String label, StatisticsOracle.ExpectedSubject expected,
                               BigDecimal raw, BigDecimal normalized, BigDecimal processed,
                               Integer abnormalCount, Integer sampleSize, Integer validSampleSize) {
        assertThat(raw).as("%s rawAverageScore", label).isEqualByComparingTo(expected.rawAverageScore);
        assertThat(normalized).as("%s normalizedAverageScore", label).isEqualByComparingTo(expected.normalizedAverageScore);
        assertThat(processed).as("%s processedAverageScore", label).isEqualByComparingTo(expected.processedAverageScore);
        assertThat(abnormalCount).as("%s abnormalCount", label).isEqualTo(expected.abnormalCount);
        assertThat(sampleSize).as("%s sampleSize", label).isEqualTo(expected.sampleSize);
        assertThat(validSampleSize).as("%s validSampleSize", label).isEqualTo(expected.validSampleSize);
    }

    // ===================== 数据库辅助查询 =====================

    protected int countSql(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected int countRecords(long projectId) {
        return countSql("SELECT COUNT(*) FROM scoring_record WHERE project_id = ?", projectId);
    }

    protected int countDetails(long projectId) {
        return countSql("SELECT COUNT(*) FROM scoring_record_detail srd JOIN scoring_record sr ON srd.record_id = sr.id " +
                "WHERE sr.project_id = ?", projectId);
    }

    protected int countMalicious(long projectId) {
        return countSql("SELECT COUNT(*) FROM scoring_record WHERE project_id = ? AND is_malicious = 1", projectId);
    }

    protected int countMalicious(long projectId, long groupId) {
        return countSql("SELECT COUNT(*) FROM scoring_record WHERE project_id = ? AND group_info_id = ? AND is_malicious = 1",
                projectId, groupId);
    }

    protected Map<String, Object> record(long projectId, long groupId, long userId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, total_score AS totalScore, is_malicious AS isMalicious, update_time AS updateTime " +
                        "FROM scoring_record WHERE project_id = ? AND group_info_id = ? AND user_id = ?",
                projectId, groupId, userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    protected int intValue(Object value) {
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }

    protected BigDecimal decimalValue(Object value) {
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return new BigDecimal(String.valueOf(value));
    }

    protected void setMaliciousFlag(long recordId, int flag) {
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious = ? WHERE id = ?", flag, recordId);
    }

    protected void clearAllMaliciousFlags(long projectId) {
        jdbcTemplate.update("UPDATE scoring_record SET is_malicious = 0 WHERE project_id = ?", projectId);
    }

    // ===================== 轮询 / 日志辅助 =====================

    /**
     * 轮询等待条件成立（真实异步最终一致性验证用；测试内不使用固定睡眠）。
     */
    protected void awaitUntil(String description, long timeoutMs, Supplier<Boolean> condition) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Throwable last = null;
        while (System.nanoTime() < deadline) {
            try {
                if (Boolean.TRUE.equals(condition.get())) {
                    return;
                }
            } catch (Throwable t) {
                last = t;
            }
            try {
                Thread.sleep(25L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("轮询被中断: " + description, e);
            }
        }
        throw new AssertionError("等待超时(" + timeoutMs + "ms): " + description
                + (last != null ? "，最后异常: " + last : ""));
    }

    protected ListAppender<ILoggingEvent> attachLog(String loggerName) {
        Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logAttachments.add(new LogAttachment(logger, appender));
        return appender;
    }

    protected List<String> logLines(ListAppender<ILoggingEvent> appender) {
        List<String> lines = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            lines.add(event.getFormattedMessage()
                    + (event.getThrowableProxy() != null ? " | " + event.getThrowableProxy().getMessage() : ""));
        }
        return lines;
    }

    private void detachLogs() {
        for (LogAttachment attachment : logAttachments) {
            attachment.logger.detachAppender(attachment.appender);
            attachment.appender.stop();
        }
        logAttachments.clear();
    }

    private record LogAttachment(Logger logger, ListAppender<ILoggingEvent> appender) {
    }

    // ===================== 夹具清理 =====================

    protected void cleanupStatisticsFixtures() {
        try (Connection connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/statistics-fixtures-cleanup.sql"));
        } catch (SQLException e) {
            throw new IllegalStateException("清理统计测试夹具失败", e);
        }
    }
}
