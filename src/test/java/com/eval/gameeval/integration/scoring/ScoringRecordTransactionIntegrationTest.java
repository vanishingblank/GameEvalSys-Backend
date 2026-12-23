package com.eval.gameeval.integration.scoring;

import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * B02（Issue #27）事务原子性集成测试（真实 MariaDB + Redis，非测试事务，真实提交/回滚）。
 *
 * <p>覆盖：</p>
 * <ul>
 *   <li>新建评分过程中明细写入失败 → 主记录/明细均回滚，缓存不清、重算不触发；</li>
 *   <li>修改评分过程中明细写入失败 → 原主记录与原明细保持完整，缓存不清、重算不触发；</li>
 *   <li>提交成功 → 缓存失效发生在事务提交之后，统计重算在 afterCommit 触发；</li>
 *   <li>外层事务回滚（服务方法正常返回但事务未提交）→ 不触发缓存失效与重算；</li>
 *   <li>AUTO 规则成功提交 → 恶意标记重算仅在提交后触发。</li>
 * </ul>
 */
@DisplayName("B02 评分提交事务原子性集成测试")
class ScoringRecordTransactionIntegrationTest extends AbstractScoringIntegrationTest {

    @Test
    @DisplayName("B02-IT-01: 新建评分成功 → 主记录/明细持久化，缓存失效在提交后执行，统计重算 afterCommit 触发")
    void createSuccessShouldCommitAndRunAfterCommitActions() {
        seedCaches(PROJECT_THRESHOLD, SCORER_USER_ID);

        // 在缓存清理被调用的瞬间，用独立连接检查主记录是否已提交：
        // 旧实现在事务提交前清缓存，此处会看到 0 行；修复后 afterCommit 执行，应看到 1 行。
        AtomicInteger committedRowsWhenCacheCleared = new AtomicInteger(-1);
        doAnswer(invocation -> {
            committedRowsWhenCacheCleared.set(countCommittedRecords(PROJECT_THRESHOLD, SCORER_USER_ID));
            return invocation.callRealMethod();
        }).when(scoringRecordCacheUtil).clearUserProjectRecordsCache(anyLong(), anyLong());

        ScoringRecordCreateDTO request = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.50", "10.00", "5.00");

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(SCORER_USER_ID, request);

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("提交成功");
        ScoringRecordVO data = response.getData();
        assertThat(data).isNotNull();
        assertThat(data.getTotalScore()).isEqualByComparingTo("23.50");
        assertThat(data.getIsMalicious()).isZero();
        assertThat(scoreMap(data)).containsEntry(INDICATOR_1, new BigDecimal("8.50"))
                .containsEntry(INDICATOR_2, new BigDecimal("10.00"))
                .containsEntry(INDICATOR_3, new BigDecimal("5.00"));

        // 真实库已提交主记录与明细
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(3);
        Map<String, Object> record = findRecord(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(record).isNotNull();
        assertThat((BigDecimal) record.get("total_score")).isEqualByComparingTo("23.50");
        assertThat(intValue(record.get("is_malicious"))).isZero();
        Map<Long, BigDecimal> details = findDetails(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(details).containsEntry(INDICATOR_1, new BigDecimal("8.50"))
                .containsEntry(INDICATOR_2, new BigDecimal("10.00"))
                .containsEntry(INDICATOR_3, new BigDecimal("5.00"));

        // 缓存失效发生在事务提交之后（独立连接在清缓存时已能看到已提交记录）
        assertThat(committedRowsWhenCacheCleared.get())
                .as("缓存清理时主记录应已提交（afterCommit）")
                .isEqualTo(1);
        assertCachesCleared(PROJECT_THRESHOLD, SCORER_USER_ID);

        // 统计重算在提交后触发；THRESHOLD 规则不触发恶意标记异步重算
        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_THRESHOLD);
        verifyNoInteractions(projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("B02-IT-02: 新建评分时明细写入失败 → 主记录/明细全部回滚，缓存不清、重算不触发")
    void createFailureShouldRollbackAndSkipAfterCommitActions() {
        seedCaches(PROJECT_THRESHOLD, SCORER_USER_ID);
        doThrow(new DataIntegrityViolationException("fault-injection: detail insert failed"))
                .when(scoringRecordDetailMapper).insertBatch(anyList());

        ScoringRecordCreateDTO request = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.50", "10.00", "5.00");

        assertThatThrownBy(() -> scoringRecordService.submitScore(SCORER_USER_ID, request))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fault-injection");

        // 故障发生在主记录 insert 之后、明细 insert 时：主记录也必须随事务回滚
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isZero();
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isZero();

        // 提交失败不得清缓存、不得触发重算
        assertCachesIntact(PROJECT_THRESHOLD, SCORER_USER_ID);
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("B02-IT-03: 修改评分时明细写入失败 → 原主记录与原明细保持完整，缓存不清、重算不触发")
    void updateFailureShouldRestoreOriginalRecordAndDetails() {
        // 先成功提交原始评分（真实提交）
        ResponseVO<ScoringRecordVO> initial = scoringRecordService.submitScore(
                SCORER_USER_ID,
                fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.50", "10.00", "5.00"));
        assertThat(initial.getCode()).isEqualTo(200);
        Map<String, Object> originalRecord = findRecord(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(originalRecord).isNotNull();
        Long recordId = ((Number) originalRecord.get("id")).longValue();
        Map<Long, BigDecimal> originalDetails = findDetails(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(originalDetails).containsEntry(INDICATOR_1, new BigDecimal("8.50"))
                .containsEntry(INDICATOR_2, new BigDecimal("10.00"))
                .containsEntry(INDICATOR_3, new BigDecimal("5.00"));

        // 清理首次提交留下的 mock 调用记录与缓存状态，再为“修改失败”准备缓存
        clearInvocations(scoringRecordCacheUtil, scoringRecordDetailMapper,
                projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
        seedCaches(PROJECT_THRESHOLD, SCORER_USER_ID);

        // 修改为新的分值（若成功会把总分改成 1.00 并标记恶意），但明细写入注入故障
        doThrow(new DataIntegrityViolationException("fault-injection: detail insert failed on update"))
                .when(scoringRecordDetailMapper).insertBatch(anyList());
        ScoringRecordCreateDTO updateRequest = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "0.00", "0.00", "1.00");

        assertThatThrownBy(() -> scoringRecordService.submitScore(SCORER_USER_ID, updateRequest))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fault-injection");

        // 主记录必须回滚到原值（而非新值 1.00），且仍只有一条
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        Map<String, Object> afterFailure = findRecord(PROJECT_THRESHOLD, SCORER_USER_ID);
        assertThat(afterFailure).isNotNull();
        assertThat(((Number) afterFailure.get("id")).longValue()).isEqualTo(recordId);
        assertThat((BigDecimal) afterFailure.get("total_score"))
                .as("修改失败后主记录总分应保持原值")
                .isEqualByComparingTo("23.50");
        assertThat(intValue(afterFailure.get("is_malicious"))).isZero();

        // 原明细必须完整恢复（旧明细删除被回滚 + 新明细插入被回滚）
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(3);
        assertThat(findDetails(PROJECT_THRESHOLD, SCORER_USER_ID))
                .isEqualTo(originalDetails);

        // 失败不得清缓存、不得触发重算
        assertCachesIntact(PROJECT_THRESHOLD, SCORER_USER_ID);
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("B02-IT-04: 外层事务回滚（服务返回成功但未提交）→ 不回滚后的缓存失效、不触发重算")
    void outerRollbackShouldSkipAfterCommitActions() {
        seedCaches(PROJECT_THRESHOLD, SCORER_USER_ID);
        ScoringRecordCreateDTO request = fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.50", "10.00", "5.00");

        transactionTemplate.executeWithoutResult(status -> {
            ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(SCORER_USER_ID, request);
            // 服务正常返回，说明 afterCommit 已注册到外层事务
            assertThat(response.getCode()).isEqualTo(200);
            status.setRollbackOnly();
        });

        // 外层事务回滚：主记录/明细不应落库
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isZero();
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isZero();

        // 未有效提交：缓存与重算动作都不得执行
        assertCachesIntact(PROJECT_THRESHOLD, SCORER_USER_ID);
        verify(scoringRecordCacheUtil, never()).clearUserProjectRecordsCache(anyLong(), anyLong());
        verifyNoInteractions(projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("B02-IT-05: AUTO 规则成功提交 → 统计重算与恶意标记重算均在 afterCommit 触发")
    void autoRuleSuccessShouldTriggerMaliciousRebuildAfterCommit() {
        seedCaches(PROJECT_AUTO, SCORER_USER_ID);
        ScoringRecordCreateDTO request = fullRequest(PROJECT_AUTO, GROUP_IN_PROJECT, "8.50", "10.00", "5.00");

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(SCORER_USER_ID, request);

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(countRecords(PROJECT_AUTO, SCORER_USER_ID)).isEqualTo(1);
        // 同组仅 1 条评分时不足 4 条样本，不会判定异常
        assertThat(response.getData().getIsMalicious()).isZero();
        assertCachesCleared(PROJECT_AUTO, SCORER_USER_ID);
        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_AUTO);
        verify(projectMaliciousRebuildTaskService)
                .rebuildProjectMaliciousFlagsAsync(PROJECT_AUTO, "AUTO", null, null);
    }

    @Test
    @DisplayName("B02-IT-06: afterCommit 中缓存清理异常不影响已提交评分与后续重算")
    void afterCommitCacheFailureShouldNotAffectCommittedScore() {
        seedCaches(PROJECT_THRESHOLD, SCORER_USER_ID);
        doThrow(new IllegalStateException("fault-injection: redis unavailable"))
                .when(scoringRecordCacheUtil).clearUserProjectRecordsCache(anyLong(), anyLong());

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID,
                fullRequest(PROJECT_THRESHOLD, GROUP_IN_PROJECT, "8.50", "10.00", "5.00"));

        // 数据库已提交，响应仍成功；后续重算动作继续触发
        assertThat(response.getCode()).isEqualTo(200);
        assertThat(countRecords(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(1);
        assertThat(countDetails(PROJECT_THRESHOLD, SCORER_USER_ID)).isEqualTo(3);
        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_THRESHOLD);
    }

    @Test
    @DisplayName("B02-IT-07: AUTO 规则事务内按最新已提交同组评分识别异常低分 → is_malicious=1")
    void autoRuleOutlierShouldBeMarkedMaliciousInsideTransaction() {
        // 项目 9002 补充评审用户 1、4，使同组可积累 4 条评分
        jdbcTemplate.update("INSERT INTO project_scorer (project_id, user_id) VALUES (?, ?)", PROJECT_AUTO, 1L);
        jdbcTemplate.update("INSERT INTO project_scorer (project_id, user_id) VALUES (?, ?)",
                PROJECT_AUTO, NON_SCORER_USER_ID);

        // 先提交 3 条高分（35.00 = 10 + 20 + 5）
        for (long highScorer : new long[]{1L, NON_SCORER_USER_ID, OTHER_SCORER_USER_ID}) {
            ResponseVO<ScoringRecordVO> high = scoringRecordService.submitScore(
                    highScorer, fullRequest(PROJECT_AUTO, GROUP_IN_PROJECT, "10.00", "20.00", "5.00"));
            assertThat(high.getCode()).isEqualTo(200);
        }
        assertThat(countRecords(PROJECT_AUTO, SCORER_USER_ID)).isZero();

        // 第 4 条为低分（1.00），相对三条 35.00 构成离群低分 → 事务内标记为恶意
        ResponseVO<ScoringRecordVO> low = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest(PROJECT_AUTO, GROUP_IN_PROJECT, "0.00", "0.00", "1.00"));

        assertThat(low.getCode()).isEqualTo(200);
        assertThat(low.getData().getTotalScore()).isEqualByComparingTo("1.00");
        assertThat(low.getData().getIsMalicious()).isEqualTo(1);
        assertThat(intValue(findRecord(PROJECT_AUTO, SCORER_USER_ID).get("is_malicious"))).isEqualTo(1);

        // 高分记录不在本次事务内标记（由提交后的异步重算负责；测试中重算服务为 Mock）
        assertThat(intValue(findRecord(PROJECT_AUTO, 1L).get("is_malicious"))).isZero();
        assertThat(intValue(findRecord(PROJECT_AUTO, OTHER_SCORER_USER_ID).get("is_malicious"))).isZero();
    }
}
