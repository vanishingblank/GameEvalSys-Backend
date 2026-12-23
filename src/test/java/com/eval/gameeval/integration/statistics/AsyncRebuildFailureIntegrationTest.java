package com.eval.gameeval.integration.statistics;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.service.impl.ProjectStatisticsSummaryRebuildService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * B08 异步重算失败的故障注入集成测试（真实 MariaDB + Redis，同步异步执行器，重算 Bean 以 {@code @MockBean} 注入故障）。
 *
 * <p>覆盖（对应 Issue #32 验收“异步重算失败可诊断、可恢复”）——当统计汇总重算抛出异常时：</p>
 * <ul>
 *   <li>评分主流程已提交成功：响应 200、主记录/明细落库、目标缓存已清；</li>
 *   <li>THRESHOLD 场景：afterCommit 安全包装捕获并记录日志（动作描述 + 异常信息 + projectId），
 *       不产生任务状态键（统计汇总重建本身没有独立任务键，属已知缺口，仅日志可诊断）；</li>
 *   <li>AUTO 场景：恶意标记任务重试 2 次后置 FAILED（retryCount=2、message=异常信息），日志含 projectId/attempt；</li>
 *   <li>摘要行缺失时统计接口回退实时计算，仍返回与 oracle 一致的数据（不返回空/旧统计）；</li>
 *   <li>失败恢复：任务内重试由 B08-UNIT-20 覆盖；真实服务在故障解除后重新触发可恢复由 B08-ASYNC 系列覆盖；
 *       本类 {@code @MockBean} 场景不验证真实重建（不会写摘要表）。</li>
 * </ul>
 */
@Import(StatisticsIntegrationTestConfig.class)
@DisplayName("B08 异步重算失败与可诊断性集成测试")
class AsyncRebuildFailureIntegrationTest extends AbstractStatisticsIntegrationTest {

    private static final String MALICIOUS_TASK_LOGGER =
            "com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService";
    private static final String SCORING_SERVICE_LOGGER =
            "com.eval.gameeval.service.impl.ScoringRecordServiceImpl";

    private static final String FAULT_MESSAGE = "fault-injection: summary rebuild failed";

    @MockBean
    private ProjectStatisticsSummaryRebuildService summaryRebuildMock;

