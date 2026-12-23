package com.eval.gameeval.integration.statistics;

import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordPageVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.ProjectStatisticsGroupSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsIndicatorSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsProjectSummary;
import com.eval.gameeval.models.entity.ProjectStatisticsScorerDistributionSummary;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * B08 统计摘要正确性集成测试（真实 MariaDB + Redis，同步异步执行器）。
 *
 * <p>覆盖：固定合成数据集下项目/小组/指标/评委统计摘要与原始评分记录聚合一致（BigDecimal 精度、边界值）、
 * 重复重算幂等、新增/修改/（DB 级）删除后的摘要更新、统计接口摘要路径与实时回退路径口径一致、
 * 统计接口与导出（CSV/异常记录 Excel）数据口径一致。</p>
 */
@Import(StatisticsIntegrationTestConfig.class)
@DisplayName("B08 统计摘要正确性集成测试")
class StatisticsSummaryConsistencyIntegrationTest extends AbstractStatisticsIntegrationTest {

    @Test
    @DisplayName("B08-STAT-01: 固定数据集重算 → 项目/小组/指标/评委摘要与原始记录聚合完全一致（含 2 位小数四舍五入与边界值）")
    void rebuildShouldProduceSummaryMatchingRawRecords() {
        // 先清空摘要表，确保由重算生成而非残留
        clearSummaryRows(PROJECT_THRESHOLD);

        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);

        // 黄金值（人工按口径计算，独立于 oracle 实现）：
        // 原始总分 28/24/20/16/4/32；评委2均分 17.333333，评委3均分 24.000000，总体均分 20.666667
        ProjectStatisticsProjectSummary projectSummary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(projectSummary).isNotNull();
        assertThat(projectSummary.getRawAverageScore()).isEqualByComparingTo("20.67");
        assertThat(projectSummary.getNormalizedAverageScore()).isEqualByComparingTo("20.67");
        assertThat(projectSummary.getProcessedAverageScore()).isEqualByComparingTo("18.89");
        assertThat(projectSummary.getAbnormalCount()).isEqualTo(3);
        assertThat(projectSummary.getSampleSize()).isEqualTo(6);
        assertThat(projectSummary.getValidSampleSize()).isEqualTo(3);

        Map<Long, ProjectStatisticsGroupSummary> groups = new LinkedHashMap<>();
        for (ProjectStatisticsGroupSummary row : summaryMapper.selectGroupSummaryByProjectId(PROJECT_THRESHOLD)) {
            groups.put(row.getGroupId(), row);
        }
        assertThat(groups).containsOnlyKeys(GROUP_A, GROUP_B, GROUP_C);
        // 组 A：28.00（恶意）+ 24.00（==上界，非恶意）
        assertThat(groups.get(GROUP_A).getRawAverageScore()).isEqualByComparingTo("26.00");
        assertThat(groups.get(GROUP_A).getNormalizedAverageScore()).isEqualByComparingTo("26.00");
        assertThat(groups.get(GROUP_A).getProcessedAverageScore()).isEqualByComparingTo("20.67");
        assertThat(groups.get(GROUP_A).getAbnormalCount()).isEqualTo(1);
        assertThat(groups.get(GROUP_A).getSampleSize()).isEqualTo(2);
        assertThat(groups.get(GROUP_A).getValidSampleSize()).isEqualTo(1);
        // 组 B：20.00 + 16.00
        assertThat(groups.get(GROUP_B).getRawAverageScore()).isEqualByComparingTo("18.00");
        assertThat(groups.get(GROUP_B).getNormalizedAverageScore()).isEqualByComparingTo("18.00");
        assertThat(groups.get(GROUP_B).getProcessedAverageScore()).isEqualByComparingTo("18.00");
        assertThat(groups.get(GROUP_B).getAbnormalCount()).isZero();
        assertThat(groups.get(GROUP_B).getSampleSize()).isEqualTo(2);
        assertThat(groups.get(GROUP_B).getValidSampleSize()).isEqualTo(2);
        // 组 C：4.00（<6 恶意）+ 32.00（>24 恶意）→ 有效样本为空时退回标准化均分
        assertThat(groups.get(GROUP_C).getRawAverageScore()).isEqualByComparingTo("18.00");
        assertThat(groups.get(GROUP_C).getNormalizedAverageScore()).isEqualByComparingTo("18.00");
        assertThat(groups.get(GROUP_C).getProcessedAverageScore()).isEqualByComparingTo("18.00");
        assertThat(groups.get(GROUP_C).getAbnormalCount()).isEqualTo(2);
        assertThat(groups.get(GROUP_C).getSampleSize()).isEqualTo(2);
        assertThat(groups.get(GROUP_C).getValidSampleSize()).isZero();

