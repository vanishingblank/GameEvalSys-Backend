package com.eval.gameeval.integration.statistics;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B08 恶意标记规则（THRESHOLD / AUTO）集成测试（真实 MariaDB + Redis，同步异步执行器）。
 *
 * <p>覆盖：THRESHOLD 上下界（含边界值、越界、非法阈值回退 AUTO）、AUTO（MAD 单侧低分规则：
 * 小于 4 样本不判定、下界严格小于、高分不判恶意、阈值下限 0.50）、AUTO/THRESHOLD 重算后摘要与
 * 任务状态（Redis 键、状态、重试次数、TTL）一致、写路径 AUTO 事务内标记 + afterCommit 重算收敛。</p>
 */
@Import(StatisticsIntegrationTestConfig.class)
@DisplayName("B08 恶意标记规则集成测试")
class MaliciousRuleIntegrationTest extends AbstractStatisticsIntegrationTest {

    private static final String MALICIOUS_TASK_LOGGER =
            "com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService";

    @Test
    @DisplayName("B08-MAL-01: THRESHOLD 重算 → 仅 <下界 或 >上界 标记恶意，边界值不标记，摘要与任务状态同步更新")
    void thresholdRebuildShouldFlagOnlyOutOfBoundsAndRefreshSummary() {
        // 前置：人为制造“历史摘要过期”（旧标记全 0 时建摘要，abnormal=0/processed=20.67）
        clearAllMaliciousFlags(PROJECT_THRESHOLD);
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        ProjectStatisticsProjectSummary staleSummary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(staleSummary.getAbnormalCount()).isZero();
        assertThat(staleSummary.getProcessedAverageScore()).isEqualByComparingTo("20.67");
        projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).isTrue();

        // 触发 THRESHOLD 重算（[6.00, 24.00]）
        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(
                PROJECT_THRESHOLD, "THRESHOLD", new BigDecimal("6.00"), new BigDecimal("24.00"));

