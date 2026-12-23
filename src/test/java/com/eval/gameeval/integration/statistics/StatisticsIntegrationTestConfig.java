package com.eval.gameeval.integration.statistics;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;

/**
 * 统计一致性集成测试配置：将 {@code @Async} 任务改为当前线程同步执行。
 *
 * <p>作用：让 afterCommit 触发的统计汇总重算与恶意标记重算在测试线程内确定地完成，
 * 从而可以对摘要表、Redis 缓存与任务状态做确定性断言，不依赖睡眠/轮询竞态；
 * 真实异步执行器与最终一致窗口由 {@code AsyncRebuildConsistencyIntegrationTest}（默认上下文）单独覆盖。</p>
 *
 * <p>注意 bean 名称：应用同时存在 {@code @EnableScheduling} 的 {@code taskScheduler}，
 * 因此容器内会有多个 {@code TaskExecutor}；Spring 的 {@code @Async} 默认在存在多个
 * {@code TaskExecutor} 时回退查找名为 {@code taskExecutor} 的 bean。只声明
 * {@code applicationTaskExecutor} 会导致解析不到而回退 {@code SimpleAsyncTaskExecutor}（真实异步），
 * 故此处同时暴露 {@code taskExecutor} 名称/别名。</p>
 */
@TestConfiguration
public class StatisticsIntegrationTestConfig {

    @Bean(name = {"applicationTaskExecutor", "taskExecutor"})
    public TaskExecutor applicationTaskExecutor() {
        return new SyncTaskExecutor();
    }
}
