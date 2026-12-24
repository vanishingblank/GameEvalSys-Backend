package com.eval.gameeval.statistics;

import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.mapper.ProjectStatisticsSummaryMapper;
import com.eval.gameeval.mapper.ScoringRecordMapper;
import com.eval.gameeval.models.entity.ProjectStatisticsGroupSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsIndicatorSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsScorerDistributionSummary;
import com.eval.gameeval.service.impl.ProjectStatisticsSummaryRebuildService;
import com.eval.gameeval.util.ProjectCacheUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 统计摘要重建服务契约测试（纯单元测试，Mockito 模拟 Mapper/缓存）。
 *
 * <p>锁定 Issue #46 引入的项目级串行化契约：</p>
 * <ul>
 *   <li>同项目摘要重建必须在事务内<b>先</b>调用 {@code ProjectMapper.lockProjectByIdForUpdate}（项目行
 *       {@code SELECT ... FOR UPDATE}），再执行任何读取、DELETE 或 upsert；</li>
 *   <li>{@code projectId == null} 或项目不存在/已逻辑删除（锁查询返回 {@code null}）时跳过重建，
 *       不读取评分数据、不写摘要表、不清缓存，也不抛出异常；</li>
 *   <li>项目存在但无评分数据时仍清理旧摘要并清缓存（空项目清理语义保持不变）。</li>
 * </ul>
 *
 * <p>真实 MariaDB 上的锁阻塞/并发行为由 {@code AsyncRebuildConsistencyIntegrationTest} 的 B08-ASYNC-03/04/05 覆盖。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("B08 统计摘要重建服务契约测试（项目行锁串行化）")
class ProjectStatisticsSummaryRebuildContractTest {

    private static final long PROJECT_ID = 9301L;
    private static final long GROUP_ID = 9311L;
    private static final long INDICATOR_ID = 9301L;
    private static final long USER_ID = 2L;

    @Mock
    private ProjectMapper projectMapper;

    @Mock
    private ScoringRecordMapper recordMapper;

    @Mock
    private ProjectStatisticsSummaryMapper summaryMapper;

    @Mock
    private ProjectCacheUtil projectCacheUtil;

    @InjectMocks
    private ProjectStatisticsSummaryRebuildService rebuildService;

    @Test
    @DisplayName("B08-SUM-01: projectId 为 null 或锁查询返回 null（项目不存在/已逻辑删除）→ 跳过重建、无任何读写")
    void nullProjectIdOrLockReturningNullShouldSkipRebuild() {
        rebuildService.rebuildProjectStatisticsSummary(null);
        rebuildService.rebuildProjectStatisticsSummaryAsync(null);
        verifyNoInteractions(projectMapper, recordMapper, summaryMapper, projectCacheUtil);

        when(projectMapper.lockProjectByIdForUpdate(PROJECT_ID)).thenReturn(null);

        rebuildService.rebuildProjectStatisticsSummary(PROJECT_ID);
        rebuildService.rebuildProjectStatisticsSummaryAsync(PROJECT_ID);

        verify(projectMapper, org.mockito.Mockito.times(2)).lockProjectByIdForUpdate(PROJECT_ID);
        verify(projectMapper, never()).selectById(anyLong());
        verify(projectMapper, never()).selectAllActiveProjectIds();
        verifyNoInteractions(recordMapper, summaryMapper, projectCacheUtil);
    }

    @Test
    @DisplayName("B08-SUM-02: 项目行锁为事务首条 SQL → 先于评分读取、摘要 DELETE/upsert，最后清统计缓存")
    void projectRowLockShouldBeFirstAndPrecedeAllReadsWrites() {
        when(projectMapper.lockProjectByIdForUpdate(PROJECT_ID)).thenReturn(PROJECT_ID);
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of(
                groupScoreRow(101L, GROUP_ID, "统计小组A", USER_ID, "16.00", 0)));
        when(recordMapper.selectIndicatorScoreDetails(PROJECT_ID)).thenReturn(List.of(
                indicatorScoreRow(201L, INDICATOR_ID, "统计指标-功能", USER_ID, "5.00", 0)));
        when(recordMapper.selectScorerDistribution(PROJECT_ID)).thenReturn(List.of(
                scorerDistRow(USER_ID, "测试管理员", "16.00", "16.00", 1)));

        rebuildService.rebuildProjectStatisticsSummary(PROJECT_ID);

        InOrder inOrder = inOrder(projectMapper, recordMapper, summaryMapper, projectCacheUtil);
        inOrder.verify(projectMapper).lockProjectByIdForUpdate(PROJECT_ID);
        inOrder.verify(recordMapper).selectGroupScoreDetails(PROJECT_ID);
        inOrder.verify(recordMapper).selectIndicatorScoreDetails(PROJECT_ID);
        inOrder.verify(recordMapper).selectScorerDistribution(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteProjectSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteGroupSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteIndicatorSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteScorerDistributionSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).upsertProjectSummary(any());
        inOrder.verify(summaryMapper).batchUpsertGroupSummaries(anyList());
        inOrder.verify(summaryMapper).batchUpsertIndicatorSummaries(anyList());
        inOrder.verify(summaryMapper).batchUpsertScorerDistributionSummaries(anyList());
        inOrder.verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        verify(projectMapper, never()).selectById(anyLong());