        // 记录级标记：28.00(>24)、4.00(<6)、32.00(>24) 为恶意；24.00(==上界)、20.00、16.00 非恶意
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_A, USER_2).get("isMalicious"))).as("28.00 > 24").isEqualTo(1);
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_A, USER_3).get("isMalicious"))).as("24.00 == 上界").isZero();
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_B, USER_2).get("isMalicious"))).as("20.00").isZero();
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_B, USER_3).get("isMalicious"))).as("16.00").isZero();
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_C, USER_2).get("isMalicious"))).as("4.00 < 6").isEqualTo(1);
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_C, USER_3).get("isMalicious"))).as("32.00 > 24").isEqualTo(1);
        assertThat(countMalicious(PROJECT_THRESHOLD)).isEqualTo(3);

        // 摘要必须随异常标记刷新（否则统计接口会继续返回 abnormal=0/processed=20.67 的过期摘要）
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).as("项目统计缓存应被清除").isFalse();
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        ProjectStatisticsProjectSummary refreshed = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(refreshed.getAbnormalCount()).isEqualTo(3);
        assertThat(refreshed.getValidSampleSize()).isEqualTo(3);
        assertThat(refreshed.getProcessedAverageScore()).isEqualByComparingTo("18.89");

        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(statistics.getCode()).isEqualTo(200);
        assertThat(statistics.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(6);
            assertThat(indicator.getAbnormalCount()).isEqualTo(3);
            assertThat(indicator.getValidSampleSize()).isEqualTo(3);
        });

        // 任务状态键：project:malicious:rebuild:task:9301，SUCCESS / retryCount=1 / TTL 600s
        assertThat(redisBaseUtil.hasKey(taskKey(PROJECT_THRESHOLD))).isTrue();
        Map<String, Object> status = taskStatus(PROJECT_THRESHOLD);
        assertThat(status).isNotNull();
        assertThat(((Number) status.get("projectId")).longValue()).isEqualTo(PROJECT_THRESHOLD);
        assertThat(status.get("status")).isEqualTo("SUCCESS");
        assertThat(status.get("message")).isEqualTo("项目恶意标记重算完成");
        assertThat(((Number) status.get("retryCount")).intValue()).isEqualTo(1);
        assertThat(status.get("updatedAt")).isNotNull();
        Long ttl = taskStatusTtlSeconds(PROJECT_THRESHOLD);
        assertThat(ttl).as("任务状态 TTL 应为 PROJECT_MALICIOUS_REBUILD_TASK_TTL=600s").isNotNull().isBetween(1L, 600L);
    }

    @Test
    @DisplayName("B08-MAL-02: THRESHOLD 上下界精确边界 → 6.00/24.00 不判恶意，5.99/24.01 判恶意")
    void thresholdBoundariesShouldBeExclusive() {
        // 直接调整总分构造边界：9305(原4.00)→6.00 恰好下界；9304(原16.00)→24.00 恰好上界；
        // 9303(原20.00)→5.99 低于下界；9301(原28.00)→24.01 高于上界
        jdbcTemplate.update("UPDATE scoring_record SET total_score = 6.00 WHERE id = 9305");
        jdbcTemplate.update("UPDATE scoring_record SET total_score = 24.00 WHERE id = 9304");
        jdbcTemplate.update("UPDATE scoring_record SET total_score = 5.99 WHERE id = 9303");
        jdbcTemplate.update("UPDATE scoring_record SET total_score = 24.01 WHERE id = 9301");
        jdbcTemplate.update("UPDATE scoring_record SET total_score = 24.00 WHERE id = 9306");

        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(
                PROJECT_THRESHOLD, "THRESHOLD", new BigDecimal("6.00"), new BigDecimal("24.00"));

        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_A, USER_2).get("isMalicious"))).as("24.01 > 24").isEqualTo(1);
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_A, USER_3).get("isMalicious"))).as("24.00 == 上界").isZero();
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_B, USER_2).get("isMalicious"))).as("5.99 < 6").isEqualTo(1);
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_B, USER_3).get("isMalicious"))).as("24.00 == 上界").isZero();
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_C, USER_2).get("isMalicious"))).as("6.00 == 下界").isZero();
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_C, USER_3).get("isMalicious"))).as("24.00 == 上界").isZero();
        assertThat(countMalicious(PROJECT_THRESHOLD)).isEqualTo(2);
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
    }

    @Test
    @DisplayName("B08-MAL-03: 非法 THRESHOLD 配置（lower>upper 或 缺失）→ 回退 AUTO 算法并记录告警，摘要随最终标记刷新")
    void invalidThresholdShouldFallbackToAutoAndRefreshSummary() {
        ListAppender<ILoggingEvent> logs = attachLog(MALICIOUS_TASK_LOGGER);

        // 1) lower > upper → 回退 AUTO；项目 9301 每组仅 2 条样本（<4），AUTO 不判定任何恶意
        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(
                PROJECT_THRESHOLD, "THRESHOLD", new BigDecimal("30.00"), new BigDecimal("10.00"));
        assertThat(countMalicious(PROJECT_THRESHOLD)).isZero();
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        ProjectStatisticsProjectSummary afterFallback = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(afterFallback.getAbnormalCount()).isZero();
        assertThat(afterFallback.getValidSampleSize()).isEqualTo(6);
        assertThat(afterFallback.getProcessedAverageScore()).isEqualByComparingTo("20.67");
        assertThat(taskStatus(PROJECT_THRESHOLD).get("status")).isEqualTo("SUCCESS");

        // 2) 缺失上下界 → 同样回退 AUTO；先制造过期摘要（旧标记 1 条）再重算
        setMaliciousFlag(9301L, 1);
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getAbnormalCount()).isEqualTo(1);

        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(PROJECT_THRESHOLD, "THRESHOLD", null, null);
        assertThat(countMalicious(PROJECT_THRESHOLD)).isZero();
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getAbnormalCount()).isZero();
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getProcessedAverageScore())
                .isEqualByComparingTo("20.67");

        assertThat(logLines(logs)).anyMatch(line -> line.contains("阈值配置无效，回退AUTO算法")
                && line.contains("projectId=9301"));
    }

    @Test
    @DisplayName("B08-MAL-04: AUTO 重算 → 组内 4+ 样本时仅低于 median-3*1.4826*MAD（且不低于阈值下限）判恶意，边界 19.00 不判")
    void autoRebuildShouldFlagOnlyLowOutlierAndRefreshSummary() {
        clearAllMaliciousFlags(PROJECT_AUTO);
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_AUTO);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO).getAbnormalCount()).isZero();
        projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_AUTO))).isTrue();

        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(PROJECT_AUTO, "AUTO", null, null);

        // 组 9311：[20,20,20,5] → median=20, MAD=0, 阈值下限=max(20*0.05,0.50)=1.00, lowerBound=19 → 5.00 恶意
        // 组 9312：[20,20,19,19] → median=19.5, MAD=0.25, 3*1.4826*0.25=1.11195, lowerBound=18.38805 → 19.00 不恶意
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_4).get("isMalicious"))).as("5.00 < 19.00").isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_1).get("isMalicious"))).as("20.00 非离群").isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_2).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_3).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_1).get("isMalicious"))).as("20.00").isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_2).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_3).get("isMalicious"))).as("19.00 == lowerBound 边界值（严格小于）").isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_4).get("isMalicious"))).as("19.00 == lowerBound 边界值").isZero();
        assertThat(countMalicious(PROJECT_AUTO)).isEqualTo(1);

        // 摘要与任务状态
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_AUTO))).isFalse();
        assertSummaryMatchesOracle(PROJECT_AUTO);
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
        assertThat(summary.getAbnormalCount()).isEqualTo(1);
        assertThat(summary.getValidSampleSize()).isEqualTo(7);
        assertThat(summary.getProcessedAverageScore()).isEqualByComparingTo("18.88");
        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertThat(statistics.getCode()).isEqualTo(200);
        assertThat(statistics.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(8);
            assertThat(indicator.getAbnormalCount()).isEqualTo(1);
        });
        Map<String, Object> status = taskStatus(PROJECT_AUTO);
        assertThat(status.get("status")).isEqualTo("SUCCESS");
        assertThat(((Number) status.get("retryCount")).intValue()).isEqualTo(1);
        assertThat(((Number) status.get("projectId")).longValue()).isEqualTo(PROJECT_AUTO);
    }

    @Test
    @DisplayName("B08-MAL-05: AUTO 重算未发现离群（含清空旧标记）→ 摘要同步刷新为 abnormal=0/有效样本=全量")
    void autoRebuildWithNoOutliersShouldRefreshSummary() {
        // 项目 9301 每组仅 2 条样本（<4），AUTO 不会判定任何离群；夹具预置 3 条恶意标记
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getAbnormalCount()).isEqualTo(3);
        projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).isTrue();

        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(PROJECT_THRESHOLD, "AUTO", null, null);

        assertThat(countMalicious(PROJECT_THRESHOLD)).as("AUTO 应清空所有旧标记").isZero();
        // 摘要必须刷新：abnormal=0、valid=6、processed=normalized=20.67；否则统计接口仍返回 abnormal=3 的过期摘要
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(summary.getAbnormalCount()).isZero();
        assertThat(summary.getValidSampleSize()).isEqualTo(6);
        assertThat(summary.getProcessedAverageScore()).isEqualByComparingTo("20.67");

        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(statistics.getCode()).isEqualTo(200);
        assertThat(statistics.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(6);
            assertThat(indicator.getAbnormalCount()).isZero();
            assertThat(indicator.getValidSampleSize()).isEqualTo(6);
        });
        assertThat(taskStatus(PROJECT_THRESHOLD).get("status")).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("B08-MAL-06: AUTO 重算时项目已无评分记录 → 清理旧摘要（不留过期小组/指标/评委行）")
    void autoRebuildOnEmptyProjectShouldRemoveStaleSummary() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_AUTO);
        assertThat(summaryRowCount(PROJECT_AUTO)).isGreaterThan(0);
        projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_AUTO))).isTrue();

        // 业务无删除接口：模拟数据经数据库清理/级联后已无评分记录
        jdbcTemplate.update("DELETE FROM scoring_record WHERE project_id = ?", PROJECT_AUTO);
        assertThat(countRecords(PROJECT_AUTO)).isZero();

        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(PROJECT_AUTO, "AUTO", null, null);

        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_AUTO))).isFalse();
        assertThat(summaryRowCount(PROJECT_AUTO)).as("无评分记录时不应残留旧摘要行").isZero();
        assertSummaryMatchesOracle(PROJECT_AUTO);
        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertThat(statistics.getCode()).isEqualTo(200);
        assertThat(statistics.getData().getGroupAverage()).isEmpty();
        assertThat(statistics.getData().getIndicatorAverage()).isEmpty();
        assertThat(statistics.getData().getScorerDistribution()).isEmpty();
        assertThat(taskStatus(PROJECT_AUTO).get("status")).isEqualTo("SUCCESS");
    }

    @Test
    @DisplayName("B08-MAL-07: AUTO 写路径（提交 4 条同组评分）→ 第 4 条离群低分事务内标记 + afterCommit 重算收敛，摘要一致")
    void autoRuleWritePathShouldFlagOutlierAndConvergeSummary() {
        // 组 9314：前 3 条高分 20.00（6+12+2），第 4 条低分 5.00（1+3+1）→ 离群
        for (long scorer : new long[]{USER_1, USER_2, USER_3}) {
            ResponseVO<ScoringRecordVO> high = submitScore(PROJECT_AUTO, GROUP_EMPTY, scorer, "6.00", "12.00", "2.00");
            assertThat(high.getCode()).isEqualTo(200);
            assertThat(high.getData().getTotalScore()).isEqualByComparingTo("20.00");
            assertThat(high.getData().getIsMalicious()).as("样本数不足 4 时不判恶意").isZero();
        }
        ResponseVO<ScoringRecordVO> low = submitScore(PROJECT_AUTO, GROUP_EMPTY, USER_4, "1.00", "3.00", "1.00");
        assertThat(low.getCode()).isEqualTo(200);
        assertThat(low.getData().getTotalScore()).isEqualByComparingTo("5.00");
        assertThat(low.getData().getIsMalicious()).as("AUTO 事务内应将当前离群低分标记为恶意").isEqualTo(1);

        // afterCommit 触发 AUTO 全项目重算（同步执行）：夹具中组 9311 的 5.00 同样为恶意，其余非恶意
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_1).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_1).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_3).get("isMalicious"))).as("边界 19.00 不判恶意").isZero();
        assertThat(countMalicious(PROJECT_AUTO)).isEqualTo(2);

        // 12 条样本、2 条异常、10 条有效；摘要 = oracle；任务状态 SUCCESS
        assertSummaryMatchesOracle(PROJECT_AUTO);
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
        assertThat(summary.getSampleSize()).isEqualTo(12);
        assertThat(summary.getAbnormalCount()).isEqualTo(2);
        assertThat(summary.getValidSampleSize()).isEqualTo(10);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_AUTO))).isFalse();
        assertThat(taskStatus(PROJECT_AUTO).get("status")).isEqualTo("SUCCESS");

        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertStatisticsMatchesOracle(statistics.getData(), PROJECT_AUTO);
    }

    @Test
    @DisplayName("B08-MAL-08: AUTO 写路径边界（第 5 名评委总分 19.00 == lowerBound=19.00）→ 不判恶意；组内 5.00 仍为恶意")
    void autoRuleWritePathBoundaryAtLowerBoundShouldNotFlag() {
        // 组 9314 预置 4 条：u1=20, u2=20, u3=20, u4=5（u4 预置恶意）
        insertRecord(9321L, PROJECT_AUTO, GROUP_EMPTY, USER_1, "20.00", "6.00", "12.00", "2.00", 0);
        insertRecord(9322L, PROJECT_AUTO, GROUP_EMPTY, USER_2, "20.00", "6.00", "12.00", "2.00", 0);
        insertRecord(9323L, PROJECT_AUTO, GROUP_EMPTY, USER_3, "20.00", "6.00", "12.00", "2.00", 0);
        insertRecord(9324L, PROJECT_AUTO, GROUP_EMPTY, USER_4, "5.00", "1.00", "3.00", "1.00", 1);

        // 第 5 名评委（合成用户 9301）提交 6.00+11.00+2.00=19.00：
        // 排序 [20,20,20,5,19] → median=20, MAD=0, 阈值下限=1.00, lowerBound=19；19.00 < 19.00 为 false → 不判恶意
        ResponseVO<ScoringRecordVO> boundary = submitScore(PROJECT_AUTO, GROUP_EMPTY, STATS_SCORER, "6.00", "11.00", "2.00");
        assertThat(boundary.getCode()).isEqualTo(200);
        assertThat(boundary.getData().getTotalScore()).isEqualByComparingTo("19.00");
        assertThat(boundary.getData().getIsMalicious()).as("恰好等于 lowerBound 不应判恶意（严格小于）").isZero();

        // afterCommit 重算后：组 9314 仅 u4=5.00 为恶意；组 9311 的 5.00 也为恶意 → 项目共 2 条
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, STATS_SCORER).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_1).get("isMalicious"))).isZero();
        assertThat(countMalicious(PROJECT_AUTO, GROUP_EMPTY)).isEqualTo(1);
        assertThat(countMalicious(PROJECT_AUTO)).isEqualTo(2);
        assertSummaryMatchesOracle(PROJECT_AUTO);
        Map<String, Object> status = taskStatus(PROJECT_AUTO);
        assertThat(status.get("status")).isEqualTo("SUCCESS");
        assertThat(((Number) status.get("retryCount")).intValue()).isEqualTo(1);
    }

    private void insertRecord(long id, long projectId, long groupId, long userId, String total,
                              String s1, String s2, String s3, int malicious) {
        jdbcTemplate.update("INSERT INTO scoring_record (id, project_id, group_info_id, user_id, total_score, " +
                        "is_malicious, create_time, update_time) VALUES (?, ?, ?, ?, ?, ?, NOW(), NOW())",
                id, projectId, groupId, userId, new BigDecimal(total), malicious);
        jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id, indicator_id, score) VALUES (?, ?, ?)",
                id, INDICATOR_1, new BigDecimal(s1));
        jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id, indicator_id, score) VALUES (?, ?, ?)",
                id, INDICATOR_2, new BigDecimal(s2));
        jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id, indicator_id, score) VALUES (?, ?, ?)",
                id, INDICATOR_3, new BigDecimal(s3));
    }

    private void assertStatisticsMatchesOracle(ProjectStatisticsVO vo, long projectId) {
        StatisticsOracle.ExpectedSummary expected = oracle(projectId);
        assertThat(vo).isNotNull();
        assertThat(vo.getGroupAverage()).hasSize(expected.groups.size());
        Map<Long, ProjectStatisticsVO.GroupAverageVO> groups = new java.util.LinkedHashMap<>();
        for (ProjectStatisticsVO.GroupAverageVO group : vo.getGroupAverage()) {
            groups.put(group.getGroupId(), group);
        }
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.groups.entrySet()) {
            ProjectStatisticsVO.GroupAverageVO actual = groups.get(entry.getKey());
            assertThat(actual).isNotNull();
            assertThat(actual.getRawAverageScore()).isEqualByComparingTo(entry.getValue().rawAverageScore);
            assertThat(actual.getProcessedAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAbnormalCount()).isEqualTo(entry.getValue().abnormalCount);
            assertThat(actual.getSampleSize()).isEqualTo(entry.getValue().sampleSize);
            assertThat(actual.getValidSampleSize()).isEqualTo(entry.getValue().validSampleSize);
        }
        assertThat(vo.getIndicatorAverage()).allSatisfy(indicator -> {
            StatisticsOracle.ExpectedSubject exp = expected.indicators.get(indicator.getIndicatorId());
            assertThat(exp).isNotNull();
            assertThat(indicator.getRawAverageScore()).isEqualByComparingTo(exp.rawAverageScore);
            assertThat(indicator.getProcessedAverageScore()).isEqualByComparingTo(exp.processedAverageScore);
            assertThat(indicator.getAbnormalCount()).isEqualTo(exp.abnormalCount);
            assertThat(indicator.getSampleSize()).isEqualTo(exp.sampleSize);
        });
    }
}
