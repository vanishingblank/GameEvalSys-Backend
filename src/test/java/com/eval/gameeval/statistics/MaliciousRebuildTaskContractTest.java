package com.eval.gameeval.statistics;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.mapper.ScoringRecordMapper;
import com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService;
import com.eval.gameeval.service.impl.ProjectStatisticsSummaryRebuildService;
import com.eval.gameeval.util.ProjectCacheUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B08 恶意标记重算任务契约测试（纯单元测试，Mockito 模拟 Mapper/缓存/统计重算）。
 *
 * <p>锁定任务级契约：状态机（RUNNING→SUCCESS/FAILED、retryCount）、最多 2 次尝试、
 * THRESHOLD/AUTO 分支、阈值配置非法/缺失回退 AUTO、AUTO 单侧低分离群边界（样本数、下界严格小于、
 * 阈值下限 0.50）、以及 <b>任何分支在标记变化后都必须同步刷新统计摘要</b>（否则统计接口会返回过期摘要；
 * 且摘要重建失败必须能被任务重试/FAILED 状态观测到）。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("B08 恶意标记重算任务契约测试")
class MaliciousRebuildTaskContractTest {

    private static final long PROJECT_ID = 9301L;
    private static final String TASK_LOGGER = "com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService";

    @Mock
    private ScoringRecordMapper recordMapper;

    @Mock
    private ProjectCacheUtil projectCacheUtil;

    @Mock
    private ProjectStatisticsSummaryRebuildService summaryRebuildService;

    @InjectMocks
    private ProjectMaliciousRebuildTaskService taskService;

    private ListAppender<ILoggingEvent> logAppender;

    @AfterEach
    void detachLogs() {
        if (logAppender != null) {
            ((Logger) LoggerFactory.getLogger(TASK_LOGGER)).detachAppender(logAppender);
            logAppender.stop();
        }
    }

    // ===================== THRESHOLD =====================

    @Test
    @DisplayName("B08-UNIT-10: THRESHOLD 合法配置 → 按阈值标记、清统计缓存、同步刷新摘要、任务状态 RUNNING→SUCCESS(retryCount=1)")
    void thresholdRebuildShouldMarkRefreshSummaryAndReportSuccess() {
        when(recordMapper.markMaliciousByThreshold(PROJECT_ID, new BigDecimal("6.00"), new BigDecimal("24.00")))
                .thenReturn(3);

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "THRESHOLD", new BigDecimal("6.00"), new BigDecimal("24.00"));

        verify(recordMapper).markMaliciousByThreshold(PROJECT_ID, new BigDecimal("6.00"), new BigDecimal("24.00"));
        verify(recordMapper, never()).clearMaliciousFlagByProjectId(anyLong());
        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        // 摘要重建必须同步纳入任务执行（失败可重试/可诊断；任务 SUCCESS 表示标记+摘要均已刷新）
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        verify(summaryRebuildService, never()).rebuildProjectStatisticsSummaryAsync(anyLong());

