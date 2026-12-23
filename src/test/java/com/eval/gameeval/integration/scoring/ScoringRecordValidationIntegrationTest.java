package com.eval.gameeval.integration.scoring;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * B03（Issue #28）评分集合校验与总分集成测试（真实 MariaDB + Redis，非测试事务，真实提交/回滚）。
 *
 * <p>覆盖：正常完整评分、边界值、末尾 0 精度归一化、空/重复/缺失/无效指标、越界、超精度、
 * 标准无指标、项目状态/时间窗口、小组归属、评审资格；并断言所有非法请求在真实库中
 * 零主记录/零明细变更、缓存不清、统计/恶意重算不触发。</p>
 */
@DisplayName("B03 评分集合校验与总分集成测试")
class ScoringRecordValidationIntegrationTest extends AbstractScoringIntegrationTest {

    @Test
    @DisplayName("B03-IT-01: 正常完整评分（含 0 与最大值边界）→ 服务端汇总总分并持久化明细")
    void validCompleteSubmissionShouldPersist() {
        ScoringRecordCreateDTO request = fullRequest(
                PROJECT_THRESHOLD, GROUP_IN_PROJECT, "0.00", "10.50", "5.00");

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(SCORER_USER_ID, request);

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("提交成功");
        ScoringRecordVO data = response.getData();
        assertThat(data).isNotNull();
        assertThat(data.getTotalScore()).isEqualByComparingTo("15.50");
        assertThat(data.getIsMalicious()).isZero();
        assertThat(scoreMap(data)).containsEntry(INDICATOR_1, new BigDecimal("0.00"))
                .containsEntry(INDICATOR_2, new BigDecimal("10.50"))
                .containsEntry(INDICATOR_3, new BigDecimal("5.00"));

        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(3);
        Map<String, Object> record = findRecord(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(record).isNotNull();
        assertThat((BigDecimal) record.get("total_score")).isEqualByComparingTo("15.50");
        assertThat(intValue(record.get("is_malicious"))).isZero();
        assertThat(findDetails(PROJECT_THRESHOLD, SCORER_USER_ID))
                .containsEntry(INDICATOR_1, new BigDecimal("0.00"))
                .containsEntry(INDICATOR_2, new BigDecimal("10.50"))
                .containsEntry(INDICATOR_3, new BigDecimal("5.00"));

        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_THRESHOLD);
        verifyNoInteractions(projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("B03-IT-02: 末尾多余 0 归一化（8.500 → 8.50），明细与总分均按 2 位小数存储")
    void trailingZerosShouldBeNormalizedToTwoDecimals() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.500", "0.000", "1.000"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("9.50");
        assertThat(findDetails(PROJECT_THRESHOLD, SCORER_USER_ID))
                .containsEntry(INDICATOR_1, new BigDecimal("8.50"))
                .containsEntry(INDICATOR_2, new BigDecimal("0.00"))
                .containsEntry(INDICATOR_3, new BigDecimal("1.00"));
    }

    @Test
    @DisplayName("B03-IT-03: 空评分/重复指标/缺失指标/无效指标 → 400 且数据库零变更")
    void invalidScoreCollectionsShouldBeRejectedWithoutDbChanges() {
        ScoringRecordCreateDTO empty = request(PROJECT_THRESHOLD, GROUP_IN_PROJECT);
        assertRejected(empty, SCORER_USER_ID, 400, "打分列表不能为空");

        ScoringRecordCreateDTO duplicate = request(PROJECT_THRESHOLD, GROUP_IN_PROJECT,
                score(INDICATOR_1, "5.00"), score(INDICATOR_1, "6.00"),
                score(INDICATOR_2, "10.00"), score(INDICATOR_3, "2.00"));
        assertRejected(duplicate, SCORER_USER_ID, 400, "指标ID不能重复: " + INDICATOR_1);

        ScoringRecordCreateDTO missing = request(PROJECT_THRESHOLD, GROUP_IN_PROJECT,
                score(INDICATOR_1, "5.00"), score(INDICATOR_2, "10.00"));
        assertRejected(missing, SCORER_USER_ID, 400, "评分必须包含全部指标", "创新程度(" + INDICATOR_3 + ")");

        ScoringRecordCreateDTO invalidIndicator = request(PROJECT_THRESHOLD, GROUP_IN_PROJECT,
                score(INDICATOR_1, "5.00"), score(INDICATOR_2, "10.00"), score(INDICATOR_3, "2.00"),
                score(9999L, "1.00"));
        assertRejected(invalidIndicator, SCORER_USER_ID, 400, "指标ID 9999 不属于该项目的打分标准");
    }

    @Test
    @DisplayName("B03-IT-04: 分数越界（低于最小值/高于最大值/负分）→ 400 且数据库零变更")
    void outOfRangeScoresShouldBeRejectedWithoutDbChanges() {
        ScoringRecordCreateDTO belowMin = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "5.00", "10.00", "0.00");
        assertRejected(belowMin, SCORER_USER_ID, 400, "超出范围 [1, 5]");

        ScoringRecordCreateDTO aboveMax = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "10.01", "10.00", "2.00");
        assertRejected(aboveMax, SCORER_USER_ID, 400, "超出范围 [0, 10]");