    @Test
    @DisplayName("B08-FAIL-01: THRESHOLD 写路径统计重建抛异常 → 评分已提交、缓存已清、日志含 projectId/动作/异常；接口回退实时口径正确")
    void thresholdSummaryRebuildFailureShouldKeepScoreCommittedAndBeDiagnosable() {
        doThrow(new IllegalStateException(FAULT_MESSAGE + " for projectId=9301"))
                .when(summaryRebuildMock).rebuildProjectStatisticsSummaryAsync(anyLong());
        ListAppender<ILoggingEvent> logs = attachLog(SCORING_SERVICE_LOGGER);
        seedCaches(PROJECT_THRESHOLD, USER_3);

        ResponseVO<ScoringRecordVO> response = submitScore(
                PROJECT_THRESHOLD, GROUP_EMPTY, USER_3, "5.00", "10.00", "1.00");

        // 1) 主流程已提交成功
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("提交成功");
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("16.00");
        assertThat(countRecords(PROJECT_THRESHOLD)).isEqualTo(7);
        assertThat(countDetails(PROJECT_THRESHOLD)).isEqualTo(21);
        Map<String, Object> committed = record(PROJECT_THRESHOLD, GROUP_EMPTY, USER_3);
        assertThat(committed).isNotNull();
        assertThat(decimalValue(committed.get("totalScore"))).isEqualByComparingTo("16.00");
        assertThat(intValue(committed.get("isMalicious"))).isZero();

        // 2) 缓存已在 afterCommit 清除；统计重建抛异常，未写入摘要；THRESHOLD 不产生恶意任务状态键
        assertCachesCleared(PROJECT_THRESHOLD, USER_3);
        assertThat(summaryRowCount(PROJECT_THRESHOLD)).isZero();
        assertThat(taskStatus(PROJECT_THRESHOLD)).isNull();
        verify(summaryRebuildMock, times(1)).rebuildProjectStatisticsSummaryAsync(PROJECT_THRESHOLD);

        // 3) 日志可诊断：提交成功含 projectId；afterCommit 失败日志含动作描述与异常信息
        List<String> lines = logLines(logs);
        assertThat(lines).anyMatch(line -> line.contains("提交打分成功") && line.contains("projectId=9301"));
        assertThat(lines).anyMatch(line -> line.contains("事务提交后执行失败（评分数据已提交，不影响正确性）: 触发项目统计汇总重建")
                && line.contains(FAULT_MESSAGE) && line.contains("projectId=9301"));

        // 4) 摘要缺失 → 统计接口回退实时计算（口径与摘要路径一致，见 B08-STAT-03/04）：7 样本、3 恶意
        ResponseVO<ProjectStatisticsVO> fallback = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_THRESHOLD);
        assertThat(fallback.getCode()).isEqualTo(200);
        assertThat(fallback.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            assertThat(indicator.getSampleSize()).isEqualTo(7);
            assertThat(indicator.getAbnormalCount()).isEqualTo(3);
            assertThat(indicator.getValidSampleSize()).isEqualTo(4);
        });
        Map<Long, ProjectStatisticsVO.IndicatorAverageVO> indicatorById = new LinkedHashMap<>();
        for (ProjectStatisticsVO.IndicatorAverageVO indicator : fallback.getData().getIndicatorAverage()) {
            indicatorById.put(indicator.getIndicatorId(), indicator);
        }
        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_THRESHOLD);
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.indicators.entrySet()) {
            ProjectStatisticsVO.IndicatorAverageVO actual = indicatorById.get(entry.getKey());
            assertThat(actual).isNotNull();
            assertThat(actual.getRawAverageScore()).isEqualByComparingTo(entry.getValue().rawAverageScore);
            assertThat(actual.getProcessedAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAbnormalCount()).isEqualTo(entry.getValue().abnormalCount);
        }
        // 指标 9301：原始 8/6/1/7/5/9/5，有效标准化分 6.86/6.36/4.36/4.36 → 5.49（与摘要口径一致）
        assertThat(indicatorById.get(INDICATOR_1).getProcessedAverageScore()).isEqualByComparingTo("5.49");
    }

    @Test
    @DisplayName("B08-FAIL-02: AUTO 写路径统计重建抛异常 → 恶意任务重试 2 次置 FAILED（message/retryCount/日志），主流程已提交、回退口径正确")
    void autoSummaryRebuildFailureShouldSurfaceAsFailedTask() {
        doThrow(new IllegalStateException(FAULT_MESSAGE + " for projectId=9302"))
                .when(summaryRebuildMock).rebuildProjectStatisticsSummaryAsync(anyLong());
        doThrow(new IllegalStateException(FAULT_MESSAGE + " for projectId=9302"))
                .when(summaryRebuildMock).rebuildProjectStatisticsSummary(anyLong());
        ListAppender<ILoggingEvent> taskLogs = attachLog(MALICIOUS_TASK_LOGGER);
        ListAppender<ILoggingEvent> scoringLogs = attachLog(SCORING_SERVICE_LOGGER);

        // 组 9314 预置 3 条 20.00，第 4 条提交 5.00 构成 AUTO 离群
        insertRecord(9321L, USER_1, "20.00");
        insertRecord(9322L, USER_2, "20.00");
        insertRecord(9323L, USER_3, "20.00");
        seedCaches(PROJECT_AUTO, USER_4);

        ResponseVO<ScoringRecordVO> response = submitScore(PROJECT_AUTO, GROUP_EMPTY, USER_4, "1.00", "3.00", "1.00");

        // 1) 主流程提交成功，AUTO 事务内标记离群
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("5.00");
        assertThat(response.getData().getIsMalicious()).isEqualTo(1);
        assertThat(countRecords(PROJECT_AUTO)).isEqualTo(12);
        Map<String, Object> committed = record(PROJECT_AUTO, GROUP_EMPTY, USER_4);
        assertThat(committed).isNotNull();
        assertThat(intValue(committed.get("isMalicious"))).isEqualTo(1);

        // 2) 缓存已清；摘要重建失败（异常，未写入摘要）；恶意标记仍完成收敛：g9311/u4 与 g9314/u4 共 2 条恶意
        assertCachesCleared(PROJECT_AUTO, USER_4);
        assertThat(summaryRowCount(PROJECT_AUTO)).isZero();
        assertThat(intValue(record(PROJECT_AUTO, GROUP_EMPTY, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_A, USER_4).get("isMalicious"))).isEqualTo(1);
        assertThat(intValue(record(PROJECT_AUTO, GROUP_B, USER_3).get("isMalicious"))).isZero();
        assertThat(countMalicious(PROJECT_AUTO)).isEqualTo(2);

        // 3) 恶意任务重试 2 次后 FAILED：retryCount=2、message=异常信息
        Map<String, Object> status = taskStatus(PROJECT_AUTO);
        assertThat(status).isNotNull();
        assertThat(((Number) status.get("projectId")).longValue()).isEqualTo(PROJECT_AUTO);
        assertThat(status.get("status")).isEqualTo("FAILED");
        assertThat(String.valueOf(status.get("message"))).contains(FAULT_MESSAGE).contains("projectId=9302");
        assertThat(((Number) status.get("retryCount")).intValue()).isEqualTo(2);
        // 调用次数：评分 afterCommit 异步触发 1 次（被捕获并记录）+ 恶意任务 2 次尝试（同步）
        verify(summaryRebuildMock, times(1)).rebuildProjectStatisticsSummaryAsync(PROJECT_AUTO);
        verify(summaryRebuildMock, times(2)).rebuildProjectStatisticsSummary(PROJECT_AUTO);

        // 4) 日志可诊断：任务日志含 projectId/attempt/异常；评分日志含提交成功与 afterCommit 失败动作
        List<String> taskLines = logLines(taskLogs);
        assertThat(taskLines).anyMatch(line -> line.contains("准备重试: projectId=9302, attempt=1")
                && line.contains(FAULT_MESSAGE));
        assertThat(taskLines).anyMatch(line -> line.contains("准备重试: projectId=9302, attempt=2"));
        assertThat(taskLines).anyMatch(line -> line.contains("项目恶意标记失败: projectId=9302"));
        List<String> scoringLines = logLines(scoringLogs);
        assertThat(scoringLines).anyMatch(line -> line.contains("提交打分成功") && line.contains("projectId=9302"));
        assertThat(scoringLines).anyMatch(line -> line.contains("事务提交后执行失败（评分数据已提交，不影响正确性）: 触发项目统计汇总重建")
                && line.contains(FAULT_MESSAGE));

        // 5) 摘要缺失 → 统计接口回退实时计算，结果与 oracle 一致（12 样本、2 恶意、有效 10）
        ResponseVO<ProjectStatisticsVO> fallback = projectStatisticsService.getProjectStatistics(USER_2, PROJECT_AUTO);
        assertThat(fallback.getCode()).isEqualTo(200);
        StatisticsOracle.ExpectedSummary expected = oracle(PROJECT_AUTO);
        assertThat(expected.project.sampleSize).isEqualTo(12);
        assertThat(expected.project.abnormalCount).isEqualTo(2);
        assertThat(fallback.getData().getIndicatorAverage()).allSatisfy(indicator -> {
            StatisticsOracle.ExpectedSubject exp = expected.indicators.get(indicator.getIndicatorId());
            assertThat(exp).isNotNull();
            assertThat(indicator.getSampleSize()).isEqualTo(exp.sampleSize);
            assertThat(indicator.getAbnormalCount()).isEqualTo(exp.abnormalCount);
            assertThat(indicator.getRawAverageScore()).isEqualByComparingTo(exp.rawAverageScore);
            assertThat(indicator.getProcessedAverageScore()).isEqualByComparingTo(exp.processedAverageScore);
        });
        Map<Long, ProjectStatisticsVO.GroupAverageVO> groupById = new LinkedHashMap<>();
        for (ProjectStatisticsVO.GroupAverageVO group : fallback.getData().getGroupAverage()) {
            groupById.put(group.getGroupId(), group);
        }
        for (Map.Entry<Long, StatisticsOracle.ExpectedSubject> entry : expected.groups.entrySet()) {
            ProjectStatisticsVO.GroupAverageVO actual = groupById.get(entry.getKey());
            assertThat(actual).isNotNull();
            assertThat(actual.getProcessedAverageScore()).isEqualByComparingTo(entry.getValue().processedAverageScore);
            assertThat(actual.getAbnormalCount()).isEqualTo(entry.getValue().abnormalCount);
        }
    }

    private void insertRecord(long id, long userId, String total) {
        jdbcTemplate.update("INSERT INTO scoring_record (id, project_id, group_info_id, user_id, total_score, " +
                        "is_malicious, create_time, update_time) VALUES (?, ?, ?, ?, ?, 0, NOW(), NOW())",
                id, PROJECT_AUTO, GROUP_EMPTY, userId, new BigDecimal(total));
        jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id, indicator_id, score) VALUES (?, ?, ?)",
                id, INDICATOR_1, new BigDecimal("6.00"));
        jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id, indicator_id, score) VALUES (?, ?, ?)",
                id, INDICATOR_2, new BigDecimal("12.00"));
        jdbcTemplate.update("INSERT INTO scoring_record_detail (record_id, indicator_id, score) VALUES (?, ?, ?)",
                id, INDICATOR_3, new BigDecimal("2.00"));
    }
}
