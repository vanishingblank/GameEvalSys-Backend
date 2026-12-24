package com.eval.gameeval.integration.statistics;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    private static final String SUMMARY_REBUILD_LOGGER =
            "com.eval.gameeval.service.impl.ProjectStatisticsSummaryRebuildService";
    private static final String MALICIOUS_TASK_LOGGER =
            "com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService";

    @Resource
    private ProjectMapper projectMapper;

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
        ListAppender<ILoggingEvent> taskLogs = attachLog(MALICIOUS_TASK_LOGGER);
        ListAppender<ILoggingEvent> summaryLogs = attachLog(SUMMARY_REBUILD_LOGGER);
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
        // Issue #46 修复后同项目摘要重建经项目行锁串行化（见 docs/operations/statistics-consistency.md §6.1 D4），
        // 不再发生 DELETE+INSERT 摘要表死锁，恶意任务首次尝试即成功（retryCount=1）。
        // 若此处出现 retryCount=2，说明串行化回归或发生了其他瞬态冲突，测试应失败而非放行。
        int retryCount = ((Number) status.get("retryCount")).intValue();
        assertThat(retryCount).as("摘要重建已项目级串行化，AUTO 任务应首次尝试成功（retryCount=1）").isEqualTo(1);
        assertThat(status.get("status")).as("任务状态 SUCCESS 表示标记与摘要均已刷新").isEqualTo("SUCCESS");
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
        assertThat(taskStatus(PROJECT_AUTO).get("retryCount")).as("边界提交后的 AUTO 任务同样应首次尝试成功")
                .isEqualTo(1);
        assertThat(logLines(taskLogs)).as("摘要重建串行化后恶意任务不应触发重试（无“准备重试”WARN）")
                .noneMatch(line -> line.contains("准备重试"));
        assertThat(logLines(summaryLogs)).as("后台摘要重建不应出现失败日志")
                .noneMatch(line -> line.contains("项目统计汇总重建失败"));

        System.out.printf("[B08-ASYNC-02] 第 4 条提交返回→任务 SUCCESS 且摘要/标志收敛 实测窗口=%dms%n", taskWindowMs);
    }

    @Test
    @DisplayName("B08-ASYNC-03: 并发重复触发重算 → 摘要重建项目级串行化（无死锁牺牲者），触发无任务去重但最终收敛、无重复行")
    void concurrentRebuildTriggersShouldConvergeWithoutDuplicateRows() throws Exception {
        ListAppender<ILoggingEvent> taskLogs = attachLog(MALICIOUS_TASK_LOGGER);
        ListAppender<ILoggingEvent> summaryLogs = attachLog(SUMMARY_REBUILD_LOGGER);

        // 1) 并发直接调用统计汇总重建（同项目 4 线程 × 3 轮 = 12 次；真实事务）
        //    修复前（§6.2 历史记录）：同项目并发 DELETE+INSERT 摘要表可触发 MariaDB 死锁；
        //    修复后（§6.1 D4）：重建事务首条 SQL 对项目行 SELECT ... FOR UPDATE 串行化，同项目重建逐个执行。
        //    此处不再允许任何“死锁牺牲者”或异常：12 次调用必须全部成功提交，否则视为串行化回归。
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        int threads = 4;
        int rounds = 3;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger committedRebuilds = new AtomicInteger();
        try {
            for (int round = 0; round < rounds; round++) {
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
                        } catch (Throwable t) {
                            errors.add(t);
                        }
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                go.countDown();
                for (Future<?> future : futures) {
                    future.get(30, TimeUnit.SECONDS);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        // 全部并发调用结束后：零异常、全部提交；摘要与 oracle 一致、行数无重复/残留（1 项目 + 3 小组 + 3 指标 + 2 评委）
        assertThat(errors)
                .as("摘要重建已项目级串行化，并发直接重建不得出现死锁牺牲者或其他异常: %s", errors).isEmpty();
        assertThat(committedRebuilds.get())
                .as("4 线程 × %d 轮 = %d 次并发重建应全部成功提交", rounds, threads * rounds)
                .isEqualTo(threads * rounds);
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertThat(summaryRowCount(PROJECT_THRESHOLD))
                .as("1 项目 + 3 小组 + 3 指标 + 2 评委 = 9 行，无重复/残留").isEqualTo(9);
        System.out.printf("[B08-ASYNC-03] %d 次并发直接摘要重建全部成功提交（项目行锁串行化），死锁/异常 0 次，最终摘要与 oracle 一致且无重复行%n",
                committedRebuilds.get());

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
        // 修复后同项目摘要重建串行化，并发 AUTO 任务不再因摘要表 DELETE/INSERT 死锁消耗重试；
        // 任务仍保留 2 次尝试以吸收其他瞬态 DB 冲突（§4.2），但本用例要求首次尝试全部成功：
        // 即最终状态 retryCount=1 且任务日志中不出现“准备重试”WARN（避免最后写入者掩盖其他任务的真实重试）。
        int retryCount = ((Number) status.get("retryCount")).intValue();
        assertThat(retryCount).as("并发 AUTO 任务摘要重建已串行化，应首次尝试成功（retryCount=1）").isEqualTo(1);
        assertThat(logLines(taskLogs)).as("并发 AUTO 任务不得因摘要重建冲突触发重试（无“准备重试”WARN）")
                .noneMatch(line -> line.contains("准备重试"));
        assertThat(logLines(summaryLogs)).as("并发摘要重建不应出现失败日志")
                .noneMatch(line -> line.contains("项目统计汇总重建失败"));
        System.out.printf("[B08-ASYNC-03] 4 次并发 AUTO 重算最终收敛，最后一次任务 retryCount=%d（无摘要死锁重试）%n", retryCount);
    }

    @Test
    @DisplayName("B08-ASYNC-04: 项目行锁串行化证据 → 持有项目行锁期间并发重建等待项目行锁并被串行化（bounded wait 未完成），释放后全部完成、无重复行")
    void concurrentRebuildsShouldBlockOnProjectRowLockAndSerialize() throws Exception {
        clearSummaryRows(PROJECT_THRESHOLD);
        int rebuildThreads = 2;
        ExecutorService pool = Executors.newFixedThreadPool(rebuildThreads);
        List<Future<?>> futures = new ArrayList<>();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        try {
            transactionTemplate.executeWithoutResult(txStatus -> {
                Long locked = projectMapper.lockProjectByIdForUpdate(PROJECT_THRESHOLD);
                assertThat(locked).as("主线程应取得项目行排他锁").isEqualTo(PROJECT_THRESHOLD);
                CountDownLatch started = new CountDownLatch(rebuildThreads);
                for (int i = 0; i < rebuildThreads; i++) {
                    futures.add(pool.submit(() -> {
                        started.countDown();
                        try {
                            projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
                        } catch (Throwable t) {
                            errors.add(t);
                        }
                    }));
                }
                awaitLatch(started, "并发重建线程已启动", 5_000L);
                // 确定性证据：主线程持有项目行锁期间，两个重建线程均无法完成（阻塞在重建首条 SQL
                // SELECT ... FOR UPDATE 上）；若不先获取项目行锁，重建在 ~100ms 内即会完成，此断言会失败。
                for (Future<?> future : futures) {
                    assertThatThrownBy(() -> future.get(800, TimeUnit.MILLISECONDS))
                            .as("持有项目行锁期间并发重建不得完成（必须先等待项目行锁）")
                            .isInstanceOf(TimeoutException.class);
                }
            });
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(errors).as("释放项目行锁后并发重建应全部成功，无死锁/异常: %s", errors).isEmpty();
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertThat(summaryRowCount(PROJECT_THRESHOLD))
                .as("1 项目 + 3 小组 + 3 指标 + 2 评委 = 9 行，无重复/残留").isEqualTo(9);
        System.out.printf("[B08-ASYNC-04] 持有项目行锁期间 %d 个重建线程均阻塞（bounded wait 超时未完成）；释放后全部完成，摘要与 oracle 一致且无重复行%n",
                rebuildThreads);
    }

    @Test
    @DisplayName("B08-ASYNC-05: 并发写 + 重建交错 → 写提交与直接重建竞争项目行锁，无死锁/异常，最终摘要包含全部新评分且与 oracle 一致")
    void concurrentWritesAndRebuildsShouldConvergeToOracleWithoutDeadlock() throws Exception {
        // 起始摘要 6 样本；随后 3 名评委向空小组 9314 并发新增评分（各 16.00），同时 2 个线程并发直接重建
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getSampleSize()).isEqualTo(6);

        long[] scorers = {USER_2, USER_3, STATS_SCORER};
        int rebuildThreads = 2;
        int totalTasks = scorers.length + rebuildThreads;
        ExecutorService pool = Executors.newFixedThreadPool(totalTasks);
        List<Future<?>> futures = new ArrayList<>();
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch ready = new CountDownLatch(totalTasks);
        CountDownLatch go = new CountDownLatch(1);
        try {
            for (long scorer : scorers) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await(10, TimeUnit.SECONDS);
                        ResponseVO<ScoringRecordVO> response = submitScore(
                                PROJECT_THRESHOLD, GROUP_EMPTY, scorer, "5.00", "10.00", "1.00");
                        assertThat(response.getCode()).isEqualTo(200);
                        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("16.00");
                        assertThat(response.getData().getIsMalicious()).isZero();
                    } catch (Throwable t) {
                        errors.add(t);
                    }
                }));
            }
            for (int i = 0; i < rebuildThreads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await(10, TimeUnit.SECONDS);
                        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
                    } catch (Throwable t) {
                        errors.add(t);
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(errors).as("并发写 + 重建交错不得出现死锁/未处理异常: %s", errors).isEmpty();
        assertThat(countRecords(PROJECT_THRESHOLD)).as("6 条既有记录 + 3 条并发新增 = 9 条").isEqualTo(9);
        // 写路径 afterCommit 触发的异步重建与直接重建均经项目行锁串行化；等待摘要收敛为 9 样本（11 行）
        awaitUntil("并发写后摘要收敛为 9 样本且与 oracle 一致", 20_000L, () -> {
            ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
            return summary != null && summary.getSampleSize() == 9 && summary.getAbnormalCount() == 3
                    && summaryRowCount(PROJECT_THRESHOLD) == 11;
        });
        awaitStable("并发写后摘要最终稳定", 10_000L, () -> {
            ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
            return summary != null && summary.getSampleSize() == 9
                    && countRecords(PROJECT_THRESHOLD) == 9
                    && summaryRowCount(PROJECT_THRESHOLD) == 11;
        });
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertThat(summaryRowCount(PROJECT_THRESHOLD))
                .as("1 项目 + 4 小组 + 3 指标 + 3 评委 = 11 行，无重复/残留").isEqualTo(11);
        // 新增 3 条均为 16.00（THRESHOLD [6.00,24.00] 内，非恶意）：异常仍 3 条、有效样本 6 条
        ProjectStatisticsProjectSummary summary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(summary.getAbnormalCount()).isEqualTo(3);
        assertThat(summary.getValidSampleSize()).isEqualTo(6);
        // 原始总分 124 + 3×16 = 172，均值 19.111111 → 19.11
        assertThat(summary.getRawAverageScore()).isEqualByComparingTo("19.11");
        System.out.printf("[B08-ASYNC-05] 3 次并发评分提交 + 2 次并发直接重建交错执行：无异常，最终 9 样本 / 3 异常 / 11 摘要行，与 oracle 一致%n");
    }

    // ===================== 轮询辅助 =====================

    /**
     * 等待 CountDownLatch 在限定时间内归零（供事务回调等不能抛出受检异常的 lambda 使用）。
     */
    private void awaitLatch(CountDownLatch latch, String description, long timeoutMs) {
        try {
            assertThat(latch.await(timeoutMs, TimeUnit.MILLISECONDS)).as(description).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("等待被中断: " + description, e);
        }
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