        List<Map<String, Object>> statuses = capturedStatuses();
        assertThat(statuses).hasSize(2);
        assertThat(statuses.get(0)).containsEntry("projectId", PROJECT_ID)
                .containsEntry("status", "RUNNING")
                .containsEntry("message", "项目恶意标记重算中")
                .containsEntry("retryCount", 0);
        assertThat(statuses.get(1)).containsEntry("projectId", PROJECT_ID)
                .containsEntry("status", "SUCCESS")
                .containsEntry("message", "项目恶意标记重算完成")
                .containsEntry("retryCount", 1);
        assertThat(statuses.get(1).get("updatedAt")).isNotNull();
    }

    @Test
    @DisplayName("B08-UNIT-11: THRESHOLD lower>upper 或上下界缺失 → 回退 AUTO，不得调用阈值标记")
    void invalidThresholdShouldFallbackToAuto() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "THRESHOLD", new BigDecimal("30.00"), new BigDecimal("10.00"));

        verify(recordMapper, never()).markMaliciousByThreshold(anyLong(), any(), any());
        verify(recordMapper).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS").containsEntry("retryCount", 1);
    }

    @Test
    @DisplayName("B08-UNIT-12: THRESHOLD 上下界为 null → 回退 AUTO")
    void thresholdWithNullBoundsShouldFallbackToAuto() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "THRESHOLD", null, null);

        verify(recordMapper, never()).markMaliciousByThreshold(anyLong(), any(), any());
        verify(recordMapper).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS");
    }

    @Test
    @DisplayName("B08-UNIT-13: 规则类型为 null/空/未知值时默认按 AUTO 处理")
    void missingOrUnknownRuleTypeShouldDefaultToAuto() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, null, null, null);
        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);

        org.mockito.Mockito.clearInvocations(recordMapper, projectCacheUtil, summaryRebuildService);
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));
        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "SOMETHING_ELSE", null, null);
        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS");
    }

    // ===================== AUTO / MAD 边界 =====================

    @Test
    @DisplayName("B08-UNIT-14: AUTO 边界 → 19.00 恰好等于 lowerBound 不判恶意，18.99 判恶意，高分 35.00 不判恶意")
    void autoOutlierBoundaryShouldBeStrictlyBelowLowerBoundAndOneSided() {
        // 场景 A：[20,20,20,19] → median=20, MAD=0, 阈值下限=max(20*0.05,0.50)=1.00, lowerBound=19 → 不判
        stubScores(row(101L, 9311L, 1L, "20.00", 0), row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0), row(104L, 9311L, 4L, "19.00", 0));
        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);
        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(recordMapper).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS");

        // 场景 B：[20,20,20,18.99] → 18.99 < 19 → 判恶意（只标记离群记录）
        org.mockito.Mockito.clearInvocations(recordMapper, projectCacheUtil, summaryRebuildService);
        stubScores(row(101L, 9311L, 1L, "20.00", 0), row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0), row(104L, 9311L, 4L, "18.99", 0));
        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);
        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);

        // 场景 C：[20,20,20,35] → 单侧低分规则：高分 35.00 不判恶意
        org.mockito.Mockito.clearInvocations(recordMapper, projectCacheUtil, summaryRebuildService);
        stubScores(row(101L, 9311L, 1L, "20.00", 0), row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0), row(104L, 9311L, 4L, "35.00", 0));
        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);
        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
    }

    @Test
    @DisplayName("B08-UNIT-15: AUTO 5 样本 → median=20, MAD=0, lowerBound=19：仅 5.00 判恶意，19.00 边界不判")
    void autoFiveSamplesShouldFlagOnlyLowOutlier() {
        stubScores(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0),
                row(105L, 9311L, 5L, "19.00", 0));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);

        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS").containsEntry("retryCount", 1);
    }

    @Test
    @DisplayName("B08-UNIT-16: AUTO 样本数 <4 → 不做离群判定（即使存在极低分）")
    void autoFewerThanFourSamplesShouldNotFlag() {
        stubScores(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "1.00", 0));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);

        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(recordMapper).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS");
    }

    @Test
    @DisplayName("B08-UNIT-17: AUTO 多个小组 → 按小组分别计算离群，只标记离群小组中的低分记录")
    void autoShouldEvaluateEachGroupIndependently() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                // 组 9311：[20,20,20,5] → 104 恶意
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0),
                // 组 9312：[20,20,19,19] → 无离群（19.00 在 lowerBound 18.388 之上）
                row(201L, 9312L, 1L, "20.00", 0),
                row(202L, 9312L, 2L, "20.00", 0),
                row(203L, 9312L, 3L, "19.00", 0),
                row(204L, 9312L, 4L, "19.00", 0)));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> idsCaptor = ArgumentCaptor.forClass(List.class);
        verify(recordMapper).markMaliciousByRecordIds(idsCaptor.capture());
        assertThat(idsCaptor.getValue()).containsExactly(104L);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
    }

    // ===================== 摘要刷新（无离群 / 无数据） =====================

    @Test
    @DisplayName("B08-UNIT-18: AUTO 未发现离群（清空旧标记后）仍必须刷新摘要，避免统计接口返回过期异常数")
    void autoWithNoOutliersShouldStillRefreshSummary() {
        stubScores(row(101L, 9311L, 1L, "20.00", 1), row(102L, 9311L, 2L, "24.00", 1));

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);

        verify(recordMapper).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        assertThat(lastStatus()).containsEntry("status", "SUCCESS");
    }

    @Test
    @DisplayName("B08-UNIT-19: 项目已无评分数据 → 清空标记、清缓存并刷新摘要（删除旧摘要行），任务 SUCCESS")
    void autoWithNoScoringDataShouldRefreshSummaryToEmpty() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(new ArrayList<>());

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);

        verify(recordMapper).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        List<Map<String, Object>> statuses = capturedStatuses();
        assertThat(statuses).hasSize(2);
        assertThat(statuses.get(1)).containsEntry("status", "SUCCESS").containsEntry("retryCount", 1);
    }

    // ===================== 失败 / 重试 / 可诊断性 =====================

    @Test
    @DisplayName("B08-UNIT-20: 首次尝试抛异常 → 第 2 次尝试成功，状态 SUCCESS 且 retryCount=2")
    void retryShouldSucceedOnSecondAttempt() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));
        when(recordMapper.clearMaliciousFlagByProjectId(PROJECT_ID))
                .thenThrow(new IllegalStateException("transient lock failure"))
                .thenReturn(4);

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);

        verify(recordMapper, times(2)).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper).markMaliciousByRecordIds(List.of(104L));
        verify(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);
        List<Map<String, Object>> statuses = capturedStatuses();
        assertThat(statuses).hasSize(2);
        assertThat(statuses.get(1)).containsEntry("status", "SUCCESS").containsEntry("retryCount", 2);
    }

    @Test
    @DisplayName("B08-UNIT-21: 两次尝试均失败 → 任务置 FAILED(retryCount=2, message=异常信息)，不向调用方抛异常，日志含 projectId/attempt")
    void twoFailuresShouldMarkTaskFailedAndLogContext() {
        logAppender = new ListAppender<>();
        logAppender.start();
        ((Logger) LoggerFactory.getLogger(TASK_LOGGER)).addAppender(logAppender);

        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));
        when(recordMapper.clearMaliciousFlagByProjectId(PROJECT_ID))
                .thenThrow(new IllegalStateException("db unavailable"));

        assertThatCode(() -> taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null))
                .as("异步任务内部失败不应向调用方抛出")
                .doesNotThrowAnyException();

        verify(recordMapper, times(2)).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper, never()).markMaliciousByRecordIds(anyList());
        verify(projectCacheUtil, never()).clearProjectStatisticsCache(anyLong());
        verify(summaryRebuildService, never()).rebuildProjectStatisticsSummary(anyLong());
        List<Map<String, Object>> statuses = capturedStatuses();
        assertThat(statuses).hasSize(2);
        assertThat(statuses.get(0)).containsEntry("status", "RUNNING").containsEntry("retryCount", 0);
        assertThat(statuses.get(1)).containsEntry("projectId", PROJECT_ID)
                .containsEntry("status", "FAILED")
                .containsEntry("message", "db unavailable")
                .containsEntry("retryCount", 2);

        List<String> lines = logAppender.list.stream()
                .map(e -> e.getFormattedMessage() + (e.getThrowableProxy() != null ? " | " + e.getThrowableProxy().getMessage() : ""))
                .toList();
        assertThat(lines).anyMatch(line -> line.contains("准备重试: projectId=9301, attempt=1") && line.contains("db unavailable"));
        assertThat(lines).anyMatch(line -> line.contains("准备重试: projectId=9301, attempt=2"));
        assertThat(lines).anyMatch(line -> line.contains("项目恶意标记失败: projectId=9301"));
    }

    @Test
    @DisplayName("B08-UNIT-22: 标记已更新但摘要重建失败 → 重试 2 次后任务 FAILED（摘要失败可通过任务状态诊断），不向调用方抛异常")
    void summaryRebuildFailureShouldRetryAndSurfaceAsFailedTask() {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                row(101L, 9311L, 1L, "20.00", 0),
                row(102L, 9311L, 2L, "20.00", 0),
                row(103L, 9311L, 3L, "20.00", 0),
                row(104L, 9311L, 4L, "5.00", 0)));
        org.mockito.Mockito.doThrow(new IllegalStateException("summary rebuild failed"))
                .when(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);

        assertThatCode(() -> taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null))
                .doesNotThrowAnyException();

        // 两次尝试均重新执行标记与摘要刷新（幂等重算）
        verify(recordMapper, times(2)).clearMaliciousFlagByProjectId(PROJECT_ID);
        verify(recordMapper, times(2)).markMaliciousByRecordIds(List.of(104L));
        verify(projectCacheUtil, times(2)).clearProjectStatisticsCache(PROJECT_ID);
        verify(summaryRebuildService, times(2)).rebuildProjectStatisticsSummary(PROJECT_ID);
        List<Map<String, Object>> statuses = capturedStatuses();
        assertThat(statuses).hasSize(2);
        assertThat(statuses.get(1)).containsEntry("status", "FAILED")
                .containsEntry("message", "summary rebuild failed")
                .containsEntry("retryCount", 2);
    }

    @Test
    @DisplayName("B08-UNIT-23: THRESHOLD 分支摘要重建失败 → 同样重试并置 FAILED（不再静默成功）")
    void thresholdSummaryRebuildFailureShouldSurfaceAsFailedTask() {
        when(recordMapper.markMaliciousByThreshold(PROJECT_ID, new BigDecimal("6.00"), new BigDecimal("24.00")))
                .thenReturn(3);
        org.mockito.Mockito.doThrow(new IllegalStateException("summary rebuild failed"))
                .when(summaryRebuildService).rebuildProjectStatisticsSummary(PROJECT_ID);

        taskService.rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "THRESHOLD", new BigDecimal("6.00"), new BigDecimal("24.00"));

        verify(recordMapper, times(2)).markMaliciousByThreshold(PROJECT_ID, new BigDecimal("6.00"), new BigDecimal("24.00"));
        verify(summaryRebuildService, times(2)).rebuildProjectStatisticsSummary(PROJECT_ID);
        List<Map<String, Object>> statuses = capturedStatuses();
        assertThat(statuses.get(1)).containsEntry("status", "FAILED")
                .containsEntry("message", "summary rebuild failed")
                .containsEntry("retryCount", 2);
    }

    // ===================== 辅助 =====================

    private void stubScores(Map<String, Object>... rows) {
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(rows));
    }

    private Map<String, Object> row(long recordId, long groupId, long userId, String total, int malicious) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recordId", recordId);
        row.put("groupId", groupId);
        row.put("userId", userId);
        row.put("totalScore", new BigDecimal(total));
        row.put("isMalicious", malicious);
        return row;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> capturedStatuses() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(projectCacheUtil, atLeastOnce()).cacheProjectMaliciousRebuildTaskStatus(eq(PROJECT_ID), captor.capture());
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object value : captor.getAllValues()) {
            result.add((Map<String, Object>) value);
        }
        return result;
    }

    private Map<String, Object> lastStatus() {
        List<Map<String, Object>> statuses = capturedStatuses();
        return statuses.get(statuses.size() - 1);
    }
}
