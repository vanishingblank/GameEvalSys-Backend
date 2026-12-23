package com.eval.gameeval.statistics;

import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.RedisBaseUtil;
import com.eval.gameeval.util.RedisKeyUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.eval.gameeval.util.ScoringRecordCacheUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B08 统计/缓存键与缓存工具契约测试（纯单元测试，Mockito 模拟 Redis）。
 *
 * <p>锁定缓存键格式/TTL、按前缀失效行为、缓存缺失/Redis 异常时的降级语义，
 * 防止缓存键或失效范围被无意改动导致统计页/打分页读到旧数据。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("B08 统计缓存键与缓存工具契约测试")
class StatisticsCacheKeyContractTest {

    @Mock
    private RedisBaseUtil redisBaseUtil;

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private Cursor<String> cursor;

    @InjectMocks
    private ScoringRecordCacheUtil scoringRecordCacheUtil;

    @InjectMocks
    private ProjectCacheUtil projectCacheUtil;

    @InjectMocks
    private ScoringOverviewCacheUtil scoringOverviewCacheUtil;

    @Test
    @DisplayName("B08-UNIT-01: 统计相关 Redis 键格式与 TTL 常量保持稳定（防止缓存键漂移导致旧缓存无法失效）")
    void statisticsCacheKeysAndTtlShouldBeStable() {
        assertThat(RedisKeyUtil.PROJECT_STATISTICS_KEY_PREFIX).isEqualTo("project:statistics:");
        assertThat(RedisKeyUtil.buildProjectStatisticsKey(9301L)).isEqualTo("project:statistics:9301");
        assertThat(RedisKeyUtil.PROJECT_STATISTICS_TTL).isEqualTo(120L);

        assertThat(RedisKeyUtil.PROJECT_MALICIOUS_REBUILD_TASK_KEY_PREFIX).isEqualTo("project:malicious:rebuild:task:");
        assertThat(RedisKeyUtil.buildProjectMaliciousRebuildTaskKey(9301L)).isEqualTo("project:malicious:rebuild:task:9301");
        assertThat(RedisKeyUtil.PROJECT_MALICIOUS_REBUILD_TASK_TTL).isEqualTo(600L);

        assertThat(RedisKeyUtil.buildScoringOverviewKey(3L)).isEqualTo("scoring:overview:user:3");
        assertThat(RedisKeyUtil.SCORING_OVERVIEW_TTL).isEqualTo(120L);

        assertThat(RedisKeyUtil.buildScoringRecordPagePrefix(9301L, 3L)).isEqualTo("scoring:record:page:9301:3:");
        assertThat(RedisKeyUtil.buildScoringRecordPageKey(9301L, 3L, null, 1, 10))
                .isEqualTo("scoring:record:page:9301:3:all:1:10");
        assertThat(RedisKeyUtil.buildScoringRecordPageKey(9301L, 3L, 0, 1, 10))
                .isEqualTo("scoring:record:page:9301:3:0:1:10");
        assertThat(RedisKeyUtil.buildScoringRecordPageKey(9301L, 3L, 1, 2, 5))
                .isEqualTo("scoring:record:page:9301:3:1:2:5");
        assertThat(RedisKeyUtil.SCORING_RECORD_PAGE_TTL).isEqualTo(300L);

        // 前缀隔离：项目 9301 的失效前缀不应匹配项目 93011 / 用户 33 / 项目 9302
        String prefix = RedisKeyUtil.buildScoringRecordPagePrefix(9301L, 3L);
        assertThat("scoring:record:page:93011:3:all:1:10").doesNotStartWith(prefix);
        assertThat("scoring:record:page:9301:33:all:1:10").doesNotStartWith(prefix);
        assertThat("scoring:record:page:9302:3:all:1:10").doesNotStartWith(prefix);
        assertThat("scoring:record:page:9301:3:all:1:10").startsWith(prefix);
    }

