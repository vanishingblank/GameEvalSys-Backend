package com.eval.gameeval.scoring;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.exception.ScoringConflictException;
import com.eval.gameeval.mapper.ProjectGroupInfoMapper;
import com.eval.gameeval.mapper.ProjectGroupMapper;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.mapper.ProjectScorerMapper;
import com.eval.gameeval.mapper.ScoringIndicatorMapper;
import com.eval.gameeval.mapper.ScoringRecordDetailMapper;
import com.eval.gameeval.mapper.ScoringRecordMapper;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.Project;
import com.eval.gameeval.models.entity.ProjectGroup;
import com.eval.gameeval.models.entity.ProjectGroupInfo;
import com.eval.gameeval.models.entity.ProjectScorer;
import com.eval.gameeval.models.entity.ScoringIndicator;
import com.eval.gameeval.models.entity.ScoringRecord;
import com.eval.gameeval.models.entity.ScoringRecordDetail;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.service.impl.ProjectMaliciousRebuildTaskService;
import com.eval.gameeval.service.impl.ProjectStatisticsSummaryRebuildService;
import com.eval.gameeval.service.impl.ScoringRecordServiceImpl;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.eval.gameeval.util.ScoringRecordCacheUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * B03（Issue #28）评分集合校验、精度与总分单元测试（Mockito，不访问数据库）。
 *
 * <p>覆盖：空/重复/缺失/无效指标、越界、精度、边界值（0/max/小数/末尾 0）、
 * 评分标准无指标、客户端总分忽略、服务端 BigDecimal 汇总、项目状态/时间窗口/评审资格、
 * 以及非法请求不产生任何写入/缓存/重算副作用。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("B03 评分集合校验与总分单元测试")
class ScoringRecordServiceImplTest {

    private static final long PROJECT_ID = 9001L;
    private static final long GROUP_ID = 9001L;
    private static final long STANDARD_ID = 9001L;
    private static final long SCORER_USER_ID = 3L;
    private static final long OTHER_SCORER_USER_ID = 2L;
    private static final long INDICATOR_1 = 9001L;
    private static final long INDICATOR_2 = 9002L;
    private static final long INDICATOR_3 = 9003L;
    private static final long GENERATED_RECORD_ID = 1001L;
    private static final long EXISTING_RECORD_ID = 2002L;

    @Mock
    private ScoringRecordMapper recordMapper;
    @Mock
    private ScoringRecordDetailMapper detailMapper;
    @Mock
    private ProjectMapper projectMapper;
    @Mock
    private ProjectGroupMapper groupMapper;
    @Mock
    private ProjectGroupInfoMapper groupInfoMapper;
    @Mock
    private ProjectScorerMapper scorerMapper;
    @Mock
    private ScoringIndicatorMapper indicatorMapper;
    @Mock
    private UserMapper userMapper;
    @Mock
    private ScoringRecordCacheUtil scoringRecordCacheUtil;
    @Mock
    private ScoringOverviewCacheUtil scoringOverviewCacheUtil;
    @Mock
    private ProjectCacheUtil projectCacheUtil;
    @Mock
    private ProjectStatisticsSummaryRebuildService projectStatisticsSummaryRebuildService;
    @Mock
    private ProjectMaliciousRebuildTaskService projectMaliciousRebuildTaskService;

    @InjectMocks
    private ScoringRecordServiceImpl scoringRecordService;