        Map<Long, ProjectStatisticsIndicatorSummary> indicators = new LinkedHashMap<>();
        for (ProjectStatisticsIndicatorSummary row : summaryMapper.selectIndicatorSummaryByProjectId(PROJECT_THRESHOLD)) {
            indicators.put(row.getIndicatorId(), row);
        }
        assertThat(indicators).containsOnlyKeys(INDICATOR_1, INDICATOR_2, INDICATOR_3);
        assertThat(indicators.get(INDICATOR_1).getRawAverageScore()).isEqualByComparingTo("6.00");
        assertThat(indicators.get(INDICATOR_1).getProcessedAverageScore()).isEqualByComparingTo("5.67");
        assertThat(indicators.get(INDICATOR_2).getRawAverageScore()).isEqualByComparingTo("12.00");
        assertThat(indicators.get(INDICATOR_2).getProcessedAverageScore()).isEqualByComparingTo("11.33");
        // 指标 3：评委2均分 2.333333、评委3均分 3.000000、指标均分 2.666667
        assertThat(indicators.get(INDICATOR_3).getRawAverageScore()).isEqualByComparingTo("2.67");
        assertThat(indicators.get(INDICATOR_3).getNormalizedAverageScore()).isEqualByComparingTo("2.67");
        assertThat(indicators.get(INDICATOR_3).getProcessedAverageScore()).isEqualByComparingTo("1.89");
        assertThat(indicators.get(INDICATOR_3).getAbnormalCount()).isEqualTo(3);
        assertThat(indicators.get(INDICATOR_3).getTotalAbnormalCount()).isEqualTo(3);
        assertThat(indicators.get(INDICATOR_3).getSampleSize()).isEqualTo(6);
        assertThat(indicators.get(INDICATOR_3).getValidSampleSize()).isEqualTo(3);

        Map<Long, ProjectStatisticsScorerDistributionSummary> scorers = new LinkedHashMap<>();
        for (ProjectStatisticsScorerDistributionSummary row :
                summaryMapper.selectScorerDistributionSummaryByProjectId(PROJECT_THRESHOLD)) {
            scorers.put(row.getUserId(), row);
        }
        assertThat(scorers).containsOnlyKeys(USER_2, USER_3);
        assertThat(scorers.get(USER_2).getScoreRange()).isEqualTo("4-28分");
        assertThat(scorers.get(USER_2).getCount()).isEqualTo(3);
        assertThat(scorers.get(USER_2).getUserName()).isEqualTo("测试管理员");
        assertThat(scorers.get(USER_3).getScoreRange()).isEqualTo("16-32分");
        assertThat(scorers.get(USER_3).getCount()).isEqualTo(3);

