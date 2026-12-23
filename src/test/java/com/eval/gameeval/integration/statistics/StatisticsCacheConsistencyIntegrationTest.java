package com.eval.gameeval.integration.statistics;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringOverviewVO;
import com.eval.gameeval.models.VO.ScoringRecordPageVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * B08 评分写路径后的缓存一致性集成测试（真实 MariaDB + Redis，同步异步执行器）。
 *
 * <p>覆盖三类缓存：{@code scoring:record:page:{projectId}:{userId}:*}（用户项目打分页）、
 * {@code scoring:overview:user:{userId}}（用户打分概览）、{@code project:statistics:{projectId}}（项目统计）。
 * 验证：缓存命中/回填、新增/修改后失效与重建结果与 DB 一致、失效范围隔离（不影响其他项目/用户）、
 * 校验失败与事务回滚时缓存与摘要保持不变（afterCommit 语义）。</p>
 */
@Import(StatisticsIntegrationTestConfig.class)
@DisplayName("B08 评分写路径缓存一致性集成测试")
class StatisticsCacheConsistencyIntegrationTest extends AbstractStatisticsIntegrationTest {

    @Test
    @DisplayName("B08-CACHE-01: 新增/修改评分 → 打分页（含筛选/分页）、概览、项目统计缓存全部失效，重建结果与 DB 一致")
    void writePathShouldInvalidateAndRebuildAllCaches() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);

        // 1) 预热：用户 3 在项目 9301 的打分页（all/非恶意/恶意）、用户概览、项目统计
        ResponseVO<ScoringRecordPageVO> pageAllBefore = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(null, 1, 10));
        ResponseVO<ScoringRecordPageVO> pageOkBefore = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(0, 1, 10));
        ResponseVO<ScoringRecordPageVO> pageMaliciousBefore = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(1, 1, 10));
        assertThat(pageAllBefore.getData().getTotal()).isEqualTo(3);
        assertThat(pageOkBefore.getData().getTotal()).isEqualTo(2);
        assertThat(pageMaliciousBefore.getData().getTotal()).isEqualTo(1);
        // 分页按 update_time DESC：9306(32.00, -3h) → 9304(16.00, -4h) → 9302(24.00, -5h)
        assertThat(pageAllBefore.getData().getList()).extracting(ScoringRecordVO::getTotalScore)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("32.00"), new BigDecimal("16.00"), new BigDecimal("24.00"));

        ResponseVO<ScoringOverviewVO> overviewBefore = projectStatisticsService.getScoringOverview(USER_3);
        assertThat(overviewBefore.getCode()).isEqualTo(200);
        assertThat(overviewBefore.getData().getTotalProjects()).isEqualTo(2L);
        assertThat(overviewBefore.getData().getOngoingProjects()).isEqualTo(2L);
        assertThat(overviewBefore.getData().getCompletedProjects()).isEqualTo(0L);
        assertThat(overviewBefore.getData().getPendingProjects()).isEqualTo(2L);

        ResponseVO<ProjectStatisticsVO> statsBefore = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(statsBefore.getCode()).isEqualTo(200);
        assertThat(statsBefore.getData().getGroupAverage()).hasSize(3);

        // 三类缓存均已写入
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, null, 1, 10))).isTrue();
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, 0, 1, 10))).isTrue();
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, 1, 1, 10))).isTrue();
        assertThat(redisBaseUtil.hasKey(overviewKey(USER_3))).isTrue();
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).isTrue();
        // 额外预置不同分页参数与“恶意”筛选缓存，验证按前缀整体失效
        assertThat(redisBaseUtil.set(pageKey(PROJECT_THRESHOLD, USER_3, null, 2, 5), "cached-page2", 300)).isTrue();
        assertThat(redisBaseUtil.set(pageKey(PROJECT_THRESHOLD, USER_3, 1, 1, 5), "cached-malicious-page", 300)).isTrue();

        // 2) 修改评分：用户 3 组 9313 32.00（恶意）→ 5.00+10.00+2.00=17.00（非恶意）
        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_THRESHOLD, GROUP_C, USER_3, "5.00", "10.00", "2.00");
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("修改成功");
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("17.00");
        assertThat(response.getData().getIsMalicious()).isZero();

        // 全部相关缓存失效
        assertCachesCleared(PROJECT_THRESHOLD, USER_3);
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, null, 2, 5))).isFalse();
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, 1, 1, 5))).isFalse();

        // 3) 重建后与直接查询 DB 一致
        Map<String, Object> dbRecord = record(PROJECT_THRESHOLD, GROUP_C, USER_3);
        assertThat(decimalValue(dbRecord.get("totalScore"))).isEqualByComparingTo("17.00");
        assertThat(intValue(dbRecord.get("isMalicious"))).isZero();

        ResponseVO<ScoringRecordPageVO> pageAllAfter = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(null, 1, 10));
        assertThat(pageAllAfter.getData().getTotal()).isEqualTo(3);
        // 修改后 update_time 最新 → 17.00 排最前，其余按原时间：9304(16.00) → 9302(24.00)
        assertThat(pageAllAfter.getData().getList()).extracting(ScoringRecordVO::getTotalScore)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("17.00"), new BigDecimal("16.00"), new BigDecimal("24.00"));
        assertThat(pageAllAfter.getData().getList().get(0).getIsMalicious()).isZero();

        ResponseVO<ScoringRecordPageVO> pageOkAfter = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(0, 1, 10));
        assertThat(pageOkAfter.getData().getTotal()).isEqualTo(3);
        ResponseVO<ScoringRecordPageVO> pageMaliciousAfter = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(1, 1, 10));
        assertThat(pageMaliciousAfter.getData().getTotal()).isZero();
        assertThat(pageMaliciousAfter.getData().getList()).isEmpty();

        // 概览：本次为修改（用户 3 仍只覆盖 9301 的 9311/9312/9313 三个小组）→ completed=0, pending=2；
        // 缓存已失效并按最新 DB 重算回填（进度变化场景见 B08-CACHE-06）
        ResponseVO<ScoringOverviewVO> overviewAfter = projectStatisticsService.getScoringOverview(USER_3);
        assertThat(overviewAfter.getData().getTotalProjects()).isEqualTo(2L);
        assertThat(overviewAfter.getData().getOngoingProjects()).isEqualTo(2L);
        assertThat(overviewAfter.getData().getCompletedProjects()).isEqualTo(0L);
        assertThat(overviewAfter.getData().getPendingProjects()).isEqualTo(2L);

        // 项目统计：读取 rebuild 后的摘要（6 样本、2 异常、处理后均分重新计算），并与 DB 聚合一致
        ResponseVO<ProjectStatisticsVO> statsAfter = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(statsAfter.getCode()).isEqualTo(200);
        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_THRESHOLD);
        // 修改后总分 28/24/20/16/4/17（均值 18.166667）；异常 2 条（28.00、4.00）；有效标准化均分 18.84
        assertThat(expected.project.abnormalCount).isEqualTo(2);
        assertThat(expected.project.processedAverageScore).isEqualByComparingTo("18.84");
        ProjectStatisticsProjectSummary projectSummary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(projectSummary.getAbnormalCount()).isEqualTo(2);
        assertThat(projectSummary.getProcessedAverageScore()).isEqualByComparingTo("18.84");
        assertThat(statsAfter.getData().getGroupAverage()).extracting(ProjectStatisticsVO.GroupAverageVO::getGroupId)
                .containsExactlyInAnyOrder(GROUP_A, GROUP_B, GROUP_C);
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);

        // 缓存已按新值回填
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, null, 1, 10))).isTrue();
        assertThat(redisBaseUtil.hasKey(overviewKey(USER_3))).isTrue();
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).isTrue();
        ProjectStatisticsVO cachedStats = (ProjectStatisticsVO) projectCacheUtil.getProjectStatisticsCache(PROJECT_THRESHOLD);
        assertThat(cachedStats.getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(6);
            assertThat(indicator.getAbnormalCount()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("B08-CACHE-02: 缓存失效范围隔离 → 仅清除当前 项目+用户 前缀，不误删其他用户/项目缓存")
    void cacheInvalidationShouldBeScopedToProjectAndUser() {
        seedCaches(PROJECT_THRESHOLD, USER_3);
        // 同一项目其他评委、其他项目的同评委、其他用户概览、其他项目统计
        assertThat(redisBaseUtil.set(pageKey(PROJECT_THRESHOLD, USER_2, null, 1, 10), "other-user-page", 300)).isTrue();
        assertThat(redisBaseUtil.set(pageKey(PROJECT_AUTO, USER_3, null, 1, 10), "other-project-page", 300)).isTrue();
        assertThat(redisBaseUtil.set(overviewKey(USER_2), "other-user-overview", 120)).isTrue();
        assertThat(redisBaseUtil.set(statsKey(PROJECT_AUTO), "other-project-stats", 120)).isTrue();
        // 同用户同项目不同分页/筛选也属于当前前缀，应一并失效
        assertThat(redisBaseUtil.set(pageKey(PROJECT_THRESHOLD, USER_3, null, 2, 5), "same-prefix-page", 300)).isTrue();
        assertThat(redisBaseUtil.set(pageKey(PROJECT_THRESHOLD, USER_3, 1, 3, 20), "same-prefix-malicious", 300)).isTrue();

        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");
        assertThat(response.getCode()).isEqualTo(200);

        // 当前 (9301, 3) 前缀、当前用户概览、当前项目统计全部失效
        assertCachesCleared(PROJECT_THRESHOLD, USER_3);
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, null, 2, 5))).isFalse();
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, 1, 3, 20))).isFalse();
        // 其他用户/项目/项目统计不受影响
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_2, null, 1, 10))).isTrue();
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_AUTO, USER_3, null, 1, 10))).isTrue();
        assertThat(redisBaseUtil.hasKey(overviewKey(USER_2))).isTrue();
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_AUTO))).isTrue();
    }

    @Test
    @DisplayName("B08-CACHE-03: 项目统计缓存旧值（6 样本）在新增评分后失效，重建为 7 样本并被后续读取命中")
    void projectStatisticsCacheShouldNotServeStaleSummaryAfterWrite() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        ResponseVO<ProjectStatisticsVO> before = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(before.getCode()).isEqualTo(200);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).isTrue();
        ProjectStatisticsVO cachedBefore = (ProjectStatisticsVO) projectCacheUtil.getProjectStatisticsCache(PROJECT_THRESHOLD);
        assertThat(cachedBefore.getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(6);
            assertThat(indicator.getAbnormalCount()).isEqualTo(3);
        });

        // 新增评分：用户 3 组 9314 = 5.00+10.00+1.00 = 16.00
        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).as("旧统计缓存应失效").isFalse();

        // 重新读取 → 7 样本、3 异常、处理均分 18.17；且回填缓存
        ResponseVO<ProjectStatisticsVO> after = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(after.getCode()).isEqualTo(200);
        assertThat(after.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(7);
            assertThat(indicator.getAbnormalCount()).isEqualTo(3);
        });
        ProjectStatisticsVO cachedAfter = (ProjectStatisticsVO) projectCacheUtil.getProjectStatisticsCache(PROJECT_THRESHOLD);
        assertThat(cachedAfter).isNotNull();
        assertThat(cachedAfter.getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(7);
            assertThat(indicator.getAbnormalCount()).isEqualTo(3);
        });
        // 指标 9301：原始分 8/6/1/7/5/9/5，有效标准化分 6.86/6.36/4.36/4.36 → 5.49（非旧 6 样本值）
        assertThat(cachedAfter.getIndicatorAverage()).filteredOn(indicator -> INDICATOR_1 == indicator.getIndicatorId())
                .singleElement()
                .satisfies(indicator -> {
                    assertThat(indicator.getProcessedAverageScore()).isEqualByComparingTo("5.49");
                    assertThat(indicator.getRawAverageScore()).isEqualByComparingTo("5.86");
                    assertThat(indicator.getValidSampleSize()).isEqualTo(4);
                });
        // 再次读取命中新缓存，结果一致（不会回退到 6 样本旧值）
        ResponseVO<ProjectStatisticsVO> third = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(third.getData().getIndicatorAverage()).allSatisfy(indicator ->
                assertThat(indicator.getSampleSize()).isEqualTo(7));
    }

    @Test
    @DisplayName("B08-CACHE-04: 校验失败（指标越界）→ 零数据库变更、摘要不变、三类缓存均保持原样")
    void validationFailureShouldLeaveCachesAndSummaryIntact() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        ProjectStatisticsProjectSummary summaryBefore = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        seedCaches(PROJECT_THRESHOLD, USER_3);

        Throwable thrown = catchThrowable(() ->
                submitScore(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "11.00", "10.00", "5.00"));
        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getCode()).isEqualTo(400);

        // 零数据库变更
        assertThat(countRecords(PROJECT_THRESHOLD)).isEqualTo(6);
        assertThat(countDetails(PROJECT_THRESHOLD)).isEqualTo(18);
        assertThat(record(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3)).isNull();
        // 摘要不变
        ProjectStatisticsProjectSummary summaryAfter = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(summaryAfter.getSampleSize()).isEqualTo(summaryBefore.getSampleSize()).isEqualTo(6);
        assertThat(summaryAfter.getAbnormalCount()).isEqualTo(summaryBefore.getAbnormalCount()).isEqualTo(3);
        assertThat(summaryAfter.getProcessedAverageScore()).isEqualByComparingTo(summaryBefore.getProcessedAverageScore());
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        // 缓存未被清除（afterCommit 未触发）
        assertCachesIntact(PROJECT_THRESHOLD, USER_3);
        assertThat(taskStatus(PROJECT_THRESHOLD)).isNull();
    }

    @Test
    @DisplayName("B08-CACHE-05: 外层事务回滚（服务内提交成功但外层回滚）→ 不触发缓存失效/摘要重算，缓存与摘要保持原样")
    void outerTransactionRollbackShouldNotInvalidateCachesOrRebuildSummary() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        seedCaches(PROJECT_THRESHOLD, USER_3);

        transactionTemplate.executeWithoutResult(status -> {
            ResponseVO<ScoringRecordVO> response = submitScore(
                    PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");
            assertThat(response.getCode()).isEqualTo(200);
            status.setRollbackOnly();
        });

        // 回滚后无新记录，摘要仍为 6 样本，缓存未被清除
        assertThat(countRecords(PROJECT_THRESHOLD)).isEqualTo(6);
        assertThat(record(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3)).isNull();
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(summary.getSampleSize()).isEqualTo(6);
        assertThat(summary.getAbnormalCount()).isEqualTo(3);
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertCachesIntact(PROJECT_THRESHOLD, USER_3);
    }

    @Test
    @DisplayName("B08-CACHE-06: 打分概览缓存失效后按最新评分进度重算（0/2 → 1/1）")
    void scoringOverviewCacheShouldReflectLatestProgress() {
        ResponseVO<ScoringOverviewVO> before = projectStatisticsService.getScoringOverview(USER_3);
        assertThat(before.getData().getCompletedProjects()).isZero();
        assertThat(before.getData().getPendingProjects()).isEqualTo(2L);
        assertThat(redisBaseUtil.hasKey(overviewKey(USER_3))).isTrue();

        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(redisBaseUtil.hasKey(overviewKey(USER_3))).isFalse();

        ResponseVO<ScoringOverviewVO> after = projectStatisticsService.getScoringOverview(USER_3);
        assertThat(after.getCode()).isEqualTo(200);
        assertThat(after.getData().getCompletedProjects()).isEqualTo(1L);
        assertThat(after.getData().getPendingProjects()).isEqualTo(1L);
        assertThat(redisBaseUtil.hasKey(overviewKey(USER_3))).isTrue();
        // 缓存值与最新 DB 查询结果一致
        ScoringOverviewVO cached = (ScoringOverviewVO) scoringOverviewCacheUtil.getUserOverviewCache(USER_3);
        assertThat(cached).isNotNull();
        assertThat(cached.getCompletedProjects()).isEqualTo(1L);
        assertThat(cached.getPendingProjects()).isEqualTo(1L);
        // 上层列表校验：用户 3 在 9301 已有 4 条评分
        List<ScoringRecordVO> records = scoringRecordService
                .getUserProjectRecords(USER_3, PROJECT_THRESHOLD, pageQuery(null, 1, 10)).getData().getList();
        assertThat(records).hasSize(4);
    }
}
