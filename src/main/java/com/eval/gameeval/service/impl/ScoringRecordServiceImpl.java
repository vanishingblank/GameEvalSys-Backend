package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.exception.ScoringConflictException;
import com.eval.gameeval.mapper.*;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordPageQueryDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordQueryDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordPageVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.models.entity.*;
import com.eval.gameeval.service.IScoringRecordService;
import com.eval.gameeval.service.ScoringClock;
import com.eval.gameeval.util.ProjectCacheUtil;
import com.eval.gameeval.util.RedisKeyUtil;
import com.eval.gameeval.util.ScoringOverviewCacheUtil;
import com.eval.gameeval.util.ScoringRecordCacheUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ScoringRecordServiceImpl implements IScoringRecordService {
    private static final String MALICIOUS_RULE_AUTO = "AUTO";
    private static final String MALICIOUS_RULE_THRESHOLD = "THRESHOLD";

    /**
     * 业务规则：正式评分必须提交项目当前评分标准下的全部指标。
     *
     * <p>与前端打分表单“所有指标必填”保持一致：任何指标缺失都会被拒绝（不做部分提交）；
     * 若项目评分标准本身没有配置任何指标，同样拒绝评分（无法构成有效评分）。</p>
     */
    public static final boolean REQUIRE_ALL_STANDARD_INDICATORS = true;

    /**
     * 分数精度规则：DB 列 {@code decimal(10,2)}，分值最多 2 位小数。
     *
     * <p>规则为“拒绝超过 2 位小数”，不做静默四舍五入：去除末尾无意义的 0 后小数位仍超过 2 位
     * （如 8.555）直接拒绝；等价于 2 位小数的输入（如 8.500）会被归一化为 8.50 后存储。</p>
     */
    public static final int SCORE_MAX_SCALE = 2;

    /**
     * DB {@code decimal(10,2)} 可表示的最大绝对值；超出该范围的单科分值或总分必然溢出，提前拒绝。
     */
    public static final BigDecimal SCORE_DECIMAL_LIMIT = new BigDecimal("99999999.99");

    @Autowired
    private ScoringRecordMapper recordMapper;

    @Autowired
    private ScoringRecordDetailMapper detailMapper;

    @Autowired
    private ScoringClock scoringClock;
    @Autowired
    private ProjectMapper projectMapper;

    @Autowired
    private ProjectGroupMapper groupMapper;

    @Autowired
    private ProjectGroupInfoMapper groupInfoMapper;

    @Autowired
    private ScoringIndicatorMapper indicatorMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private ScoringRecordCacheUtil scoringRecordCacheUtil;

    @Autowired
    private ScoringOverviewCacheUtil scoringOverviewCacheUtil;

    @Autowired
    private ProjectCacheUtil projectCacheUtil;

    @Autowired
    private ProjectStatisticsSummaryRebuildService projectStatisticsSummaryRebuildService;

    @Autowired
    private ProjectMaliciousRebuildTaskService projectMaliciousRebuildTaskService;

    /**
     * 提交/修改评分。
     *
     * <p>事务边界与失败语义：</p>
     * <ul>
     *   <li>所有请求校验（身份、项目状态/时间窗口、小组存在与归属、评审资格、评分集合完整性、
     *       指标归属、分数范围与精度、服务端 BigDecimal 汇总总分）都在任何数据库写入之前完成；
     *       校验失败抛出 {@link BusinessException}，由 {@code GlobalExceptionHandler} 转为统一
     *       {@code ResponseVO}（HTTP 200 + 业务码），同时触发事务回滚，数据库零变更。</li>
     *   <li>主记录与明细的写入全部位于同一事务内；任何写入异常都会向上抛出（不再被 catch 吞掉
     *       后返回错误响应），保证不会出现“主记录已更新但明细还是旧的”等部分写入。</li>
     *   <li>缓存失效、统计汇总重算、恶意标记重算全部注册在事务提交之后（afterCommit）执行；
     *       事务回滚或提交失败时不会清缓存、也不会触发重算。</li>
     *   <li>并发控制：先共享锁定项目和评分范围，再锁 {@code project_group} 行串行化同组评分；
     *       再通过锁定读（{@code SELECT ... FOR UPDATE}）读取最新主记录。首次插入命中
     *       {@code uk_project_group_user} 唯一约束时自动重试为修改，仍无法处理时抛出
     *       {@link ScoringConflictException}（HTTP 200 + code=409 + retryable=true）。</li>
     * </ul>
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<ScoringRecordVO> submitScore(Long currentUserId, ScoringRecordCreateDTO request) {
        // ---------- 1. 身份校验（只读） ----------
        if (currentUserId == null) {
            throw BusinessException.unauthorized("Token无效");
        }
        if (request == null) {
            throw BusinessException.badRequest("打分请求不能为空");
        }
        Long projectId = request.getProjectId();
        Long groupId = request.getGroupId();
        if (projectId == null || groupId == null) {
            throw BusinessException.badRequest("项目ID和小组ID不能为空");
        }

        // ---------- 2. 项目状态与时间窗口校验 ----------
        ScoringScope scope = projectMapper.lockScoringScope(projectId, currentUserId);
        if (userMapper.selectById(currentUserId) == null) {
            throw BusinessException.unauthorized("用户不存在");
        }
        Project project = projectMapper.selectById(projectId);
        if (scope == null || project == null) {
            throw BusinessException.badRequest("项目不存在");
        }
        if (!"ongoing".equals(project.getStatus())) {
            throw BusinessException.badRequest("项目未开始或已结束，无法打分");
        }
        LocalDateTime now = scoringClock.now().toLocalDateTime();
        if (now.isBefore(project.getStartDate())) {
            throw BusinessException.badRequest("项目尚未开始，无法打分");
        }
        if (ScoringClock.pastDeadline(now, project.getEndDate())) {
            throw BusinessException.badRequest("项目已结束，无法打分");
        }

        // ---------- 3. 小组存在与项目归属校验 ----------
        if (groupInfoMapper.selectById(groupId) == null) {
            throw BusinessException.badRequest("小组不存在");
        }
        List<ProjectGroup> projectGroups = groupMapper.selectByProjectId(projectId);
        boolean groupExistsInProject = projectGroups != null
                && projectGroups.stream().anyMatch(pg -> groupId.equals(pg.getGroupInfoId()));
        if (!groupExistsInProject) {
            throw BusinessException.badRequest("小组不属于该项目");
        }

        // ---------- 4. 评审资格校验 ----------
        if (!scope.eligible()) {
            throw BusinessException.forbidden("您没有权限为该项目打分");
        }

        if (!scope.allows(groupId)) {
            throw BusinessException.forbidden("不能为本组打分");
        }

        // ---------- 5. 评分集合结构校验（空/重复/空值/精度/可存储范围） ----------
        List<ScoringRecordCreateDTO.ScoreDTO> scoreRequests = request.getScores();
        if (scoreRequests == null || scoreRequests.isEmpty()) {
            throw BusinessException.badRequest("打分列表不能为空");
        }
        Map<Long, BigDecimal> normalizedScores = new LinkedHashMap<>();
        for (ScoringRecordCreateDTO.ScoreDTO scoreDTO : scoreRequests) {
            if (scoreDTO == null || scoreDTO.getIndicatorId() == null) {
                throw BusinessException.badRequest("指标ID不能为空");
            }
            Long indicatorId = scoreDTO.getIndicatorId();
            if (normalizedScores.containsKey(indicatorId)) {
                throw BusinessException.badRequest("指标ID不能重复: " + indicatorId);
            }
            normalizedScores.put(indicatorId, normalizeScoreOrThrow(indicatorId, scoreDTO.getScore()));
        }

        // ---------- 6. 指标归属与完整性校验 ----------
        List<ScoringIndicator> indicators = indicatorMapper.selectByStandardId(project.getStandardId());
        if (indicators == null || indicators.isEmpty()) {
            throw BusinessException.badRequest("项目评分标准未配置指标，无法评分");
        }
        Map<Long, ScoringIndicator> indicatorById = new LinkedHashMap<>();
        for (ScoringIndicator indicator : indicators) {
            indicatorById.put(indicator.getId(), indicator);
        }
        for (Long requestedIndicatorId : normalizedScores.keySet()) {
            if (!indicatorById.containsKey(requestedIndicatorId)) {
                throw BusinessException.badRequest("指标ID " + requestedIndicatorId + " 不属于该项目的打分标准");
            }
        }
        if (REQUIRE_ALL_STANDARD_INDICATORS) {
            List<String> missingIndicators = new ArrayList<>();
            for (ScoringIndicator indicator : indicators) {
                if (!normalizedScores.containsKey(indicator.getId())) {
                    missingIndicators.add(indicator.getName() + "(" + indicator.getId() + ")");
                }
            }
            if (!missingIndicators.isEmpty()) {
                throw BusinessException.badRequest("评分必须包含全部指标，缺少: " + String.join("、", missingIndicators));
            }
        }

        // ---------- 7. 分值范围校验 + 构建明细 + 服务端 BigDecimal 汇总总分 ----------
        // 总分完全由服务端从明细汇总，忽略客户端可能传入的任何总分字段（DTO 无该字段）。
        BigDecimal totalScore = BigDecimal.ZERO.setScale(SCORE_MAX_SCALE, RoundingMode.UNNECESSARY);
        List<ScoringRecordDetail> details = new ArrayList<>(scoreRequests.size());
        for (ScoringRecordCreateDTO.ScoreDTO scoreDTO : scoreRequests) {
            Long indicatorId = scoreDTO.getIndicatorId();
            ScoringIndicator indicator = indicatorById.get(indicatorId);
            BigDecimal score = normalizedScores.get(indicatorId);
            int minScore = indicator.getMinScore();
            int maxScore = indicator.getMaxScore();
            if (score.compareTo(BigDecimal.valueOf(minScore)) < 0
                    || score.compareTo(BigDecimal.valueOf(maxScore)) > 0) {
                throw BusinessException.badRequest(String.format(
                        "指标 %s 的打分值 %s 超出范围 [%d, %d]",
                        indicator.getName(), score.toPlainString(), minScore, maxScore));
            }
            totalScore = totalScore.add(score);
            ScoringRecordDetail detail = new ScoringRecordDetail();
            detail.setIndicatorId(indicatorId);
            detail.setScore(score);
            details.add(detail);
        }
        if (totalScore.abs().compareTo(SCORE_DECIMAL_LIMIT) > 0) {
            throw BusinessException.badRequest("总分超出可存储范围");
        }

        // ---------- 8. 加锁并写入（同一项目-小组的评分写入串行化，主记录与明细同一事务） ----------
        // 先锁 project_group 关联行：并发首次提交/修改在同一把锁上排队，避免唯一索引 gap lock 死锁。
        if (recordMapper.lockProjectGroupForUpdate(projectId, groupId) == null) {
            // 校验通过后关联关系被并发删除：仍不写入任何数据
            throw BusinessException.badRequest("小组不属于该项目");
        }

        String maliciousRuleType = normalizeMaliciousRuleType(project.getMaliciousRuleType());
        Integer maliciousFlag = MALICIOUS_RULE_THRESHOLD.equals(maliciousRuleType)
                ? (isScoreMaliciousByThreshold(totalScore, project.getMaliciousScoreLower(), project.getMaliciousScoreUpper()) ? 1 : 0)
                : 0;

        // 锁定读读取最新已提交记录（REPEATABLE READ 下普通 SELECT 可能读到旧快照，不能用于并发判定）
        ScoringRecord existingRecord = recordMapper.selectByUniqueKeyForUpdate(projectId, groupId, currentUserId);
        ScoringRecord record;
        if (existingRecord != null) {
            // 修改已有记录：更新主记录 -> 删除旧明细 -> 写入新明细（同一事务，失败整体回滚）
            record = existingRecord;
            record.setTotalScore(totalScore);
            record.setIsMalicious(maliciousFlag);
            record.setUpdateTime(scoringClock.now().toLocalDateTime());
            updateRecordOrThrow(record);
            detailMapper.deleteByRecordId(record.getId());
        } else {
            // 创建新记录
            record = new ScoringRecord();
            record.setProjectId(projectId);
            record.setGroupInfoId(groupId);
            record.setUserId(currentUserId);
            record.setTotalScore(totalScore);
            record.setIsMalicious(maliciousFlag);
            LocalDateTime createTime = scoringClock.now().toLocalDateTime();
            record.setCreateTime(createTime);
            record.setUpdateTime(createTime);
            try {
                recordMapper.insert(record);
            } catch (DuplicateKeyException duplicateKeyException) {
                // 唯一约束 uk_project_group_user 兜底：正常情况下已被 project_group 行锁串行化；
                // 若仍有其他写入路径抢先在唯一键上插入，则读取最新记录并重试为修改。
                ScoringRecord concurrentRecord = recordMapper.selectByUniqueKeyForUpdate(projectId, groupId, currentUserId);
                if (concurrentRecord == null) {
                    throw new ScoringConflictException("评分正在被其他请求同时提交，请稍后重试", duplicateKeyException);
                }
                existingRecord = concurrentRecord;
                record = concurrentRecord;
                record.setTotalScore(totalScore);
                record.setIsMalicious(maliciousFlag);
                record.setUpdateTime(scoringClock.now().toLocalDateTime());
                updateRecordOrThrow(record);
                detailMapper.deleteByRecordId(record.getId());
                log.warn("并发首次提交命中唯一约束，已自动转为更新已有记录: projectId={}, groupId={}, userId={}, recordId={}",
                        projectId, groupId, currentUserId, record.getId());
            }
        }
        if (record.getId() == null) {
            throw new IllegalStateException("评分记录主键生成失败");
        }

        for (ScoringRecordDetail detail : details) {
            detail.setRecordId(record.getId());
        }
        // 明细唯一性：前置校验已保证指标不重复；修改场景在同一事务内先删旧明细再插入，
        // 数据库层由 uk_record_indicator(record_id, indicator_id) 兜底，异常时整事务回滚。
        detailMapper.insertBatch(details);

        // ---------- 9. AUTO 规则：在事务内按最新已提交的同组评分重算当前记录恶意标记 ----------
        boolean needMaliciousRebuild = MALICIOUS_RULE_AUTO.equals(maliciousRuleType);
        if (needMaliciousRebuild) {
            List<Map<String, Object>> groupScoreRows = recordMapper.selectGroupScoresForUpdate(projectId, groupId);
            boolean currentRecordMalicious = isCurrentRecordMaliciousForProjectGroup(groupScoreRows, record.getId());
            int targetFlag = currentRecordMalicious ? 1 : 0;
            if (!Objects.equals(record.getIsMalicious(), targetFlag)) {
                record.setIsMalicious(targetFlag);
                record.setUpdateTime(scoringClock.now().toLocalDateTime());
                updateRecordOrThrow(record);
            }
        }

        // ---------- 10. 构建响应 ----------
        ScoringRecordVO responseVO = new ScoringRecordVO();
        BeanUtils.copyProperties(record, responseVO);
        responseVO.setGroupId(record.getGroupInfoId());
        responseVO.setScores(details.stream()
                .map(detail -> {
                    ScoringRecordVO.ScoreVO scoreVO = new ScoringRecordVO.ScoreVO();
                    scoreVO.setIndicatorId(detail.getIndicatorId());
                    scoreVO.setScore(detail.getScore());
                    return scoreVO;
                })
                .collect(Collectors.toList()));

        String action = existingRecord != null ? "修改" : "提交";
        log.info("{}打分成功: recordId={}, projectId={}, groupId={}, userId={}, totalScore={}",
                action, record.getId(), projectId, groupId, currentUserId, totalScore);

        // ---------- 11. 仅在事务成功提交后执行缓存失效与统计/恶意标记重算 ----------
        final Long projectIdForCallback = projectId;
        final Long userIdForCallback = currentUserId;
        final String ruleTypeForCallback = maliciousRuleType;
        final BigDecimal maliciousLower = project.getMaliciousScoreLower();
        final BigDecimal maliciousUpper = project.getMaliciousScoreUpper();
        runAfterCommit(() -> {
            runAfterCommitSafely("清除用户项目打分页缓存",
                    () -> scoringRecordCacheUtil.clearUserProjectRecordsCache(projectIdForCallback, userIdForCallback));
            runAfterCommitSafely("清除用户打分概览缓存",
                    () -> scoringOverviewCacheUtil.clearUserOverviewCache(userIdForCallback));
            runAfterCommitSafely("清除项目统计缓存",
                    () -> projectCacheUtil.clearProjectStatisticsCache(projectIdForCallback));
            runAfterCommitSafely("触发项目统计汇总重建",
                    () -> projectStatisticsSummaryRebuildService.rebuildProjectStatisticsSummaryAsync(projectIdForCallback));
            if (needMaliciousRebuild) {
                runAfterCommitSafely("触发项目恶意标记重算",
                        () -> projectMaliciousRebuildTaskService.rebuildProjectMaliciousFlagsAsync(
                                projectIdForCallback, ruleTypeForCallback, maliciousLower, maliciousUpper));
            }
        });

        return ResponseVO.success(action + "成功", responseVO);
    }

    @Override
    public ResponseVO<ScoringRecordVO> getScoreRecord(Long currentUserId, ScoringRecordQueryDTO query) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            ScoringScope scope = projectMapper.selectScoringScope(query.getProjectId(), currentUserId);
            if (scope == null || !scope.assigned()) {
                return ResponseVO.notFound("未找到打分记录");
            }
            if (!scope.allows(query.getGroupId())) {
                return ResponseVO.forbidden("您没有权限查看该小组的打分记录");
            }

            // 2. 查询打分记录
            ScoringRecord record = recordMapper.selectByUniqueKey(
                    query.getProjectId(),
                    query.getGroupId(),
                    currentUserId
            );

            if (record == null) {
                return ResponseVO.notFound("未找到打分记录");
            }

            // 3. 查询明细
            List<ScoringRecordDetail> details = detailMapper.selectByRecordId(record.getId());

            // 4. 构建响应
            ScoringRecordVO responseVO = new ScoringRecordVO();
            BeanUtils.copyProperties(record, responseVO);
            responseVO.setGroupId(record.getGroupInfoId());
            responseVO.setScores(details.stream()
                    .map(detail -> {
                        ScoringRecordVO.ScoreVO scoreVO = new ScoringRecordVO.ScoreVO();
                        scoreVO.setIndicatorId(detail.getIndicatorId());
                        scoreVO.setScore(detail.getScore());
                        return scoreVO;
                    })
                    .collect(Collectors.toList()));

            log.info("查询打分记录成功: projectId={}, groupId={}, userId={}",
                    query.getProjectId(), query.getGroupId(), currentUserId);

            return ResponseVO.success("查询成功", responseVO);

        } catch (Exception e) {
            log.error("查询打分记录异常", e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<ScoringRecordPageVO> getUserProjectRecords(Long currentUserId, Long projectId, ScoringRecordPageQueryDTO query) {
        try {
            // 1. 验证登录态
            if (currentUserId == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            ScoringScope scope = projectMapper.selectScoringScope(projectId, currentUserId);
            if (scope == null) {
                return ResponseVO.notFound("项目不存在");
            }
            if (!scope.eligible()) {
                return ResponseVO.forbidden("您没有权限查看该项目打分记录");
            }

            // 4. 分页参数
            int page = query != null && query.getPage() != null ? query.getPage() : 1;
            int size = query != null && query.getSize() != null ? query.getSize() : 10;
            Integer isMalicious = query != null ? query.getIsMalicious() : null;
            page = Math.max(page, 1);
            size = Math.max(size, 1);
            int offset = (page - 1) * size;

            // 5. 读取缓存
            String cacheKey = RedisKeyUtil.buildScoringRecordPageKey(projectId, currentUserId, isMalicious, page, size);
            Object cache = scope.peer() ? null : scoringRecordCacheUtil.getUserProjectRecordsCache(cacheKey);
            if (cache != null) {
                ScoringRecordPageVO cachedPage = (ScoringRecordPageVO) cache;
                log.info("【缓存命中】获取用户项目打分页记录: projectId={}, userId={}, isMalicious={}, page={}, size={}, total={}",
                        projectId, currentUserId, isMalicious, page, size, cachedPage.getTotal());
                return ResponseVO.success("获取成功", cachedPage);
            }

            // 6. 查询记录与总数
            List<ScoringRecord> records = recordMapper.selectPageByProjectAndUser(
                    projectId, currentUserId, offset, size, isMalicious, scope.ownGroupId());
            Long total = recordMapper.countByProjectAndUser(projectId, currentUserId, isMalicious, scope.ownGroupId());

            // 7. 批量查询明细并构建VO
            List<Long> recordIds = records.stream().map(ScoringRecord::getId).collect(Collectors.toList());
            List<ScoringRecordDetail> allDetails = recordIds.isEmpty()
                    ? Collections.emptyList()
                    : detailMapper.selectByRecordIds(recordIds);

            Map<Long, List<ScoringRecordDetail>> detailMap = allDetails.stream()
                    .collect(Collectors.groupingBy(ScoringRecordDetail::getRecordId));

            List<ScoringRecordVO> recordVOList = records.stream()
                    .map(record -> buildScoringRecordVO(record, detailMap.getOrDefault(record.getId(), Collections.emptyList())))
                    .collect(Collectors.toList());

            ScoringRecordPageVO pageVO = new ScoringRecordPageVO();
            pageVO.setList(recordVOList);
            pageVO.setTotal(total);
            pageVO.setPage(page);
            pageVO.setSize(size);

            // 8. 写入缓存
            if (!scope.peer()) {
                scoringRecordCacheUtil.cacheUserProjectRecords(cacheKey, pageVO);
            }

            log.info("获取用户项目打分页记录成功: projectId={}, userId={}, isMalicious={}, page={}, size={}, count={}, total={}",
                    projectId, currentUserId, isMalicious, page, size, recordVOList.size(), total);
            return ResponseVO.success("获取成功", pageVO);
        } catch (Exception e) {
            log.error("获取用户项目打分页记录异常: projectId={}", projectId, e);
            return ResponseVO.error("获取失败: " + e.getMessage());
        }
    }

    /**
     * 校验并归一化单个分值：拒绝空值、超过 2 位小数（去除末尾 0 后判断）以及超出 decimal(10,2) 范围的值。
     * 返回 scale=2 的 BigDecimal，保证明细、总分与数据库存储值完全一致。
     */
    private BigDecimal normalizeScoreOrThrow(Long indicatorId, BigDecimal rawScore) {
        if (rawScore == null) {
            throw BusinessException.badRequest("指标ID " + indicatorId + " 的打分值不能为空");
        }
        BigDecimal stripped = rawScore.stripTrailingZeros();
        if (stripped.scale() > SCORE_MAX_SCALE) {
            throw BusinessException.badRequest(
                    "指标ID " + indicatorId + " 的打分值 " + rawScore.toPlainString() + " 最多保留2位小数");
        }
        BigDecimal normalized = stripped.setScale(SCORE_MAX_SCALE, RoundingMode.UNNECESSARY);
        if (normalized.abs().compareTo(SCORE_DECIMAL_LIMIT) > 0) {
            throw BusinessException.badRequest("指标ID " + indicatorId + " 的打分值超出可存储范围");
        }
        return normalized;
    }

    private void updateRecordOrThrow(ScoringRecord record) {
        int updated = recordMapper.updateById(record);
        if (updated != 1) {
            throw new ScoringConflictException("评分记录状态已变化，请刷新后重试");
        }
    }

    private String normalizeMaliciousRuleType(String ruleType) {
        if (ruleType == null || ruleType.trim().isEmpty()) {
            return MALICIOUS_RULE_AUTO;
        }
        String normalized = ruleType.trim().toUpperCase();
        if (!MALICIOUS_RULE_THRESHOLD.equals(normalized)) {
            return MALICIOUS_RULE_AUTO;
        }
        return normalized;
    }

    private boolean isScoreMaliciousByThreshold(BigDecimal totalScore, BigDecimal scoreLower, BigDecimal scoreUpper) {
        if (totalScore == null || scoreLower == null || scoreUpper == null) {
            return false;
        }
        return totalScore.compareTo(scoreLower) < 0 || totalScore.compareTo(scoreUpper) > 0;
    }

    private boolean isCurrentRecordMaliciousForProjectGroup(List<Map<String, Object>> groupScoreRows, Long recordId) {
        if (recordId == null) {
            return false;
        }

        if (groupScoreRows == null || groupScoreRows.isEmpty()) {
            return false;
        }

        List<BigDecimal> rawScores = groupScoreRows.stream()
                .map(row -> convertToBigDecimal(row.get("totalScore")))
                .collect(Collectors.toList());
        Set<Integer> abnormalIndexes = detectOutlierIndexes(rawScores);
        if (abnormalIndexes.isEmpty()) {
            return false;
        }

        for (Integer abnormalIndex : abnormalIndexes) {
            if (abnormalIndex == null || abnormalIndex < 0 || abnormalIndex >= groupScoreRows.size()) {
                continue;
            }
            Long abnormalRecordId = toLong(groupScoreRows.get(abnormalIndex).get("recordId"));
            if (recordId.equals(abnormalRecordId)) {
                return true;
            }
        }
        return false;
    }

    private Set<Integer> detectOutlierIndexes(List<BigDecimal> scores) {
        if (scores == null || scores.size() < 4) {
            return Collections.emptySet();
        }
        BigDecimal median = calculateMedian(scores);
        List<BigDecimal> deviations = scores.stream()
                .map(score -> score.subtract(median).abs())
                .collect(Collectors.toList());
        BigDecimal mad = calculateMedian(deviations);

        BigDecimal threshold = mad.multiply(new BigDecimal("1.4826")).multiply(BigDecimal.valueOf(3L));
        BigDecimal thresholdFloor = median.abs().multiply(new BigDecimal("0.05"));
        if (thresholdFloor.compareTo(new BigDecimal("0.50")) < 0) {
            thresholdFloor = new BigDecimal("0.50");
        }
        if (threshold.compareTo(thresholdFloor) < 0) {
            threshold = thresholdFloor;
        }

        BigDecimal lowerBound = median.subtract(threshold);
        Set<Integer> abnormalIndexes = new java.util.HashSet<>();
        for (int i = 0; i < scores.size(); i++) {
            if (scores.get(i).compareTo(lowerBound) < 0) {
                abnormalIndexes.add(i);
            }
        }
        return abnormalIndexes;
    }

    private BigDecimal calculateMedian(List<BigDecimal> scores) {
        if (scores == null || scores.isEmpty()) {
            return BigDecimal.ZERO;
        }
        List<BigDecimal> sortedScores = scores.stream()
                .sorted(BigDecimal::compareTo)
                .collect(Collectors.toList());
        int middle = sortedScores.size() / 2;
        if (sortedScores.size() % 2 == 0) {
            return sortedScores.get(middle - 1)
                    .add(sortedScores.get(middle))
                    .divide(BigDecimal.valueOf(2L), 6, java.math.RoundingMode.HALF_UP);
        }
        return sortedScores.get(middle);
    }

    private BigDecimal convertToBigDecimal(Object obj) {
        if (obj == null) {
            return BigDecimal.ZERO;
        }
        if (obj instanceof BigDecimal bigDecimal) {
            return bigDecimal;
        }
        if (obj instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        return new BigDecimal(obj.toString());
    }

    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(value.toString());
    }

    private ScoringRecordVO buildScoringRecordVO(ScoringRecord record, List<ScoringRecordDetail> details) {
        ScoringRecordVO responseVO = new ScoringRecordVO();
        BeanUtils.copyProperties(record, responseVO);
        responseVO.setGroupId(record.getGroupInfoId());
        responseVO.setScores(details.stream()
                .map(detail -> {
                    ScoringRecordVO.ScoreVO scoreVO = new ScoringRecordVO.ScoreVO();
                    scoreVO.setIndicatorId(detail.getIndicatorId());
                    scoreVO.setScore(detail.getScore());
                    return scoreVO;
                })
                .collect(Collectors.toList()));
        return responseVO;
    }

    /**
     * 在事务成功提交后执行动作；无事务上下文时立即执行（便于单元测试/非事务调用）。
     * 事务回滚或提交失败时 afterCommit 不会被调用。
     */
    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    /**
     * 提交后动作彼此隔离：缓存清理/重算触发失败只记录日志，不影响已提交的评分数据与接口响应。
     */
    private void runAfterCommitSafely(String description, Runnable action) {
        try {
            action.run();
        } catch (Exception e) {
            log.error("事务提交后执行失败（评分数据已提交，不影响正确性）: {}", description, e);
        }
    }
}
