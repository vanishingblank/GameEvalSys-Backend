package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.BaseIntegrationTest;
import com.eval.gameeval.models.VO.SystemMonitorVO;
import com.eval.gameeval.service.ISystemMonitorService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 系统监控集成测试
 * <p>
 * 验证 SystemMonitorService 与真实数据源（MariaDB）和 Redis 的集成。
 * 测试级别：L2 - Service + 真实外部依赖
 */
@DisplayName("系统监控集成测试")
class SystemMonitorIntegrationTest extends BaseIntegrationTest {

    @Resource
    private ISystemMonitorService systemMonitorService;

    @Value("${spring.data.redis.database:1}")
    private int expectedRedisDatabase;

    @Test
    @DisplayName("IT-MON-02: 数据源健康检查 - 应返回连接池状态")
    void dataSourceHealthShouldShowConnectionPoolStatus() {
        SystemMonitorVO.DataSourceVO ds = systemMonitorService.getDataSource();

        assertThat(ds.getStatus()).isIn("UP", "DOWN");
        assertThat(ds.getJdbcType()).isEqualTo("mariadb");
        assertThat(ds.getDriverClassName()).isEqualTo("org.mariadb.jdbc.Driver");
        // 池配置验证
        assertThat(ds.getMaximumPoolSize()).isEqualTo(5);
        assertThat(ds.getMinimumIdle()).isEqualTo(2);
    }

    @Test
    @DisplayName("IT-MON-03: Redis 健康检查")
    void redisHealthCheck() {
        SystemMonitorVO.RedisVO redis = systemMonitorService.getRedis();

        assertThat(redis.getStatus()).isIn("UP", "DOWN");
        assertThat(redis.getHost()).isNotBlank();
        assertThat(redis.getPort()).isPositive();
        // 测试可通过 SPRING_DATA_REDIS_DATABASE / REDIS_DB 使用隔离库，断言应跟随配置而非写死 1
        assertThat(redis.getDatabase()).isEqualTo(expectedRedisDatabase);
        assertThat(redis.getTimeoutMillis()).isEqualTo(3000L);
    }

    @Test
    @DisplayName("IT-MON-04: JVM 指标应反映当前运行状态")
    void jvmMetricsShouldReflectRuntime() {
        SystemMonitorVO.JvmVO jvm = systemMonitorService.getJvm();

        assertThat(jvm.getHeapUsedBytes()).isPositive();
        assertThat(jvm.getHeapCommittedBytes()).isPositive();
        assertThat(jvm.getThreadCount()).isPositive();
        assertThat(jvm.getDaemonThreadCount()).isPositive();
    }

    @Test
    @DisplayName("IT-MON-05: 日志查询应返回最近日志")
    void logsShouldReturnRecentEntries() {
        // 默认 5 条
        List<SystemMonitorVO.LogVO> logs = systemMonitorService.getLogs();
        assertThat(logs).isNotNull();

        // 限制 3 条
        List<SystemMonitorVO.LogVO> limited = systemMonitorService.getLogs(3);
        assertThat(limited.size()).isLessThanOrEqualTo(3);
    }

}
