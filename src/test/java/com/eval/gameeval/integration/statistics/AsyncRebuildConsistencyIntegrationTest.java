package com.eval.gameeval.integration.statistics;

import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.test.context.jdbc.Sql;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B08 真实异步重算与最终一致性集成测试（真实 MariaDB + Redis，<b>不</b>替换异步执行器）。
 *
 * <p>与同步执行器测试互补：验证评分提交返回后，afterCommit 触发的 {@code @Async} 统计汇总重算 /
 * 恶意标记重算在后台线程最终完成，缓存清除在提交时同步发生；测量并记录“最终一致窗口”的实测范围。</p>
 *
 * <p>注意：本类使用默认 Spring Boot 任务执行器（真实线程池），因此所有断言均采用有界轮询
 * （{@link #awaitUntil} / {@link #awaitStable}），不使用固定睡眠等待。</p>
 */
@DisplayName("B08 真实异步重算与最终一致性集成测试")
class AsyncRebuildConsistencyIntegrationTest extends AbstractStatisticsIntegrationTest {

    @Test
    @DisplayName("B08-ASYNC-01: THRESHOLD 写路径 → 缓存提交时同步失效，摘要由后台线程最终刷新（实测窗口记录）")
    void thresholdWriteShouldEventuallyRefreshSummaryWithRealAsync() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        seedCaches(PROJECT_THRESHOLD, USER_3);

        long startNanos = System.nanoTime();
        ResponseVO<ScoringRecordVO> response = submitScore(
                PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("16.00");
        assertThat(response.getData().getIsMalicious()).isZero();

        // 缓存失效在提交时（afterCommit，调用线程）同步完成，不依赖后台任务
        assertCachesCleared(PROJECT_THRESHOLD, USER_3);
        // 提交后立即可能仍读取到旧的 6 样本摘要（异步重算尚未完成）——这是最终一致窗口，不做“立即可见”假设
        ProjectStatisticsProjectSummary immediately = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(immediately).as("摘要行应已存在（此前重建过）").isNotNull();
        int immediateSampleSize = immediately.getSampleSize();
        assertThat(immediateSampleSize).as("刚提交时摘要样本数只能是 6 或 7").isIn(6, 7);

        // 轮询等待后台统计汇总重算完成（7 样本）
        awaitUntil("项目 9301 摘要样本数更新为 7", 15_000L, () -> {
            ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
            return summary != null && summary.getSampleSize() == 7;
        });
        long summaryWindowMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        // 最终一致：摘要与 oracle 一致；统计接口读取到最新数据；THRESHOLD 不产生恶意任务状态键
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(summary.getRawAverageScore()).isEqualByComparingTo("20.00");
        assertThat(summary.getProcessedAverageScore()).isEqualByComparingTo("18.17");
        assertThat(summary.getAbnormalCount()).isEqualTo(3);
        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(statistics.getCode()).isEqualTo(200);
        assertThat(statistics.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(7);
            assertThat(indicator.getAbnormalCount()).isEqualTo(3);
        });
        assertThat(taskStatus(PROJECT_THRESHOLD)).as("THRESHOLD 规则不触发恶意标记重算任务").isNull();

        System.out.printf("[B08-ASYNC-01] 提交返回→摘要更新为 7 样本 实测窗口=%dms（刚返回时样本数=%d）%n",
                summaryWindowMs, immediateSampleSize);
        assertThat(summaryWindowMs).as("最终一致窗口应在有界超时内（15s）").isLessThan(15_000L);
    }

    @Test
    @DisplayName("B08-ASYNC-02: AUTO 写路径 → 后台恶意标记重算 + 摘要重算最终收敛，任务状态 SUCCESS 且标志/摘要一致")
    void autoWriteShouldEventuallyConvergeFlagsSummaryAndTaskStatus() {
        // 组 9314：前 3 条 20.00（逐步提交并等待上一步异步重算收敛），第 4 条 5.00 触发 AUTO 离群
        for (long scorer : new long[]{USER_1, USER_2, USER_3}) {
            ResponseVO<ScoringRecordVO> high = submitScore(PROJECT_AUTO, GROUP_EMPTY, scorer, "6.00", "12.00", "2.00");
            assertThat(high.getCode()).isEqualTo(200);
            assertThat(high.getData().getIsMalicious()).isZero();
            awaitUntil("AUTO 项目 9302 摘要样本数更新", 15_000L, () -> {
                ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
                return summary != null && summary.getSampleSize() == 8 + (int) scorer;
            });
        }
        // 此时组 9314 3 条样本不足 4 条，不判恶意；项目仅夹具中的 g9311/u4=5.00 为恶意
        awaitUntil("前 3 条提交后任务 SUCCESS 且恶意数=1", 15_000L, () ->
                "SUCCESS".equals(taskStatus(PROJECT_AUTO) == null ? null : taskStatus(PROJECT_AUTO).get("status"))
                        && countMalicious(PROJECT_AUTO) == 1);

        long startNanos = System.nanoTime();
        ResponseVO<ScoringRecordVO> low = submitScore(PROJECT_AUTO, GROUP_EMPTY, USER_4, "1.00", "3.00", "1.00");
        assertThat(low.getCode()).isEqualTo(200);
        assertThat(low.getData().getTotalScore()).isEqualByComparingTo("5.00");
        assertThat(low.getData().getIsMalicious()).as("AUTO 事务内应将离群低分标记为恶意").isEqualTo(1);

        // 等待：样本 12、恶意 2（g9311/u4 与 g9314/u4）、任务 SUCCESS
        awaitUntil("AUTO 写路径后台重算收敛（12 样本 / 2 恶意 / SUCCESS）", 20_000L, () -> {
            ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
            Map<String, Object> status = taskStatus(PROJECT_AUTO);
            return summary != null && summary.getSampleSize() == 12
                    && summary.getAbnormalCount() == 2
                    && countMalicious(PROJECT_AUTO) == 2
                    && intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_4).get("isMalicious")) == 1
                    && status != null && "SUCCESS".equals(status.get("status"));
        });
        long taskWindowMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        // 稳定确认（两次后台重算：ScoringRecordServiceImpl 触发统计重算 + 恶意任务触发统计重算）
        awaitStable("AUTO 写路径最终状态稳定", 10_000L, () -> {
            ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
            return summary != null && summary.getSampleSize() == 12 && summary.getAbnormalCount() == 2
                    && countMalicious(PROJECT_AUTO) == 2
                    && "SUCCESS".equals(taskStatus(PROJECT_AUTO).get("status"));
        });

        // 最终标志：g9314/u4=5.00 恶意、g9311/u4=5.00 恶意、g9312 边界 19.00 非恶意
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_1).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_2).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_3).get("isMalicious"))).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_3).get("isMalicious"))).as("边界 19.00 不判恶意").isZero();

        // 摘要与 oracle 一致；统计接口一致；任务状态键字段完整
        assertSummaryMatchesOracle(PROJECT_AUTO);
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
        assertThat(summary.getValidSampleSize()).isEqualTo(10);
        // 12 样本（总分 208，均值 17.333333；g9311/u4 与 g9314/u4 各 5.00 为恶意）→ 有效样本 10、处理后均分 18.27
        assertThat(summary.getProcessedAverageScore()).isEqualByComparingTo("18.27");
        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertThat(statistics.getCode()).isEqualTo(200);
        assertThat(statistics.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(12);
            assertThat(indicator.getAbnormalCount()).isEqualTo(2);
        });
        Map<String, Object> status = taskStatus(PROJECT_AUTO);
        assertThat(((Number) status.get("projectId")).longValue()).isEqualTo(PROJECT_AUTO);
        assertThat(status.get("status")).isEqualTo("SUCCESS");
        assertThat(status.get("message")).isEqualTo("项目恶意标记重算完成");
        // AUTO 写路径会同时触发“评分 afterCommit 统计异步重建”与“恶意任务同步摘要重建”；
        // 同项目并发 DELETE+INSERT 摘要行可能触发 MariaDB 死锁，由恶意任务重试吸收（最多 2 次尝试）。
        // 因此 retryCount 为 1（无冲突）或 2（第 1 次死锁后重试成功）；SUCCESS 仍表示标记与摘要均已刷新。
        int retryCount = ((Number) status.get("retryCount")).intValue();
        assertThat(retryCount).as("AUTO 写路径并发重建冲突应由任务重试吸收（retryCount ∈ {1,2}）").isBetween(1, 2);
        assertThat(status.get("status")).as("重试后任务状态仍须为 SUCCESS（标记与摘要均已刷新）").isEqualTo("SUCCESS");
        assertThat(taskStatusTtlSeconds(PROJECT_AUTO)).isBetween(1L, 600L);

        // 第 5 名评委提交 19.00（边界）：清空任务键后观察新任务生命周期
        assertThat(redisBaseUtil.delete(taskKey(PROJECT_AUTO))).isTrue();
        ResponseVO<ScoringRecordVO> boundary = submitScore(PROJECT_AUTO, GROUP_EMPTY, STATS_SCORER, "6.00", "11.00", "2.00");
        assertThat(boundary.getCode()).isEqualTo(200);
        assertThat(boundary.getData().getTotalScore()).isEqualByComparingTo("19.00");
        assertThat(boundary.getData().getIsMalicious()).as("19.00 == lowerBound 不判恶意").isZero();
        awaitUntil("边界提交后 AUTO 后台重算收敛（13 样本 / 2 恶意 / SUCCESS）", 20_000L, () -> {
            ProjectStatisticsProjectSummary s = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
            Map<String, Object> st = taskStatus(PROJECT_AUTO);
            return s != null && s.getSampleSize() == 13 && s.getAbnormalCount() == 2
                    && "SUCCESS".equals(st == null ? null : st.get("status"))
                    && intValue(record(PROJECT_AUTO, GROUP_EMPTY, STATS_SCORER).get("isMalicious")) == 0;
        });
        awaitStable("边界提交后最终状态稳定", 10_000L, () -> {
            ProjectStatisticsProjectSummary s = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
            return s != null && s.getSampleSize() == 13 && s.getAbnormalCount() == 2
                    && countMalicious(PROJECT_AUTO) == 2
                    && "SUCCESS".equals(taskStatus(PROJECT_AUTO).get("status"));
        });
        assertThat(countMalicious(PROJECT_AUTO, GROUP_EMPTY)).as("组 9314 仅 u4=5.00 为恶意").isEqualTo(1);
        assertSummaryMatchesOracle(PROJECT_AUTO);

        System.out.printf("[B08-ASYNC-02] 第 4 条提交返回→任务 SUCCESS 且摘要/标志收敛 实测窗口=%dms%n", taskWindowMs);
    }

    @Test
    @DisplayName("B08-ASYNC-03: 并发重复触发重算 → 无任务去重/互斥（每次均执行），直接摘要重建允许死锁牺牲者，最终摘要与标志收敛、无重复行")
    void concurrentRebuildTriggersShouldConvergeWithoutDuplicateRows() throws Exception {
        // 1) 并发直接调用统计汇总重建（同项目 4 线程 × 2 轮；真实事务）
        //    已知限制（见 docs/operations/statistics-consistency.md §6.2）：同项目并发摘要重建无去重/互斥，
        //    多个事务同时 DELETE+INSERT 摘要行可触发 MariaDB 死锁；直接调用无重试，会向调用方抛出
        //    DeadlockLoserDataAccessException。此处不掩盖该缺陷：仅允许死锁牺牲者异常，
        //    并要求每轮至少一次重建成功提交、全部调用结束后摘要与 oracle 一致且无重复/残留行。
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Throwable> deadlockLosers = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> unexpectedErrors = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger committedRebuilds = new AtomicInteger();
        try {
            for (int round = 0; round < 2; round++) {
                AtomicInteger roundCommitted = new AtomicInteger();
                CountDownLatch ready = new CountDownLatch(threads);
                CountDownLatch go = new CountDownLatch(1);
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        try {
                            go.await(5, TimeUnit.SECONDS);
                            projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
                            committedRebuilds.incrementAndGet();
                            roundCommitted.incrementAndGet();
                        } catch (Throwable t) {
                            if (isDeadlockLoser(t)) {
                                deadlockLosers.add(t);
                            } else {
                                unexpectedErrors.add(t);
                            }
                        }
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                go.countDown();
                for (Future<?> future : futures) {
                    future.get(30, TimeUnit.SECONDS);
                }
                assertThat(roundCommitted.get())
                        .as("第 %d 轮并发摘要重建至少应有 1 个事务成功提交（其余死锁牺牲者回滚）", round + 1)
                        .isGreaterThanOrEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }

        // 全部并发调用结束（成功提交或死锁回滚均已完成）后：
        // 仅允许死锁牺牲者异常；摘要与 oracle 一致、行数无重复/残留（1 项目 + 3 小组 + 3 指标 + 2 评委）
        assertThat(unexpectedErrors)
                .as("并发统计汇总重建仅允许死锁牺牲者异常，不得出现其他未处理异常: %s", unexpectedErrors).isEmpty();
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertThat(summaryRowCount(PROJECT_THRESHOLD))
                .as("1 项目 + 3 小组 + 3 指标 + 2 评委 = 9 行，无重复/残留").isEqualTo(9);
        System.out.printf("[B08-ASYNC-03] 8 次并发直接摘要重建：成功提交 %d 次、死锁牺牲者 %d 次，最终摘要与 oracle 一致且无重复行%n",
                committedRebuilds.get(), deadlockLosers.size());

        // 2) 并发触发恶意标记重算（AUTO，4 线程同时触发；每次均执行，无去重/互斥）
        AtomicInteger triggerCount = new AtomicInteger();
        List<Throwable> triggerErrors = Collections.synchronizedList(new ArrayList<>());
        pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch ready = new CountDownLatch(threads);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await(5, TimeUnit.SECONDS);
                        projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(PROJECT_AUTO, "AUTO", null, null);
                        triggerCount.incrementAndGet();
                    } catch (Throwable t) {
                        triggerErrors.add(t);
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(triggerCount.get()).as("当前实现无任务去重：4 次触发均被接受执行").isEqualTo(threads);

        // 等待所有后台任务收敛并稳定：任务状态最终 SUCCESS、摘要 = oracle、无重复行
        awaitUntil("并发 AUTO 重算收敛", 20_000L, () -> {
            Map<String, Object> status = taskStatus(PROJECT_AUTO);
            ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_AUTO);
            return status != null && "SUCCESS".equals(status.get("status"))
                    && summary != null && summary.getSampleSize() == 8 && summary.getAbnormalCount() == 1
                    && countMalicious(PROJECT_AUTO) == 1;
        });
        awaitStable("并发 AUTO 重算最终稳定", 10_000L, () -> {
            Map<String, Object> status = taskStatus(PROJECT_AUTO);
            return status != null && "SUCCESS".equals(status.get("status"))
                    && intValue(record(PROJECT_AUTO, GROUP_A, USER_4).get("isMalicious")) == 1
                    && countMalicious(PROJECT_AUTO) == 1;
        });

        assertThat(triggerErrors).as("并发触发恶意重算不应抛出未处理异常: %s", triggerErrors).isEmpty();
        assertSummaryMatchesOracle(PROJECT_AUTO);
        assertThat(summaryRowCount(PROJECT_AUTO)).as("1 项目 + 2 小组 + 3 指标 + 4 评委 = 10 行，无重复").isEqualTo(10);
        Map<String, Object> status = taskStatus(PROJECT_AUTO);
        assertThat(status.get("status")).isEqualTo("SUCCESS");
        // 已知并发限制（未修，见 docs/operations/statistics-consistency.md）：同一项目并发重算未做去重/互斥，
        // 多个事务同时 DELETE+INSERT 摘要行可触发 MariaDB 死锁（DeadlockLoserDataAccessException）；
        // 恶意标记任务的重试（最多 2 次尝试）会吸收该瞬时冲突并最终成功，因此 retryCount 为 1 或 2。
        int retryCount = ((Number) status.get("retryCount")).intValue();
        assertThat(retryCount).as("并发冲突应由任务重试吸收（retryCount ∈ {1,2}）").isBetween(1, 2);
        System.out.printf("[B08-ASYNC-03] 4 次并发 AUTO 重算最终收敛，最后一次任务 retryCount=%d（并发死锁由重试吸收）%n", retryCount);
    }

    // ===================== 轮询辅助 =====================

    /**
     * 是否为 MariaDB 并发死锁导致的“牺牲者”异常（可沿 cause 链匹配）。
     * 直接摘要重建无重试，已知会抛出该瞬时异常；其他异常一律视为失败，避免掩盖真实缺陷。
     */
    private boolean isDeadlockLoser(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof DeadlockLoserDataAccessException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 在条件连续多次成立后返回（用于确认后台任务不再改写状态）。
     */
    private void awaitStable(String description, long timeoutMs, Supplier<Boolean> condition) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        int stablePolls = 0;
        while (System.nanoTime() < deadline) {
            boolean satisfied;
            try {
                satisfied = Boolean.TRUE.equals(condition.get());
            } catch (Throwable t) {
                satisfied = false;
            }
            stablePolls = satisfied ? stablePolls + 1 : 0;
            if (stablePolls >= 3) {
                return;
            }
            try {
                Thread.sleep(100L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("稳定性轮询被中断: " + description, e);
            }
        }
        throw new AssertionError("等待状态稳定超时(" + timeoutMs + "ms): " + description);
    }
}