    @BeforeEach
    void setUp() {
        User scorer = new User().setId(SCORER_USER_ID).setUsername("scorer");
        when(userMapper.selectById(SCORER_USER_ID)).thenReturn(scorer);
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(thresholdProject());
        when(groupInfoMapper.selectById(GROUP_ID)).thenReturn(new ProjectGroupInfo().setId(GROUP_ID).setName("测试小组"));
        when(groupMapper.selectByProjectId(PROJECT_ID)).thenReturn(
                List.of(new ProjectGroup().setProjectId(PROJECT_ID).setGroupInfoId(GROUP_ID)));
        when(scorerMapper.selectByProjectId(PROJECT_ID)).thenReturn(
                List.of(new ProjectScorer().setProjectId(PROJECT_ID).setUserId(SCORER_USER_ID)));
        when(indicatorMapper.selectByStandardId(STANDARD_ID)).thenReturn(standardIndicators());
        when(recordMapper.lockProjectGroupForUpdate(PROJECT_ID, GROUP_ID)).thenReturn(1L);
        when(recordMapper.selectByUniqueKeyForUpdate(PROJECT_ID, GROUP_ID, SCORER_USER_ID)).thenReturn(null);
        when(recordMapper.insert(any(ScoringRecord.class))).thenAnswer(invocation -> {
            ScoringRecord record = invocation.getArgument(0);
            record.setId(GENERATED_RECORD_ID);
            return 1;
        });
        when(recordMapper.updateById(any(ScoringRecord.class))).thenReturn(1);
        when(recordMapper.selectGroupScoresForUpdate(anyLong(), anyLong())).thenReturn(Collections.emptyList());
    }

    // ===================== 正常提交 / 边界值 / 总分 =====================

    @Test
    @DisplayName("U-B03-01: 完整评分提交成功 → 服务端 BigDecimal 汇总总分并写入明细，缓存清理与统计重算触发")
    void completeSubmissionShouldSucceedAndComputeTotalOnServer() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("提交成功");
        ScoringRecordVO data = response.getData();
        assertThat(data).isNotNull();
        assertThat(data.getId()).isEqualTo(GENERATED_RECORD_ID);
        assertThat(data.getTotalScore()).isEqualByComparingTo("23.50");
        assertThat(data.getIsMalicious()).isZero();
        assertThat(data.getScores()).hasSize(3);

        ArgumentCaptor<ScoringRecord> recordCaptor = ArgumentCaptor.forClass(ScoringRecord.class);
        verify(recordMapper).insert(recordCaptor.capture());
        ScoringRecord inserted = recordCaptor.getValue();
        assertThat(inserted.getProjectId()).isEqualTo(PROJECT_ID);
        assertThat(inserted.getGroupInfoId()).isEqualTo(GROUP_ID);
        assertThat(inserted.getUserId()).isEqualTo(SCORER_USER_ID);
        assertThat(inserted.getTotalScore()).isEqualByComparingTo("23.50");
        assertThat(inserted.getTotalScore().scale()).isEqualTo(2);
        assertThat(inserted.getIsMalicious()).isZero();
        verify(recordMapper, never()).updateById(any());

        ArgumentCaptor<List<ScoringRecordDetail>> detailsCaptor = ArgumentCaptor.forClass(List.class);
        verify(detailMapper).insertBatch(detailsCaptor.capture());
        List<ScoringRecordDetail> savedDetails = detailsCaptor.getValue();
        assertThat(savedDetails).hasSize(3);
        assertThat(savedDetails).allSatisfy(detail -> {
            assertThat(detail.getRecordId()).isEqualTo(GENERATED_RECORD_ID);
            assertThat(detail.getScore().scale()).isEqualTo(2);
        });
        assertThat(savedDetails).extracting(ScoringRecordDetail::getIndicatorId)
                .containsExactly(INDICATOR_1, INDICATOR_2, INDICATOR_3);
        assertThat(savedDetails).extracting(ScoringRecordDetail::getScore)
                .containsExactly(new BigDecimal("8.50"), new BigDecimal("10.00"), new BigDecimal("5.00"));

