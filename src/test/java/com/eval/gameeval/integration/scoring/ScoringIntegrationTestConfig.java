package com.eval.gameeval.integration.scoring;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;

/**
 * 评分集成测试配置：将 {@code @Async} 任务改为当前线程同步执行。
 *
 * <p>这样 afterCommit 触发的统计重算/恶意标记重算在测试中可被确定地 verify，
 * 不会因异步线程与测试断言、夹具清理产生竞态（测试中重算服务本身以 Mock 替换）。</p>
 */
@TestConfiguration
public class ScoringIntegrationTestConfig {

    @Bean(name = "applicationTaskExecutor")
    public TaskExecutor applicationTaskExecutor() {
        return new SyncTaskExecutor();
    }
}