        // 与测试侧独立 oracle 全字段比对
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        // 重算完成后项目统计缓存被清除
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).isFalse();
    }

    @Test
    @DisplayName("B08-STAT-02: 重复重算幂等 → 摘要行数不增长、数值不变、无重复主键")
    void repeatedRebuildShouldBeIdempotent() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        int rowsAfterFirst = summaryRowCount(PROJECT_THRESHOLD);
        List<ProjectStatisticsProjectSummary> projectBefore = List.of(
                summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD));
        List<ProjectStatisticsGroupSummary> groupsBefore = summaryMapper.selectGroupSummaryByProjectId(PROJECT_THRESHOLD);
        List<ProjectStatisticsIndicatorSummary> indicatorsBefore =
                summaryMapper.selectIndicatorSummaryByProjectId(PROJECT_THRESHOLD);
        List<ProjectStatisticsScorerDistributionSummary> scorersBefore =
                summaryMapper.selectScorerDistributionSummaryByProjectId(PROJECT_THRESHOLD);

        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);

        assertThat(summaryRowCount(PROJECT_THRESHOLD)).isEqualTo(rowsAfterFirst).isEqualTo(1 + 3 + 3 + 2);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getRawAverageScore())
                .isEqualByComparingTo(projectBefore.get(0).getRawAverageScore());
        assertThat(summaryMapper.selectGroupSummaryByProjectId(PROJECT_THRESHOLD)).hasSize(groupsBefore.size());
        assertThat(summaryMapper.selectIndicatorSummaryByProjectId(PROJECT_THRESHOLD)).hasSize(indicatorsBefore.size());
        assertThat(summaryMapper.selectScorerDistributionSummaryByProjectId(PROJECT_THRESHOLD))
                .hasSize(scorersBefore.size());
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);

        // 再验证 AUTO 项目 9302 的幂等（8 条记录、5 名评委、边界值 19.00 不判恶意）
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_AUTO);
        assertSummaryMatchesOracle(PROJECT_AUTO);
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_AUTO);
        assertSummaryMatchesOracle(PROJECT_AUTO);
    }

    @Test
    @DisplayName("B08-STAT-03: 统计接口摘要路径与实时回退路径数据口径一致，且与 oracle 一致")
    void statisticsEndpointShouldMatchSummaryAndLiveFallback() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);

        ResponseVO<ProjectStatisticsVO> fromSummary = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(fromSummary.getCode()).isEqualTo(200);
        assertThat(fromSummary.getData()).isNotNull();
        assertThat(redisBaseUtil.hasKey(statsKey(PROJECT_THRESHOLD))).as("统计接口读取后应写入项目统计缓存").isTrue();
        assertStatisticsVoMatchesOracle(fromSummary.getData());

        // 清空摘要表与统计缓存 → 走实时计算回退路径
        clearSummaryRows(PROJECT_THRESHOLD);
        assertThat(summaryRowCount(PROJECT_THRESHOLD)).isZero();

        ResponseVO<ProjectStatisticsVO> fromFallback = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(fromFallback.getCode()).isEqualTo(200);
        assertThat(fromFallback.getData()).isNotNull();
        assertStatisticsVoMatchesOracle(fromFallback.getData());

        // 两条路径按业务主键归一后逐字段相等（回退路径按处理后均分倒序，摘要路径按 ID 升序，不比较列表顺序）
        assertThat(indexGroups(fromFallback.getData())).isEqualTo(indexGroups(fromSummary.getData()));
        assertThat(indexIndicators(fromFallback.getData())).isEqualTo(indexIndicators(fromSummary.getData()));
        assertThat(indexScorers(fromFallback.getData())).isEqualTo(indexScorers(fromSummary.getData()));

        // 再次调用命中回退路径写入的缓存，结果不变
        ResponseVO<ProjectStatisticsVO> cached = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(indexGroups(cached.getData())).isEqualTo(indexGroups(fromSummary.getData()));
    }

    @Test
    @DisplayName("B08-STAT-04: 新增评分（写路径 afterCommit）→ 摘要自动更新，缓存失效，再读结果与 DB 一致")
    void newScoreViaWritePathShouldRefreshSummary() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        seedCaches(PROJECT_THRESHOLD, USER_3);

        // 空小组 9314 新增 1 条评分：5.00 + 10.00 + 1.00 = 16.00（THRESHOLD [6,24] → 非恶意）
        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("16.00");
        assertThat(response.getData().getIsMalicious()).isZero();

        assertCachesCleared(PROJECT_THRESHOLD, USER_3);
        assertThat(countRecords(PROJECT_THRESHOLD)).isEqualTo(7);

        // 写路径 afterCommit 已同步触发重算：无需手工调用 rebuild
        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_THRESHOLD);
        assertThat(expected.project.sampleSize).isEqualTo(7);
        assertThat(expected.project.abnormalCount).isEqualTo(3);
        assertThat(expected.project.rawAverageScore).isEqualByComparingTo("20.00");
        assertThat(expected.project.processedAverageScore).isEqualByComparingTo("18.17");
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);

        ProjectStatisticsProjectSummary projectSummary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(projectSummary.getSampleSize()).isEqualTo(7);
        assertThat(projectSummary.getRawAverageScore()).isEqualByComparingTo("20.00");
        assertThat(projectSummary.getProcessedAverageScore()).isEqualByComparingTo("18.17");
        ProjectStatisticsGroupSummary newGroup = summaryMapper.selectGroupSummaryByProjectId(PROJECT_THRESHOLD).stream()
                .filter(row -> GROUP_EMPTY == row.getGroupId()).findFirst().orElse(null);
        assertThat(newGroup).isNotNull();
        assertThat(newGroup.getRawAverageScore()).isEqualByComparingTo("16.00");
        assertThat(newGroup.getNormalizedAverageScore()).isEqualByComparingTo("14.00");
        assertThat(newGroup.getProcessedAverageScore()).isEqualByComparingTo("14.00");
        assertThat(newGroup.getAbnormalCount()).isZero();
        assertThat(newGroup.getSampleSize()).isEqualTo(1);
        assertThat(newGroup.getValidSampleSize()).isEqualTo(1);

        // 统计接口与用户打分页缓存重建后与 DB 一致
        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertStatisticsVoMatchesOracle(statistics.getData());
        assertThat(indexGroups(statistics.getData())).containsKey(GROUP_EMPTY);

        ResponseVO<ScoringRecordPageVO> page = scoringRecordService.getUserProjectRecords(
                USER_3, PROJECT_THRESHOLD, pageQuery(null, 1, 10));
        assertThat(page.getCode()).isEqualTo(200);
        assertThat(page.getData().getTotal()).isEqualTo(4);
        assertThat(page.getData().getList()).extracting(ScoringRecordVO::getTotalScore)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactlyInAnyOrder(new BigDecimal("24.00"), new BigDecimal("16.00"),
                        new BigDecimal("32.00"), new BigDecimal("16.00"));
        assertThat(redisBaseUtil.hasKey(pageKey(PROJECT_THRESHOLD, USER_3, null, 1, 10))).isTrue();
    }

    @Test
    @DisplayName("B08-STAT-05: 修改评分（28.00 恶意 → 7.00 非恶意）→ 异常计数/处理后均分/标准化均分同步更新")
    void modifiedScoreViaWritePathShouldRefreshSummary() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        seedCaches(PROJECT_THRESHOLD, USER_2);
        // 修改前：u2 组 9311 为 28.00（>24 恶意）
        assertThat(intValue(record(PROJECT_THRESHOLD, GROUP_A, USER_2).get("isMalicious"))).isEqualTo(1);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getAbnormalCount()).isEqualTo(3);

        // 修改为 2.00 + 4.00 + 1.00 = 7.00（[6,24] 内 → 非恶意）
        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_THRESHOLD, GROUP_A, USER_2, "2.00", "4.00", "1.00");
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("修改成功");
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("7.00");
        assertThat(response.getData().getIsMalicious()).isZero();

        assertCachesCleared(PROJECT_THRESHOLD, USER_2);
        assertThat(countRecords(PROJECT_THRESHOLD)).as("修改不应新增主记录").isEqualTo(6);
        Map<String, Object> updatedRecord = record(PROJECT_THRESHOLD, GROUP_A, USER_2);
        assertThat(decimalValue(updatedRecord.get("totalScore"))).isEqualByComparingTo("7.00");
        assertThat(intValue(updatedRecord.get("isMalicious"))).isZero();

        // oracle 与黄金值：总分 7+24+20+16+4+32=103，均值 17.166667；异常 2 条；有效 4 条
        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_THRESHOLD);
        assertThat(expected.project.abnormalCount).isEqualTo(2);
        assertThat(expected.project.sampleSize).isEqualTo(6);
        assertThat(expected.project.validSampleSize).isEqualTo(4);
        assertThat(expected.project.rawAverageScore).isEqualByComparingTo("17.17");
        assertThat(expected.project.processedAverageScore).isEqualByComparingTo("16.75");
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getAbnormalCount()).isEqualTo(2);
        assertThat(summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD).getProcessedAverageScore())
                .isEqualByComparingTo("16.75");

        // 统计接口读取到更新后的值（非旧缓存）
        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertStatisticsVoMatchesOracle(statistics.getData());
        assertThat(indexGroups(statistics.getData()).get(GROUP_A)).containsEntry("rawAverageScore", new BigDecimal("15.50"));
    }

    @Test
    @DisplayName("B08-STAT-06: 记录被移除（业务无删除接口，DB 级删除后手工重算）→ 摘要移除对应样本且统计一致")
    void rebuildShouldReflectRemovedRecord() {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        // 业务未提供评分删除接口（无 DELETE 端点）；模拟数据清理/级联删除后手工重算的场景
        jdbcTemplate.update("DELETE FROM scoring_record WHERE id = ?", 9305L);
        assertThat(countRecords(PROJECT_THRESHOLD)).isEqualTo(5);

        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);

        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_THRESHOLD);
        assertThat(expected.project.sampleSize).isEqualTo(5);
        assertThat(expected.project.abnormalCount).isEqualTo(2);
        assertThat(expected.project.rawAverageScore).isEqualByComparingTo("24.00");
        assertThat(expected.groups).containsKey(GROUP_C).containsKey(GROUP_A);
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);

        ProjectStatisticsProjectSummary projectSummary = summaryMapper.selectProjectSummaryByProjectId(PROJECT_THRESHOLD);
        assertThat(projectSummary.getSampleSize()).isEqualTo(5);
        assertThat(projectSummary.getAbnormalCount()).isEqualTo(2);
        assertThat(projectSummary.getRawAverageScore()).isEqualByComparingTo("24.00");
        ProjectStatisticsGroupSummary groupC = summaryMapper.selectGroupSummaryByProjectId(PROJECT_THRESHOLD).stream()
                .filter(row -> GROUP_C == row.getGroupId()).findFirst().orElse(null);
        assertThat(groupC).isNotNull();
        assertThat(groupC.getSampleSize()).isEqualTo(1);
        assertThat(groupC.getAbnormalCount()).isEqualTo(1);
        assertThat(groupC.getRawAverageScore()).isEqualByComparingTo("32.00");
        assertThat(groupC.getProcessedAverageScore()).isEqualByComparingTo("32.00");

        ResponseVO<ProjectStatisticsVO> statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertStatisticsVoMatchesOracle(statistics.getData());
        assertThat(indexGroups(statistics.getData()).get(GROUP_C)).containsEntry("sampleSize", 1);
    }

    @Test
    @DisplayName("B08-STAT-07: 导出（CSV 明细 / 异常记录 Excel）与摘要表、原始记录口径一致")
    void exportsShouldUseSameDataBasisAsSummary() throws Exception {
        projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummary(PROJECT_THRESHOLD);
        ProjectStatisticsVO statistics = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD).getData();
        int summaryAbnormal = statistics.getIndicatorAverage().stream()
                .map(ProjectStatisticsVO.IndicatorAverageVO::getAbnormalCount)
                .max(Integer::compareTo).orElse(0);
        assertThat(summaryAbnormal).isEqualTo(3);

        // 1) 明细 CSV：6 条评分 + 表头；每行指标分/总分与 DB 一致，总分之和 = 原始均分 * 样本数
        MockHttpServletResponse csvResponse = new MockHttpServletResponse();
        projectStatisticsService.exportProjectData(USER_2, PROJECT_THRESHOLD, "csv", csvResponse);
        assertThat(csvResponse.getStatus()).isEqualTo(200);
        String csv = new String(csvResponse.getContentAsByteArray(), StandardCharsets.UTF_8).trim();
        List<String> lines = Arrays.asList(csv.split("\\r?\\n"));
        assertThat(lines).hasSize(1 + 6);
        assertThat(lines.get(0)).contains("项目名称", "小组名称", "打分用户", "总分");
        BigDecimal exportedTotalSum = BigDecimal.ZERO;
        Map<String, List<String>> rowsByGroupAndUser = new LinkedHashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] cells = line.split(",", -1);
            assertThat(cells).hasSize(8);
            rowsByGroupAndUser.put(cells[1] + "|" + cells[2], Arrays.asList(cells));
            exportedTotalSum = exportedTotalSum.add(new BigDecimal(cells[7]));
        }
        assertThat(exportedTotalSum).isEqualByComparingTo("124.00");
        assertThat(rowsByGroupAndUser).hasSize(6);
        assertThat(rowsByGroupAndUser.get("统计小组A|测试管理员")).containsExactly(
                "统计测试项目-阈值规则", "统计小组A", "测试管理员",
                rowsByGroupAndUser.get("统计小组A|测试管理员").get(3), "8.00", "16.00", "4.00", "28.00");
        assertThat(rowsByGroupAndUser.get("统计小组C|测试评审用户")).containsExactly(
                "统计测试项目-阈值规则", "统计小组C", "测试评审用户",
                rowsByGroupAndUser.get("统计小组C|测试评审用户").get(3), "9.00", "18.00", "5.00", "32.00");

        // 2) 异常记录 Excel：数据行数 = 摘要 abnormal_count = DB is_malicious=1 记录数
        assertThat(countMalicious(PROJECT_THRESHOLD)).isEqualTo(summaryAbnormal);
        MockHttpServletResponse abnormalResponse = new MockHttpServletResponse();
        projectStatisticsService.exportAbnormalScoringRecords(USER_2, PROJECT_THRESHOLD, abnormalResponse);
        assertThat(abnormalResponse.getStatus()).isEqualTo(200);
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(abnormalResponse.getContentAsByteArray()))) {
            Sheet sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum() + 1).isEqualTo(1 + summaryAbnormal);
            assertThat(sheet.getRow(0).getLastCellNum()).isEqualTo((short) 12);
            List<BigDecimal> exportedRaw = new ArrayList<>();
            List<BigDecimal> exportedNormalized = new ArrayList<>();
            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                exportedRaw.add(cellDecimal(row.getCell(6)));
                exportedNormalized.add(cellDecimal(row.getCell(7)));
            }
            // 异常记录：9301(28.00→31.33)、9305(4.00→7.33)、9306(32.00→28.67)
            assertThat(exportedRaw).usingElementComparator(BigDecimal::compareTo)
                    .containsExactlyInAnyOrder(new BigDecimal("28.00"), new BigDecimal("4.00"), new BigDecimal("32.00"));
            assertThat(exportedNormalized).usingElementComparator(BigDecimal::compareTo)
                    .containsExactlyInAnyOrder(new BigDecimal("31.33"), new BigDecimal("7.33"), new BigDecimal("28.67"));
        }

        // 3) 异常记录均来自摘要统计的异常样本（原始均分剔除异常后 = 处理后均分口径的来源）
        assertSummaryMatchesOracle(PROJECT_THRESHOLD);
    }

    // ===================== 断言辅助 =====================

    private void assertStatisticsVoMatchesOracle(ProjectStatisticsVO vo) {
        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_THRESHOLD);
        assertThat(vo).isNotNull();
        assertThat(vo.getGroupAverage()).hasSize(expected.groups.size());
        Map<Long, ProjectStatisticsVO.GroupAverageVO> groups = groupVos(vo);
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.groups.entrySet()) {
            ProjectStatisticsVO.GroupAverageVO actual = groups.get(entry.getKey());
            assertThat(actual).as("统计接口小组 %s", entry.getKey()).isNotNull();
            assertThat(actual.getGroupName()).isEqualTo(expected.groupNames.get(entry.getKey()));
            assertThat(actual.getRawAverageScore()).isEqualByComparingTo(entry.getValue().rawAverageScore);
            assertThat(actual.getNormalizedAverageScore()).isEqualByComparingTo(entry.getValue().normalizedAverageScore);
            assertThat(actual.getProcessedAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAbnormalCount()).isEqualTo(entry.getValue().abnormalCount);
            assertThat(actual.getSampleSize()).isEqualTo(entry.getValue().sampleSize);
            assertThat(actual.getValidSampleSize()).isEqualTo(entry.getValue().validSampleSize);
        }
        assertThat(vo.getIndicatorAverage()).hasSize(expected.indicators.size());
        Map<Long, ProjectStatisticsVO.IndicatorAverageVO> indicators = indicatorVos(vo);
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.indicators.entrySet()) {
            ProjectStatisticsVO.IndicatorAverageVO actual = indicators.get(entry.getKey());
            assertThat(actual).as("统计接口指标 %s", entry.getKey()).isNotNull();
            assertThat(actual.getIndicatorName()).isEqualTo(expected.indicatorNames.get(entry.getKey()));
            assertThat(actual.getRawAverageScore()).isEqualByComparingTo(entry.getValue().rawAverageScore);
            assertThat(actual.getNormalizedAverageScore()).isEqualByComparingTo(entry.getValue().normalizedAverageScore);
            assertThat(actual.getProcessedAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAbnormalCount()).isEqualTo(entry.getValue().abnormalCount);
            assertThat(actual.getTotalAbnormalCount()).isEqualTo(entry.getValue().abnormalCount);
            assertThat(actual.getSampleSize()).isEqualTo(entry.getValue().sampleSize);
            assertThat(actual.getValidSampleSize()).isEqualTo(entry.getValue().validSampleSize);
        }
        assertThat(vo.getScorerDistribution()).hasSize(expected.scorers.size());
        Map<Long, ProjectStatisticsVO.ScorerDistributionVO> scorers = scorerVos(vo);
        for (Map.Entry<Long, StatisticsOracle.ExpectedScorer> entry : expected.scorers.entrySet()) {
            ProjectStatisticsVO.ScorerDistributionVO actual = scorers.get(entry.getKey());
            assertThat(actual).as("统计接口评委 %s", entry.getKey()).isNotNull();
            assertThat(actual.getUserName()).isEqualTo(entry.getValue().userName);
            assertThat(actual.getScoreRange()).isEqualTo(entry.getValue().scoreRange);
            assertThat(actual.getCount()).isEqualTo(entry.getValue().count);
        }
    }

    private Map<Long, ProjectStatisticsVO.GroupAverageVO> groupVos(ProjectStatisticsVO vo) {
        Map<Long, ProjectStatisticsVO.GroupAverageVO> result = new LinkedHashMap<>();
        for (ProjectStatisticsVO.GroupAverageVO group : vo.getGroupAverage()) {
            result.put(group.getGroupId(), group);
        }
        return result;
    }

    private Map<Long, ProjectStatisticsVO.IndicatorAverageVO> indicatorVos(ProjectStatisticsVO vo) {
        Map<Long, ProjectStatisticsVO.IndicatorAverageVO> result = new LinkedHashMap<>();
        for (ProjectStatisticsVO.IndicatorAverageVO indicator : vo.getIndicatorAverage()) {
            result.put(indicator.getIndicatorId(), indicator);
        }
        return result;
    }

    private Map<Long, ProjectStatisticsVO.ScorerDistributionVO> scorerVos(ProjectStatisticsVO vo) {
        Map<Long, ProjectStatisticsVO.ScorerDistributionVO> result = new LinkedHashMap<>();
        for (ProjectStatisticsVO.ScorerDistributionVO scorer : vo.getScorerDistribution()) {
            result.put(scorer.getUserId(), scorer);
        }
        return result;
    }

    private Map<Long, Map<String, Object>> indexGroups(ProjectStatisticsVO vo) {
        Map<Long, Map<String, Object>> result = new LinkedHashMap<>();
        for (ProjectStatisticsVO.GroupAverageVO group : vo.getGroupAverage()) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("groupName", group.getGroupName());
            values.put("rawAverageScore", group.getRawAverageScore());
            values.put("normalizedAverageScore", group.getNormalizedAverageScore());
            values.put("processedAverageScore", group.getProcessedAverageScore());
            values.put("averageScore", group.getAverageScore());
            values.put("abnormalCount", group.getAbnormalCount());
            values.put("sampleSize", group.getSampleSize());
            values.put("validSampleSize", group.getValidSampleSize());
            result.put(group.getGroupId(), values);
        }
        return result;
    }

    private Map<Long, Map<String, Object>> indexIndicators(ProjectStatisticsVO vo) {
        Map<Long, Map<String, Object>> result = new LinkedHashMap<>();
        for (ProjectStatisticsVO.IndicatorAverageVO indicator : vo.getIndicatorAverage()) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("indicatorName", indicator.getIndicatorName());
            values.put("rawAverageScore", indicator.getRawAverageScore());
            values.put("normalizedAverageScore", indicator.getNormalizedAverageScore());
            values.put("processedAverageScore", indicator.getProcessedAverageScore());
            values.put("averageScore", indicator.getAverageScore());
            values.put("abnormalCount", indicator.getAbnormalCount());
            values.put("totalAbnormalCount", indicator.getTotalAbnormalCount());
            values.put("sampleSize", indicator.getSampleSize());
            values.put("validSampleSize", indicator.getValidSampleSize());
            result.put(indicator.getIndicatorId(), values);
        }
        return result;
    }

    private Map<Long, Map<String, Object>> indexScorers(ProjectStatisticsVO vo) {
        Map<Long, Map<String, Object>> result = new LinkedHashMap<>();
        for (ProjectStatisticsVO.ScorerDistributionVO scorer : vo.getScorerDistribution()) {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("userName", scorer.getUserName());
            values.put("scoreRange", scorer.getScoreRange());
            values.put("count", scorer.getCount());
            result.put(scorer.getUserId(), values);
        }
        return result;
    }

    private BigDecimal cellDecimal(Cell cell) {
        if (cell == null) {
            return null;
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            return BigDecimal.valueOf(cell.getNumericCellValue());
        }
        String text = cell.getStringCellValue().trim();
        return text.isEmpty() ? null : new BigDecimal(text);
    }
}