        // 无事务上下文的单元测试中 afterCommit 动作立即执行
        verify(scoringRecordCacheUtil).clearUserProjectRecordsCache(PROJECT_ID, SCORER_USER_ID);
        verify(scoringOverviewCacheUtil).clearUserOverviewCache(SCORER_USER_ID);
        verify(projectCacheUtil).clearProjectStatisticsCache(PROJECT_ID);
        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_ID);
        verifyNoInteractions(projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("U-B03-02: 边界值 0 与各指标最大值可提交，总分正确")
    void boundaryValuesMinAndMaxShouldBeAccepted() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("0.00", "20.00", "5.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("25.00");
        assertThat(response.getData().getIsMalicious()).isZero();
        ArgumentCaptor<List<ScoringRecordDetail>> detailsCaptor = ArgumentCaptor.forClass(List.class);
        verify(detailMapper).insertBatch(detailsCaptor.capture());
        assertThat(detailsCaptor.getValue()).extracting(ScoringRecordDetail::getScore)
                .containsExactly(new BigDecimal("0.00"), new BigDecimal("20.00"), new BigDecimal("5.00"));
    }

    @Test
    @DisplayName("U-B03-03: 小数分数按 BigDecimal 精确汇总（无 double 误差）")
    void decimalScoresShouldBeSummedPrecisely() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("0.10", "0.20", "1.30"));

        assertThat(response.getCode()).isEqualTo(200);
        // 0.10 + 0.20 + 1.30 = 1.60（double 累加会得到 1.6000000000000001 一类误差）
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("1.60");
        assertThat(response.getData().getTotalScore().toPlainString()).isEqualTo("1.60");
    }

    @Test
    @DisplayName("U-B03-04: 末尾多余 0 不视为超精度（8.500 → 8.50），归一化后存储")
    void trailingZerosShouldBeAcceptedAndNormalized() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.500", "0.000", "1.000"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("9.50");
        ArgumentCaptor<List<ScoringRecordDetail>> detailsCaptor = ArgumentCaptor.forClass(List.class);
        verify(detailMapper).insertBatch(detailsCaptor.capture());
        assertThat(detailsCaptor.getValue()).extracting(ScoringRecordDetail::getScore)
                .containsExactly(new BigDecimal("8.50"), new BigDecimal("0.00"), new BigDecimal("1.00"));
    }

    @Test
    @DisplayName("U-B03-05: 客户端传入 totalScore 被忽略，总分始终由服务端按明细计算")
    void clientProvidedTotalScoreShouldBeIgnored() throws Exception {
        ObjectMapper objectMapper = Jackson2ObjectMapperBuilder.json().build();
        String json = "{\"projectId\":9001,\"groupId\":9001,\"totalScore\":999.99,"
                + "\"scores\":[{\"indicatorId\":9001,\"score\":8.50},"
                + "{\"indicatorId\":9002,\"score\":10.00},{\"indicatorId\":9003,\"score\":5.00}]}";
        ScoringRecordCreateDTO request = objectMapper.readValue(json, ScoringRecordCreateDTO.class);

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(SCORER_USER_ID, request);

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("23.50");
        ArgumentCaptor<ScoringRecord> recordCaptor = ArgumentCaptor.forClass(ScoringRecord.class);
        verify(recordMapper).insert(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getTotalScore()).isEqualByComparingTo("23.50");
    }

    @Test
    @DisplayName("U-B03-06: 总分低于阈值下限 → 标记恶意（THRESHOLD 规则）")
    void totalBelowThresholdShouldBeMarkedMalicious() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("0.00", "0.00", "1.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("1.00");
        assertThat(response.getData().getIsMalicious()).isEqualTo(1);
        ArgumentCaptor<ScoringRecord> recordCaptor = ArgumentCaptor.forClass(ScoringRecord.class);
        verify(recordMapper).insert(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getIsMalicious()).isEqualTo(1);
    }

    @Test
    @DisplayName("U-B03-07: 总分高于阈值上限 → 标记恶意（THRESHOLD 规则）")
    void totalAboveThresholdShouldBeMarkedMalicious() {
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("10.00", "20.00", "5.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("35.00");
        assertThat(response.getData().getIsMalicious()).isEqualTo(1);
    }

    // ===================== 集合校验：空/重复/缺失/无效指标 =====================

    @Test
    @DisplayName("U-B03-08: scores 为 null → 400，无任何写入/缓存/重算")
    void nullScoresShouldBeRejected() {
        ScoringRecordCreateDTO request = new ScoringRecordCreateDTO()
                .setProjectId(PROJECT_ID).setGroupId(GROUP_ID).setScores(null);

        assertBusinessError(400, "打分列表不能为空", () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-09: scores 为空列表 → 400，无任何写入/缓存/重算")
    void emptyScoresShouldBeRejected() {
        ScoringRecordCreateDTO request = new ScoringRecordCreateDTO()
                .setProjectId(PROJECT_ID).setGroupId(GROUP_ID).setScores(new ArrayList<>());

        assertBusinessError(400, "打分列表不能为空", () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-10: 指标重复 → 400，无任何写入")
    void duplicateIndicatorsShouldBeRejected() {
        ScoringRecordCreateDTO request = request(
                score(INDICATOR_1, "5.00"),
                score(INDICATOR_1, "6.00"),
                score(INDICATOR_2, "10.00"),
                score(INDICATOR_3, "2.00"));

        assertBusinessError(400, "指标ID不能重复: " + INDICATOR_1,
                () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-11: 缺少部分指标（不完整评分）→ 400 且提示缺失指标")
    void missingIndicatorsShouldBeRejected() {
        ScoringRecordCreateDTO request = request(
                score(INDICATOR_1, "5.00"),
                score(INDICATOR_2, "10.00"));

        assertBusinessError(400, "评分必须包含全部指标", () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        BusinessException exception = catchBusinessException(
                () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertThat(exception.getMessage()).contains("创新程度(" + INDICATOR_3 + ")");
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-12: 指标不属于项目当前评分标准 → 400")
    void indicatorNotBelongingToStandardShouldBeRejected() {
        ScoringRecordCreateDTO request = request(
                score(INDICATOR_1, "5.00"),
                score(INDICATOR_2, "10.00"),
                score(INDICATOR_3, "2.00"),
                score(9999L, "1.00"));

        assertBusinessError(400, "指标ID 9999 不属于该项目的打分标准",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-13: 项目当前评分标准未配置任何指标 → 400")
    void standardWithoutIndicatorsShouldBeRejected() {
        when(indicatorMapper.selectByStandardId(STANDARD_ID)).thenReturn(Collections.emptyList());

        assertBusinessError(400, "项目评分标准未配置指标",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    // ===================== 范围 / 精度 / 空值 =====================

    @Test
    @DisplayName("U-B03-14: 分数低于指标最小值（非 0 下界）→ 400")
    void scoreBelowMinShouldBeRejected() {
        assertBusinessError(400, "超出范围 [1, 5]",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "0.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-15: 分数高于指标最大值 → 400")
    void scoreAboveMaxShouldBeRejected() {
        assertBusinessError(400, "超出范围 [0, 10]",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("10.01", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-16: 负分超出下界 → 400")
    void negativeScoreShouldBeRejected() {
        assertBusinessError(400, "超出范围 [0, 10]",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("-0.01", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-17: 超过 2 位小数（8.555）→ 400，不做静默四舍五入")
    void scoreWithMoreThanTwoDecimalsShouldBeRejected() {
        assertBusinessError(400, "最多保留2位小数",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("8.555", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-18: 分数为 null → 400（服务层兜底，不依赖 Controller Bean Validation）")
    void nullScoreShouldBeRejectedByService() {
        ScoringRecordCreateDTO request = request(
                score(INDICATOR_1, "5.00"),
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(INDICATOR_2).setScore(null),
                score(INDICATOR_3, "2.00"));

        assertBusinessError(400, "打分值不能为空",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-19: 指标ID为 null → 400")
    void nullIndicatorIdShouldBeRejected() {
        ScoringRecordCreateDTO request = request(
                new ScoringRecordCreateDTO.ScoreDTO().setIndicatorId(null).setScore(new BigDecimal("1.00")));

        assertBusinessError(400, "指标ID不能为空",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-20: 单科分数超出 decimal(10,2) 可存储范围 → 400")
    void scoreExceedingDecimalRangeShouldBeRejected() {
        assertBusinessError(400, "超出可存储范围",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("100000000", "0.00", "1.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-21: 各科合法但总分超出 decimal(10,2) 可存储范围 → 400")
    void totalExceedingDecimalRangeShouldBeRejected() {
        when(indicatorMapper.selectByStandardId(STANDARD_ID)).thenReturn(List.of(
                indicator(INDICATOR_1, 0, 99999999, "指标A"),
                indicator(INDICATOR_2, 0, 99999999, "指标B"),
                indicator(INDICATOR_3, 0, 99999999, "指标C")));
        ScoringRecordCreateDTO request = request(
                score(INDICATOR_1, "99999999.00"),
                score(INDICATOR_2, "99999999.00"),
                score(INDICATOR_3, "99999999.00"));

        assertBusinessError(400, "总分超出可存储范围",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, request));
        assertNoScoringWrites();
    }

    // ===================== 项目状态 / 时间窗口 / 小组 / 评审资格 =====================

    @Test
    @DisplayName("U-B03-22: 未登录（currentUserId=null）→ 401")
    void nullCurrentUserShouldBeUnauthorized() {
        assertBusinessError(401, "Token无效",
                () -> scoringRecordService.submitScore(null, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-23: 用户不存在 → 401")
    void missingUserShouldBeUnauthorized() {
        when(userMapper.selectById(SCORER_USER_ID)).thenReturn(null);

        assertBusinessError(401, "用户不存在",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-24: 请求体为 null → 400")
    void nullRequestShouldBeBadRequest() {
        assertBusinessError(400, "打分请求不能为空", () -> scoringRecordService.submitScore(SCORER_USER_ID, null));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-25: 项目不存在 → 400")
    void projectNotFoundShouldBeRejected() {
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(null);

        assertBusinessError(400, "项目不存在",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-26: 项目状态非 ongoing（未开始/已结束）→ 400")
    void nonOngoingProjectShouldBeRejected() {
        Project notStarted = thresholdProject().setStatus("not_started");
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(notStarted);
        assertBusinessError(400, "项目未开始或已结束",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));

        Project ended = thresholdProject().setStatus("ended");
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(ended);
        assertBusinessError(400, "项目未开始或已结束",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));

        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-27: 当前时间早于项目开始时间 → 400（保留时间窗口校验）")
    void beforeProjectStartShouldBeRejected() {
        Project future = thresholdProject()
                .setStartDate(LocalDateTime.now().plusDays(2))
                .setEndDate(LocalDateTime.now().plusDays(3));
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(future);

        assertBusinessError(400, "项目尚未开始",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-28: 当前时间晚于项目结束时间 → 400（保留时间窗口校验）")
    void afterProjectEndShouldBeRejected() {
        Project past = thresholdProject()
                .setStartDate(LocalDateTime.now().minusDays(3))
                .setEndDate(LocalDateTime.now().minusDays(2));
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(past);

        assertBusinessError(400, "项目已结束",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-29: 小组不存在 → 400")
    void groupNotFoundShouldBeRejected() {
        when(groupInfoMapper.selectById(GROUP_ID)).thenReturn(null);

        assertBusinessError(400, "小组不存在",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-30: 小组不属于该项目 → 400（保留小组归属校验）")
    void groupNotInProjectShouldBeRejected() {
        when(groupMapper.selectByProjectId(PROJECT_ID)).thenReturn(
                List.of(new ProjectGroup().setProjectId(PROJECT_ID).setGroupInfoId(9999L)));

        assertBusinessError(400, "小组不属于该项目",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    @Test
    @DisplayName("U-B03-31: 非项目评审用户 → 403（保留评审资格校验）")
    void nonScorerShouldBeForbidden() {
        when(scorerMapper.selectByProjectId(PROJECT_ID)).thenReturn(
                List.of(new ProjectScorer().setProjectId(PROJECT_ID).setUserId(OTHER_SCORER_USER_ID)));

        assertBusinessError(403, "您没有权限为该项目打分",
                () -> scoringRecordService.submitScore(SCORER_USER_ID, fullRequest("5.00", "10.00", "2.00")));
        assertNoScoringWrites();
    }

    // ===================== 修改 / 并发回退 / 失败传播 =====================

    @Test
    @DisplayName("U-B03-32: 修改已有评分 → 更新主记录、删除旧明细、写入新明细，总分由服务端重算")
    void updateExistingRecordShouldReplaceDetailsAndTotal() {
        ScoringRecord existing = existingRecord(EXISTING_RECORD_ID, "10.00", 0);
        when(recordMapper.selectByUniqueKeyForUpdate(PROJECT_ID, GROUP_ID, SCORER_USER_ID)).thenReturn(existing);

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("修改成功");
        assertThat(response.getData().getId()).isEqualTo(EXISTING_RECORD_ID);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("23.50");
        assertThat(response.getData().getIsMalicious()).isZero();

        ArgumentCaptor<ScoringRecord> recordCaptor = ArgumentCaptor.forClass(ScoringRecord.class);
        verify(recordMapper).updateById(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getId()).isEqualTo(EXISTING_RECORD_ID);
        assertThat(recordCaptor.getValue().getTotalScore()).isEqualByComparingTo("23.50");
        verify(recordMapper, never()).insert(any());
        verify(detailMapper).deleteByRecordId(EXISTING_RECORD_ID);
        ArgumentCaptor<List<ScoringRecordDetail>> detailsCaptor = ArgumentCaptor.forClass(List.class);
        verify(detailMapper).insertBatch(detailsCaptor.capture());
        assertThat(detailsCaptor.getValue()).allSatisfy(detail ->
                assertThat(detail.getRecordId()).isEqualTo(EXISTING_RECORD_ID));

        verify(scoringRecordCacheUtil).clearUserProjectRecordsCache(PROJECT_ID, SCORER_USER_ID);
        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_ID);
    }

    @Test
    @DisplayName("U-B04-U01: 首次插入命中唯一约束 → 自动重试为修改最新记录（不产生重复逻辑记录）")
    void duplicateKeyOnInsertShouldRetryAsUpdate() {
        ScoringRecord concurrent = existingRecord(EXISTING_RECORD_ID, "1.00", 0);
        when(recordMapper.selectByUniqueKeyForUpdate(PROJECT_ID, GROUP_ID, SCORER_USER_ID))
                .thenReturn(null, concurrent);
        when(recordMapper.insert(any(ScoringRecord.class)))
                .thenThrow(new DuplicateKeyException("uk_project_group_user"));

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getMessage()).isEqualTo("修改成功");
        assertThat(response.getData().getId()).isEqualTo(EXISTING_RECORD_ID);
        assertThat(response.getData().getTotalScore()).isEqualByComparingTo("23.50");
        verify(recordMapper).insert(any(ScoringRecord.class));
        verify(recordMapper).updateById(any(ScoringRecord.class));
        verify(detailMapper).deleteByRecordId(EXISTING_RECORD_ID);
        ArgumentCaptor<List<ScoringRecordDetail>> detailsCaptor = ArgumentCaptor.forClass(List.class);
        verify(detailMapper).insertBatch(detailsCaptor.capture());
        assertThat(detailsCaptor.getValue()).allSatisfy(detail ->
                assertThat(detail.getRecordId()).isEqualTo(EXISTING_RECORD_ID));
        verify(scoringRecordCacheUtil).clearUserProjectRecordsCache(PROJECT_ID, SCORER_USER_ID);
    }

    @Test
    @DisplayName("U-B04-U02: 唯一约束冲突且无法定位已有记录 → 抛出可重试的 409 冲突异常，不产生任何写入副作用")
    void duplicateKeyWithoutExistingRecordShouldThrowRetryableConflict() {
        when(recordMapper.selectByUniqueKeyForUpdate(PROJECT_ID, GROUP_ID, SCORER_USER_ID)).thenReturn(null);
        when(recordMapper.insert(any(ScoringRecord.class)))
                .thenThrow(new DuplicateKeyException("uk_project_group_user"));

        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00")));

        assertThat(thrown).isInstanceOf(ScoringConflictException.class);
        ScoringConflictException conflict = (ScoringConflictException) thrown;
        assertThat(conflict.getCode()).isEqualTo(409);
        assertThat(conflict.getRetryable()).isTrue();
        assertThat(conflict.getMessage()).contains("同时提交");

        verify(recordMapper, never()).updateById(any());
        verify(detailMapper, never()).deleteByRecordId(anyLong());
        verify(detailMapper, never()).insertBatch(anyList());
        verifyNoInteractions(scoringRecordCacheUtil, scoringOverviewCacheUtil, projectCacheUtil,
                projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("U-B03-33: 写入阶段异常向上抛出（不吞异常），且不触发任何提交后动作")
    void writeFailureShouldPropagateAndSkipAfterCommitActions() {
        doThrow(new IllegalStateException("fault-injection: detail insert failed"))
                .when(detailMapper).insertBatch(anyList());

        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00")));

        assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessageContaining("fault-injection");
        verify(recordMapper).insert(any(ScoringRecord.class));
        verifyNoInteractions(scoringRecordCacheUtil, scoringOverviewCacheUtil, projectCacheUtil,
                projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }

    @Test
    @DisplayName("U-B03-34: 并行更新返回 0 行（记录状态已变化）→ 抛出可重试冲突异常")
    void updateAffectingZeroRowsShouldThrowConflict() {
        when(recordMapper.selectByUniqueKeyForUpdate(PROJECT_ID, GROUP_ID, SCORER_USER_ID))
                .thenReturn(existingRecord(EXISTING_RECORD_ID, "10.00", 0));
        when(recordMapper.updateById(any(ScoringRecord.class))).thenReturn(0);

        Throwable thrown = catchThrowable(() -> scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00")));

        assertThat(thrown).isInstanceOf(ScoringConflictException.class);
        assertThat(((ScoringConflictException) thrown).getRetryable()).isTrue();
        verify(detailMapper, never()).deleteByRecordId(anyLong());
        verify(detailMapper, never()).insertBatch(anyList());
        verifyNoInteractions(scoringRecordCacheUtil, projectStatisticsSummaryRebuildService,
                projectMaliciousRebuildTaskService);
    }

    // ===================== AUTO 规则 =====================

    @Test
    @DisplayName("U-B03-35: AUTO 规则下当前记录为异常低分 → 事务内重算并更新 is_malicious，提交后触发恶意重算")
    void autoRuleShouldMarkCurrentOutlierAsMalicious() {
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(autoProject());
        when(recordMapper.selectGroupScoresForUpdate(PROJECT_ID, GROUP_ID)).thenReturn(List.of(
                scoreRow(GENERATED_RECORD_ID, "1.00"),
                scoreRow(2002L, "10.00"),
                scoreRow(2003L, "10.00"),
                scoreRow(2004L, "10.00")));

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("0.00", "0.00", "1.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getIsMalicious()).isEqualTo(1);
        ArgumentCaptor<ScoringRecord> recordCaptor = ArgumentCaptor.forClass(ScoringRecord.class);
        verify(recordMapper).updateById(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getIsMalicious()).isEqualTo(1);
        verify(projectMaliciousRebuildTaskService)
                .rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);
        verify(projectStatisticsSummaryRebuildService).rebuildProjectStatisticsSummaryAsync(PROJECT_ID);
    }

    @Test
    @DisplayName("U-B03-36: AUTO 规则下当前记录非异常 → 不额外更新，响应 is_malicious=0，仍触发提交后重算")
    void autoRuleNonOutlierShouldRemainNotMalicious() {
        when(projectMapper.selectById(PROJECT_ID)).thenReturn(autoProject());
        when(recordMapper.selectGroupScoresForUpdate(PROJECT_ID, GROUP_ID)).thenReturn(List.of(
                scoreRow(GENERATED_RECORD_ID, "23.50"),
                scoreRow(2002L, "23.50"),
                scoreRow(2003L, "23.50"),
                scoreRow(2004L, "1.00")));

        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(
                SCORER_USER_ID, fullRequest("8.50", "10.00", "5.00"));

        assertThat(response.getCode()).isEqualTo(200);
        assertThat(response.getData().getIsMalicious()).isZero();
        verify(recordMapper, never()).updateById(any());
        verify(projectMaliciousRebuildTaskService)
                .rebuildProjectMaliciousFlagsAsync(PROJECT_ID, "AUTO", null, null);
    }

    // ===================== 辅助方法 =====================

    private ScoringRecordCreateDTO fullRequest(String score1, String score2, String score3) {
        return request(score(INDICATOR_1, score1), score(INDICATOR_2, score2), score(INDICATOR_3, score3));
    }

    private ScoringRecordCreateDTO request(ScoringRecordCreateDTO.ScoreDTO... scores) {
        ScoringRecordCreateDTO request = new ScoringRecordCreateDTO();
        request.setProjectId(PROJECT_ID);
        request.setGroupId(GROUP_ID);
        request.setScores(new ArrayList<>(List.of(scores)));
        return request;
    }

    private ScoringRecordCreateDTO.ScoreDTO score(long indicatorId, String value) {
        return new ScoringRecordCreateDTO.ScoreDTO()
                .setIndicatorId(indicatorId)
                .setScore(new BigDecimal(value));
    }

    private Project thresholdProject() {
        return new Project()
                .setId(PROJECT_ID)
                .setName("评分测试项目-阈值规则")
                .setStatus("ongoing")
                .setStartDate(LocalDateTime.now().minusDays(1))
                .setEndDate(LocalDateTime.now().plusDays(1))
                .setStandardId(STANDARD_ID)
                .setMaliciousRuleType("THRESHOLD")
                .setMaliciousScoreLower(new BigDecimal("5.00"))
                .setMaliciousScoreUpper(new BigDecimal("30.00"));
    }

    private Project autoProject() {
        return thresholdProject()
                .setMaliciousRuleType("AUTO")
                .setMaliciousScoreLower(null)
                .setMaliciousScoreUpper(null);
    }

    private List<ScoringIndicator> standardIndicators() {
        return List.of(
                indicator(INDICATOR_1, 0, 10, "功能完整性"),
                indicator(INDICATOR_2, 0, 20, "性能表现"),
                indicator(INDICATOR_3, 1, 5, "创新程度"));
    }

    private ScoringIndicator indicator(long id, int min, int max, String name) {
        return new ScoringIndicator().setId(id).setStandardId(STANDARD_ID).setName(name)
                .setMinScore(min).setMaxScore(max);
    }

    private ScoringRecord existingRecord(long id, String totalScore, int malicious) {
        LocalDateTime createdAt = LocalDateTime.now().minusHours(1);
        return new ScoringRecord()
                .setId(id)
                .setProjectId(PROJECT_ID)
                .setGroupInfoId(GROUP_ID)
                .setUserId(SCORER_USER_ID)
                .setTotalScore(new BigDecimal(totalScore))
                .setIsMalicious(malicious)
                .setCreateTime(createdAt)
                .setUpdateTime(createdAt);
    }

    private Map<String, Object> scoreRow(long recordId, String totalScore) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("recordId", recordId);
        row.put("totalScore", new BigDecimal(totalScore));
        return row;
    }

    private BusinessException assertBusinessError(int expectedCode, String messagePart, ThrowingCallable callable) {
        BusinessException exception = catchBusinessException(callable);
        assertThat(exception.getCode()).as("业务码").isEqualTo(expectedCode);
        assertThat(exception.getMessage()).as("错误信息").contains(messagePart);
        return exception;
    }

    private BusinessException catchBusinessException(ThrowingCallable callable) {
        Throwable thrown = catchThrowable(callable);
        assertThat(thrown).as("应抛出 BusinessException").isInstanceOf(BusinessException.class);
        return (BusinessException) thrown;
    }

    /**
     * 断言非法请求零数据库写入、零缓存清理、零重算触发。
     */
    private void assertNoScoringWrites() {
        verify(recordMapper, never()).insert(any(ScoringRecord.class));
        verify(recordMapper, never()).updateById(any(ScoringRecord.class));
        verify(recordMapper, never()).lockProjectGroupForUpdate(anyLong(), anyLong());
        verify(recordMapper, never()).selectByUniqueKeyForUpdate(anyLong(), anyLong(), anyLong());
        verify(recordMapper, never()).selectGroupScoresForUpdate(anyLong(), anyLong());
        verify(detailMapper, never()).insert(any(ScoringRecordDetail.class));
        verify(detailMapper, never()).insertBatch(anyList());
        verify(detailMapper, never()).deleteByRecordId(anyLong());
        verifyNoInteractions(scoringRecordCacheUtil, scoringOverviewCacheUtil, projectCacheUtil,
                projectStatisticsSummaryRebuildService, projectMaliciousRebuildTaskService);
    }
}