    @Test
    @DisplayName("B08-UNIT-02: 打分页缓存按 projectId+userId 前缀 SCAN 清理（含 all/0/1 全部筛选与分页）")
    void clearUserProjectRecordsCacheShouldScanAndDeleteWholePrefix() {
        when(redisTemplate.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(true, true, false);
        when(cursor.next()).thenReturn(
                "scoring:record:page:9301:3:all:1:10",
                "scoring:record:page:9301:3:1:2:5");
        when(redisTemplate.delete(anyCollection())).thenReturn(2L);

        scoringRecordCacheUtil.clearUserProjectRecordsCache(9301L, 3L);

        ArgumentCaptor<ScanOptions> optionsCaptor = ArgumentCaptor.forClass(ScanOptions.class);
        verify(redisTemplate).scan(optionsCaptor.capture());
        ScanOptions options = optionsCaptor.getValue();
        assertThat(options.getPattern()).isEqualTo("*scoring:record:page:9301:3:*");
        assertThat(options.getCount()).isEqualTo(100L);
        verify(redisTemplate).delete(List.of(
                "scoring:record:page:9301:3:all:1:10",
                "scoring:record:page:9301:3:1:2:5"));
        verify(cursor).close();
    }

    @Test
    @DisplayName("B08-UNIT-03: 打分页缓存不存在时清理为空操作；Redis 异常被吞掉不抛出（不影响主流程）")
    void clearUserProjectRecordsCacheShouldHandleMissingKeysAndRedisFailure() {
        when(redisTemplate.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(false);

        scoringRecordCacheUtil.clearUserProjectRecordsCache(9301L, 3L);
        verify(redisTemplate, never()).delete(anyCollection());
        verify(cursor).close();

        when(redisTemplate.scan(any(ScanOptions.class))).thenThrow(new IllegalStateException("redis down"));
        assertThatCode(() -> scoringRecordCacheUtil.clearUserProjectRecordsCache(9301L, 3L))
                .as("缓存清理失败不得向业务主流程抛出异常")
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("B08-UNIT-04: 项目统计缓存键精确清除；项目统计缓存读写使用 project:statistics:{projectId} 与 TTL=120s")
    void projectStatisticsCacheShouldUseExactKeyAndTtl() {
        projectCacheUtil.cacheProjectStatistics(9301L, "statistics-value");
        verify(redisBaseUtil).set("project:statistics:9301", "statistics-value", 120L);

        when(redisBaseUtil.get("project:statistics:9301")).thenReturn("cached");
        assertThat(projectCacheUtil.getProjectStatisticsCache(9301L)).isEqualTo("cached");

        projectCacheUtil.clearProjectStatisticsCache(9301L);
        verify(redisBaseUtil).delete("project:statistics:9301");
        // 说明：clearProjectStatisticsCache 直接委托 RedisBaseUtil.delete（Redis 异常在 RedisBaseUtil 内部捕获降级），
        // 因此此处只验证精确键删除；Redis 不可用时的降级行为由 RedisBaseUtil 自身保障。
    }

    @Test
    @DisplayName("B08-UNIT-05: 恶意重算任务状态键读写/清除使用 project:malicious:rebuild:task:{projectId} 与 TTL=600s")
    void maliciousTaskStatusCacheShouldUseDedicatedKeyAndTtl() {
        Map<String, Object> status = Map.of("projectId", 9301L, "status", "RUNNING", "retryCount", 0);

        projectCacheUtil.cacheProjectMaliciousRebuildTaskStatus(9301L, status);
        verify(redisBaseUtil).set("project:malicious:rebuild:task:9301", status, 600L);

        when(redisBaseUtil.get("project:malicious:rebuild:task:9301")).thenReturn(status);
        assertThat(projectCacheUtil.getProjectMaliciousRebuildTaskStatus(9301L)).isEqualTo(status);

        projectCacheUtil.clearProjectMaliciousRebuildTaskStatus(9301L);
        verify(redisBaseUtil).delete("project:malicious:rebuild:task:9301");
    }

    @Test
    @DisplayName("B08-UNIT-06: 用户打分概览缓存读写/清除使用 scoring:overview:user:{userId} 与 TTL=120s；Redis 异常不抛出")
    void scoringOverviewCacheShouldUseExactKeyAndTtl() {
        scoringOverviewCacheUtil.cacheUserOverview(3L, "overview-value");
        verify(redisBaseUtil).set("scoring:overview:user:3", "overview-value", 120L);

        when(redisBaseUtil.get("scoring:overview:user:3")).thenReturn("overview-value");
        assertThat(scoringOverviewCacheUtil.getUserOverviewCache(3L)).isEqualTo("overview-value");

        scoringOverviewCacheUtil.clearUserOverviewCache(3L);
        verify(redisBaseUtil).delete("scoring:overview:user:3");

        doThrow(new IllegalStateException("redis down")).when(redisBaseUtil).delete("scoring:overview:user:3");
        assertThatCode(() -> scoringOverviewCacheUtil.clearUserOverviewCache(3L)).doesNotThrowAnyException();
    }
}