        ScoringRecordCreateDTO negative = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "-0.01", "10.00", "2.00");
        assertRejected(negative, SCORER_USER_ID, 400, "超出范围 [0, 10]");
    }

    @Test
    @DisplayName("B03-IT-05: 超过 2 位小数/超出 decimal(10,2) 范围 → 400 且数据库零变更")
    void precisionAndDecimalRangeViolationsShouldBeRejected() {
        ScoringRecordCreateDTO tooPrecise = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.555", "10.00", "2.00");
        assertRejected(tooPrecise, SCORER_USER_ID, 400, "最多保留2位小数");

        ScoringRecordCreateDTO tooLarge = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "100000000", "0.00", "1.00");
        assertRejected(tooLarge, SCORER_USER_ID, 400, "超出可存储范围");
    }

    @Test
    @DisplayName("B03-IT-06: 评分标准未配置指标 → 400 且数据库零变更")
    void standardWithoutIndicatorsShouldBeRejected() {
        ScoringRecordCreateDTO request = fullRequest(PROJECT_NO_INDICATORS, GROUP_IN_PROJECT, "5.00", "10.00", "2.00");

        assertRejected(request, SCORER_USER_ID, 400, "项目评分标准未配置指标");
    }

    @Test
    @DisplayName("B03-IT-07: 项目状态/时间窗口校验保留（未开始/已结束/未到开始时间/已过结束时间）")
    void projectStateAndTimeWindowShouldBeValidated() {
        assertRejected(fullRequest(PROJECT_NOT_STARTED, GROUP_IN_PROJECT, "5.00", "10.00", "2.00"),
                SCORER_USER_ID, 400, "项目未开始或已结束");
        assertRejected(fullRequest(PROJECT_ENDED, GROUP_IN_PROJECT, "5.00", "10.00", "2.00"),
                SCORER_USER_ID, 400, "项目未开始或已结束");
        assertRejected(fullRequest(PROJECT_FUTURE_START, GROUP_IN_PROJECT, "5.00", "10.00", "2.00"),
                SCORER_USER_ID, 400, "项目尚未开始");
        assertRejected(fullRequest(PROJECT_PAST_END, GROUP_IN_PROJECT, "5.00", "10.00", "2.00"),
                SCORER_USER_ID, 400, "项目已结束");
    }

    @Test
    @DisplayName("B03-IT-08: 小组存在性/归属校验保留")
    void groupValidationShouldBePreserved() {
        ScoringRecordCreateDTO groupNotInProject = fullRequest(PROJECT_THRESHOLD, GROUP_NOT_IN_PROJECT, "5.00", "10.00", "2.00");
        // 项目/小组不匹配时，项目 9001 下仍不应出现任何评分数据
        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(SCORER_USER_ID, groupNotInProject));
        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getCode()).isEqualTo(400);
        assertThat(thrown.getMessage()).contains("小组不属于该项目");
        assertNoScoringData(PROJECT_THRESHOLD);
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);

        ScoringRecordCreateDTO missingGroup = request(PROJECT_THRESHOLD, 999999L,
                score(INDICATOR_1, "5.00"), score(INDICATOR_2, "10.00"), score(INDICATOR_3, "2.00"));
        assertRejected(missingGroup, SCORER_USER_ID, 400, "小组不存在");
    }

    @Test
    @DisplayName("B03-IT-09: 评审资格/身份校验保留（非评审 403、用户不存在/未登录 401）")
    void permissionAndAuthValidationShouldBePreserved() {
        assertRejected(fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "5.00", "10.00", "2.00"),
                NON_SCORER_USER_ID, 403, "您没有权限为该项目打分");

        assertRejected(fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "5.00", "10.00", "2.00"),
                MISSING_USER_ID, 401, "用户不存在");

        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(
                null, fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "5.00", "10.00", "2.00")));
        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getCode()).isEqualTo(401);
        assertThat(thrown.getMessage()).contains("Token无效");
        assertNoScoringData(PROJECT_THRESHOLD);
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("B03-IT-10: 项目不存在 → 400，且不产生任何评分数据")
    void projectNotFoundShouldBeRejected() {
        ScoringRecordCreateDTO request = fullRequest(999999L, GROUP_IN_PROJECT, "5.00", "10.00", "2.00");
        assertRejected(request, SCORER_USER_ID, 400, "项目不存在");
    }

    @Test
    @DisplayName("B03-IT-11: 突出服务层兜底：分数为 null 直接调用服务也返回 400 且零数据库变更")
    void nullScoreShouldBeRejectedByServiceEvenWithoutControllerValidation() {
        ScoringRecordCreateDTO request = request(PROJECT_THRESHOLD, GROUP_IN_PROJECT,
                score(INDICATOR_1, "5.00"),
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(INDICATOR_2).setScore(null),
                score(INDICATOR_3, "2.00"));

        assertRejected(request, SCORER_USER_ID, 400, "打分值不能为空");
    }

    @Test
    @DisplayName("B03-IT-12: 非法修改请求不改变已有主记录与明细（校验先于写库）")
    void invalidUpdateShouldKeepOriginalRecordAndDetailsIntact() {
        ResponseVO<ScoringRecordVO> initial = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.50", "10.00", "5.00"));
        assertThat(initial.getCode()).isEqualTo(200);
        Map<Long, BigDecimal> originalDetails = findDetails(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(originalDetails).hasSize(3);
        String originalUpdateTime = String.valueOf(findRecord(PROJECT_THRESHOLD, SCORER_USER_ID).get("update_time"));

        // 清理首次提交的调用记录并预置缓存，验证非法修改不会触发缓存/重算
        clearInvocations(scoringRecordCacheUtil, scoringRecordDetailMapper,
                projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
        seedCaches(PROJECT_THRESHOLD, SCORER_USER_ID);

        // 缺少指标 9003 的非法修改
        ScoringRecordCreateDTO invalidUpdate = request(PROJECT_THRESHOLD, GROUP_IN_PROJECT,
                score(INDICATOR_1, "1.00"), score(INDICATOR_2, "1.00"));
        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(SCORER_USER_ID, invalidUpdate));

        assertThat(thrown).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) thrown).getCode()).isEqualTo(400);
        assertThat(thrown.getMessage()).contains("评分必须包含全部指标");

        // 原主记录与原明细保持完整
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(3);
        Map<String, Object> record = findRecord(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat((BigDecimal) record.get("total_score")).isEqualByComparingTo("23.50");
        assertThat(intValue(record.get("is_malicious"))).isZero();
        assertThat(String.valueOf(record.get("update_time"))).isEqualTo(originalUpdateTime);
        assertThat(findDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(originalDetails);

        // 非法请求零缓存清理、零重算
        assertCachesIntact(PROJECT_THRESHOLD, SCORER_USER_ID);
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    // ===================== 辅助方法 =====================

    /**
     * 断言非法请求被拒绝且对真实库/缓存/重算零副作用。
     */
    private void assertRejected(ScoringRecordCreateDTO request, long userId, int expectedCode, String... messageParts) {
        long projectId = request.getProjectId() == null ? -1L : request.getProjectId();
        boolean cacheSeeded = canSeedCaches(projectId, userId);
        if (cacheSeeded) {
            seedCaches(projectId, userId);
        }

        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(userId, request));

        assertThat(thrown).as("非法请求应抛出 BusinessException").isInstanceOf(BusinessException.class);
        BusinessException exception = (BusinessException) thrown;
        assertThat(exception.getCode()).as("业务码").isEqualTo(expectedCode);
        for (String messagePart : messageParts) {
            assertThat(exception.getMessage()).as("错误信息").contains(messagePart);
        }
        if (projectId > 0) {
            assertNoScoringData(projectId);
        }
        if (cacheSeeded) {
            assertCachesIntact(projectId, userId);
        }
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    private boolean canSeedCaches(long projectId, long userId) {
        return Arrays.stream(FIXTURE_PROJECT_IDS).anyMatch(id -> id == projectId)
                && Arrays.stream(FIXTURE_USER_IDS).anyMatch(id -> id == userId);
    }
}