        ArgumentCaptor<ProjectStatisticsProjectSummary> projectCaptor =
                ArgumentCaptor.forClass(ProjectStatisticsProjectSummary.class);
        verify(summaryMapper).upsertProjectSummary(projectCaptor.capture());
        ProjectStatisticsProjectSummary projectSummary = projectCaptor.getValue();
        assertThat(projectSummary.getProjectId()).isEqualTo(PROJECT_ID);
        assertThat(projectSummary.getRawAverageScore()).isEqualByComparingTo("16.00");
        assertThat(projectSummary.getSampleSize()).isEqualTo(1);
        assertThat(projectSummary.getAbnormalCount()).isZero();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ProjectStatisticsGroupSummary>> groupCaptor = ArgumentCaptor.forClass(List.class);
        verify(summaryMapper).batchUpsertGroupSummaries(groupCaptor.capture());
        assertThat(groupCaptor.getValue()).singleElement().satisfies(row -> {
            assertThat(row.getGroupId()).isEqualTo(GROUP_ID);
            assertThat(row.getGroupName()).isEqualTo("统计小组A");
            assertThat(row.getRawAverageScore()).isEqualByComparingTo("16.00");
        });

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ProjectStatisticsIndicatorSummary>> indicatorCaptor = ArgumentCaptor.forClass(List.class);
        verify(summaryMapper).batchUpsertIndicatorSummaries(indicatorCaptor.capture());
        assertThat(indicatorCaptor.getValue()).singleElement().satisfies(row -> {
            assertThat(row.getIndicatorId()).isEqualTo(INDICATOR_ID);
            assertThat(row.getIndicatorName()).isEqualTo("统计指标-功能");
            assertThat(row.getRawAverageScore()).isEqualByComparingTo("5.00");
        });

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ProjectStatisticsScorerDistributionSummary>> scorerCaptor = ArgumentCaptor.forClass(List.class);
        verify(summaryMapper).batchUpsertScorerDistributionSummaries(scorerCaptor.capture());
        assertThat(scorerCaptor.getValue()).singleElement().satisfies(row -> {
            assertThat(row.getUserId()).isEqualTo(USER_ID);
            assertThat(row.getUserName()).isEqualTo("测试管理员");
            assertThat(row.getScoreRange()).isEqualTo("16分");
            assertThat(row.getCount()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("B08-SUM-03: 项目存在但无评分数据 → 获锁后仍清理四张摘要表旧行并清缓存，不写任何摘要行")
    void lockedProjectWithoutScoresShouldClearStaleSummaryRows() {
        when(projectMapper.lockProjectByIdForUpdate(PROJECT_ID)).thenReturn(PROJECT_ID);
        when(recordMapper.selectGroupScoreDetails(PROJECT_ID)).thenReturn(List.of());
        when(recordMapper.selectIndicatorScoreDetails(PROJECT_ID)).thenReturn(List.of());
        when(recordMapper.selectScorerDistribution(PROJECT_ID)).thenReturn(List.of());

        rebuildService.rebuildProjectStatisticsSummary(PROJECT_ID);

        InOrder inOrder = inOrder(projectMapper, recordMapper, summaryMapper, projectCacheUtil);
        inOrder.verify(projectMapper).lockProjectByIdForUpdate(PROJECT_ID);
        inOrder.verify(recordMapper).selectGroupScoreDetails(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteProjectSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteGroupSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteIndicatorSummaryByProjectId(PROJECT_ID);
        inOrder.verify(summaryMapper).deleteScorerDistributionSummaryByProjectId(PROJECT_ID);
        inOrder.verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);

        verify(summaryMapper, never()).upsertProjectSummary(any());
        verify(summaryMapper, never()).batchUpsertGroupSummaries(anyList());
        verify(summaryMapper, never()).batchUpsertIndicatorSummaries(anyList());
        verify(summaryMapper, never()).batchUpsertScorerDistributionSummaries(anyList());
    }

    private Map<String, Object> groupScoreRow(Long recordId, Long groupId, String groupName,
                                              Long userId, String totalScore, int isMalicious) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recordId", recordId);
        row.put("groupId", groupId);
        row.put("groupName", groupName);
        row.put("userId", userId);
        row.put("totalScore", new BigDecimal(totalScore));
        row.put("isMalicious", isMalicious);
        return row;
    }

    private Map<String, Object> indicatorScoreRow(Long recordId, Long indicatorId, String indicatorName,
                                                  Long userId, String score, int isMalicious) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recordId", recordId);
        row.put("indicatorId", indicatorId);
        row.put("indicatorName", indicatorName);
        row.put("userId", userId);
        row.put("score", new BigDecimal(score));
        row.put("isMalicious", isMalicious);
        return row;
    }

    private Map<String, Object> scorerDistRow(Long userId, String userName, String minScore, String maxScore, int count) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("userId", userId);
        row.put("userName", userName);
        row.put("minScore", new BigDecimal(minScore));
        row.put("maxScore", new BigDecimal(maxScore));
        row.put("count", count);
        return row;
    }
}
