package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.mapper.ProjectScorerMapper;
import com.eval.gameeval.mapper.SubmissionRecordMapper;
import com.eval.gameeval.mapper.SubmissionScoreMapper;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Submission.AiSubmissionResult;
import com.eval.gameeval.models.DTO.Submission.SubmissionGradingQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionReturnRequest;
import com.eval.gameeval.models.DTO.Submission.SubmissionScoreRequest;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SubmissionPageVO;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.VO.SubmissionScoreVO;
import com.eval.gameeval.models.VO.SubmissionStatsVO;
import com.eval.gameeval.models.entity.Project;
import com.eval.gameeval.models.entity.SubmissionRecord;
import com.eval.gameeval.models.entity.SubmissionScore;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.service.ISubmissionGradingService;
import com.eval.gameeval.service.submission.SubmissionGradeHash;
import com.eval.gameeval.service.submission.SubmissionGradeJobs;
import com.eval.gameeval.service.submission.SubmissionGradeRow;
import com.eval.gameeval.service.submission.SubmissionRubric;
import com.eval.gameeval.service.submission.SubmissionRubricLoader;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class SubmissionGradingServiceImpl implements ISubmissionGradingService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> STATUSES = Set.of("pending", "scoring", "scored", "returned");
    private static final Set<String> GRADER_ROLES = Set.of("admin", "super_admin", "scorer");

    private final UserMapper users;
    private final ProjectMapper projects;
    private final ProjectScorerMapper projectScorers;
    private final SubmissionRecordMapper submissions;
    private final SubmissionScoreMapper scores;
    private final SubmissionGradeJobs gradeJobs;
    private final SubmissionRubricLoader rubricLoader;
    private final ObjectMapper json;

    @Override
    public ResponseVO<SubmissionPageVO> getGradingList(Long currentUserId, SubmissionGradingQueryDTO query) {
        User user = requireGrader(currentUserId);
        SubmissionGradingQueryDTO safe = query == null ? new SubmissionGradingQueryDTO() : query;
        int page = Math.max(1, safe.getPage() == null ? 1 : safe.getPage());
        int size = Math.max(1, Math.min(100, safe.getSize() == null ? 10 : safe.getSize()));
        String status = normalizeStatusFilter(safe.getStatus());
        String keyword = safe.getKeyword() == null ? null : safe.getKeyword().strip();
        if (keyword != null && keyword.isEmpty()) keyword = null;
        if (safe.getProjectId() != null) {
            requireProjectAccess(user, safe.getProjectId());
        }
        boolean restrict = !isManager(user);
        List<SubmissionRecordVO> list = submissions.selectGradingList(user.getId(), restrict,
                safe.getProjectId(), status, keyword, (page - 1) * size, size);
        gradeJobs.attachSummaries(list);
        Long total = submissions.countGradingList(user.getId(), restrict, safe.getProjectId(), status, keyword);
        return ResponseVO.success("查询成功", new SubmissionPageVO()
                .setList(list).setTotal(total == null ? 0L : total).setPage(page).setSize(size));
    }

    @Override
    public ResponseVO<SubmissionStatsVO> getGradingStats(Long currentUserId, Long projectId) {
        User user = requireGrader(currentUserId);
        if (projectId != null) {
            requireProjectAccess(user, projectId);
        }
        SubmissionStatsVO stats = submissions.selectGradingStats(user.getId(), !isManager(user), projectId);
        if (stats == null) stats = new SubmissionStatsVO();
        if (stats.getTotal() == null) stats.setTotal(0L);
        if (stats.getPending() == null) stats.setPending(0L);
        if (stats.getScoring() == null) stats.setScoring(0L);
        if (stats.getScored() == null) stats.setScored(0L);
        if (stats.getReturned() == null) stats.setReturned(0L);
        return ResponseVO.success("查询成功", stats);
    }

    @Override
    public ResponseVO<SubmissionRecordVO> getGradingDetail(Long currentUserId, Long submissionId) {
        User user = requireGrader(currentUserId);
        if (submissionId == null || submissionId <= 0) throw BusinessException.badRequest("提交记录ID不能为空");
        SubmissionRecordVO detail = submissions.selectGradingDetail(submissionId);
        if (detail == null) throw BusinessException.notFound("提交记录不存在");
        requireProjectAccess(user, detail.getProjectId());
        return ResponseVO.success("查询成功", detail);
    }

    @Override
    public ResponseVO<SubmissionScoreVO> getAiScore(Long currentUserId, Long submissionId) {
        SubmissionRecord record = requireAiSubmission(currentUserId, submissionId, false);
        Optional<SubmissionGradeRow> row = gradeJobs.find(submissionId);
        if (row.isEmpty()) {
            return ResponseVO.success("暂无 AI 评分结果", null);
        }
        SubmissionGradeRow grade = row.get();
        if (!grade.inputHash().equals(SubmissionGradeHash.of(record))) {
            return ResponseVO.success("提交已更新，暂无对应 AI 评分结果", null);
        }
        SubmissionScoreVO vo = aiStatus(grade, record);
        if ("READY".equals(grade.status()) && grade.resultJson() != null) {
            AiSubmissionResult result;
            try {
                result = json.readValue(grade.resultJson(), AiSubmissionResult.class);
            } catch (JsonProcessingException invalid) {
                return ResponseVO.error("AI 评分结果不可用");
            }
            vo.setTotalScore(result.totalScore())
                    .setMaxScore(result.maxScore())
                    .setComment(result.comment())
                    .setAiReasoning(result.reasoning())
                    .setAiConfidence(result.aiConfidence())
                    .setIsFinal(false)
                    .setDimensionScores(toDimensions(record.getProjectId(), result.dimensionScores()));
        }
        return ResponseVO.success("查询成功", vo);
    }

    private SubmissionScoreVO aiStatus(SubmissionGradeRow grade, SubmissionRecord record) {
        return new SubmissionScoreVO()
                .setSubmissionId(grade.submissionId())
                .setSubmitCount(record.getSubmitCount())
                .setRunId(Long.toString(grade.currentRunId()))
                .setStatus(grade.status())
                .setScorerType("ai")
                .setErrorCode(grade.errorCode())
                .setRetryable(grade.canRetry())
                .setScoredAt(grade.updatedAt());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ResponseVO<SubmissionScoreVO> retryAiScore(Long currentUserId, Long submissionId, long failedRunId) {
        SubmissionRecord record = requireAiSubmission(currentUserId, submissionId, true);
        return ResponseVO.success("AI 评分已重新排队", aiStatus(gradeJobs.retry(record, failedRunId), record));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<SubmissionScoreVO> saveScore(Long currentUserId, Long submissionId,
                                                   SubmissionScoreRequest request) {
        User user = requireGrader(currentUserId);
        PreparedScore prepared = prepareScore(submissionId, user, request);
        SubmissionRecord record = prepared.record();
        if ("scored".equals(record.getStatus())) {
            throw BusinessException.badRequest("该提交已评分，修改分数后请直接提交评分");
        }
        SubmissionScore existing = scores.selectTeacherScore(submissionId, user.getId());
        LocalDateTime now = LocalDateTime.now(ZONE);
        boolean insert = existing == null;
        SubmissionScore row = insert ? new SubmissionScore()
                .setSubmissionId(submissionId).setScorerId(user.getId()).setScorerType("teacher")
                .setCreateTime(now) : existing;
        row.setTotalScore(prepared.totalScore())
                .setMaxScore(prepared.maxScore())
                .setComment(defaultString(request.getComment()))
                .setDimensionScores(prepared.dimensionJson())
                .setIsFinal(false)
                .setAiConfidence(null)
                .setAiReasoning(null)
                .setUpdateTime(now);
        if (insert) {
            scores.insert(row);
        } else {
            scores.updateById(row);
        }
        if ("pending".equals(record.getStatus()) || "returned".equals(record.getStatus())) {
            record.setStatus("scoring").setUpdateTime(now);
            submissions.updateById(record);
        }
        return ResponseVO.success("评分草稿已保存",
                teacherScoreView(row, record));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<SubmissionScoreVO> finalizeScore(Long currentUserId, Long submissionId,
                                                       SubmissionScoreRequest request) {
        User user = requireGrader(currentUserId);
        PreparedScore prepared = prepareScore(submissionId, user, request);
        SubmissionRecord record = prepared.record();
        LocalDateTime now = LocalDateTime.now(ZONE);
        SubmissionScore existing = scores.selectTeacherScore(submissionId, user.getId());
        boolean insert = existing == null;
        SubmissionScore row = insert ? new SubmissionScore()
                .setSubmissionId(submissionId).setScorerId(user.getId()).setScorerType("teacher")
                .setCreateTime(now) : existing;
        row.setTotalScore(prepared.totalScore())
                .setMaxScore(prepared.maxScore())
                .setComment(defaultString(request.getComment()))
                .setDimensionScores(prepared.dimensionJson())
                .setIsFinal(true)
                .setAiConfidence(null)
                .setAiReasoning(null)
                .setUpdateTime(now);
        if (insert) {
            scores.insert(row);
        } else {
            scores.updateById(row);
        }
        if (row.getId() != null) {
            scores.clearFinalExcept(submissionId, row.getId());
        }
        record.setStatus("scored")
                .setFinalScore(prepared.totalScore())
                .setReviewerId(user.getId())
                .setReviewComment(defaultString(request.getComment()))
                .setReviewedAt(now)
                .setUpdateTime(now);
        submissions.updateById(record);
        return ResponseVO.success("评分已提交", teacherScoreView(row, record));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<SubmissionScoreVO> returnSubmission(Long currentUserId, Long submissionId,
                                                          SubmissionReturnRequest request) {
        User user = requireGrader(currentUserId);
        if (submissionId == null || submissionId <= 0) throw BusinessException.badRequest("提交记录ID不能为空");
        SubmissionRecord record = submissions.selectByIdForUpdate(submissionId);
        if (record == null) throw BusinessException.notFound("提交记录不存在");
        requireProjectAccess(user, record.getProjectId());
        LocalDateTime now = LocalDateTime.now(ZONE);
        record.setStatus("returned")
                .setFinalScore(null)
                .setReviewerId(user.getId())
                .setReviewComment(request == null ? null : defaultString(request.getComment()))
                .setReviewedAt(now)
                .setUpdateTime(now);
        submissions.updateById(record);
        scores.clearFinalExcept(submissionId, -1L);
        return ResponseVO.success("已打回", new SubmissionScoreVO()
                .setSubmissionId(submissionId)
                .setStatus("returned")
                .setScorerType("teacher")
                .setScorerId(user.getId())
                .setReviewComment(record.getReviewComment())
                .setTotalScore(null)
                .setScoredAt(now));
    }

    private PreparedScore prepareScore(Long submissionId, User user, SubmissionScoreRequest request) {
        if (submissionId == null || submissionId <= 0) throw BusinessException.badRequest("提交记录ID不能为空");
        if (request == null || request.getTotalScore() == null) throw BusinessException.badRequest("总分不能为空");
        SubmissionRecord record = submissions.selectByIdForUpdate(submissionId);
        if (record == null) throw BusinessException.notFound("提交记录不存在");
        requireProjectAccess(user, record.getProjectId());
        Project project = projects.selectById(record.getProjectId());
        if (project == null) throw BusinessException.notFound("项目不存在");
        SubmissionRubric rubric = rubricLoader.load(project.getStandardId())
                .orElseThrow(() -> BusinessException.badRequest("项目评分标准未配置评分指标"));
        BigDecimal maxScore = scale(rubric.maxScore(), "满分");
        BigDecimal totalScore = range(request.getTotalScore(), BigDecimal.ZERO, maxScore, "总分");
        String dimensionJson = validateDimensions(request.getDimensionScores(), rubric);
        return new PreparedScore(record, totalScore, maxScore, dimensionJson);
    }

    private String validateDimensions(List<SubmissionScoreRequest.DimensionScore> dimensions,
                                      SubmissionRubric rubric) {
        if (dimensions == null || dimensions.isEmpty()) return null;
        if (dimensions.size() > rubric.items().size()) {
            throw BusinessException.badRequest("指标评分数量超出范围");
        }
        List<SubmissionRubric.Item> items = rubric.items();
        Set<Long> seen = new HashSet<>();
        List<SubmissionScoreRequest.DimensionScore> normalized = new ArrayList<>();
        for (SubmissionScoreRequest.DimensionScore dimension : dimensions) {
            if (dimension == null) throw BusinessException.badRequest("指标评分不能为空");
            String rawId = firstText(dimension.getDimensionId(), dimension.getIndicatorId());
            SubmissionRubric.Item item = null;
            if (rawId != null) {
                Long id = parseId(rawId);
                item = items.stream().filter(candidate -> candidate.id().equals(id)).findFirst().orElse(null);
            } else if (dimension.getDimensionName() != null) {
                String name = dimension.getDimensionName().strip();
                item = items.stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElse(null);
            }
            if (item == null) throw BusinessException.badRequest("评分指标不存在");
            if (!seen.add(item.id())) throw BusinessException.badRequest("评分指标重复");
            BigDecimal score = range(dimension.getScore(), item.minScore(), item.maxScore(),
                    "指标“" + item.name() + "”");
            if (dimension.getComment() != null && dimension.getComment().length() > 300) {
                throw BusinessException.badRequest("指标评语最多300个字符");
            }
            if (dimension.getAiEvidence() != null && dimension.getAiEvidence().length() > 300) {
                throw BusinessException.badRequest("指标依据最多300个字符");
            }
            SubmissionScoreRequest.DimensionScore copy = new SubmissionScoreRequest.DimensionScore();
            copy.setDimensionId(Long.toString(item.id()));
            copy.setDimensionName(item.name());
            copy.setScore(score);
            copy.setMinScore(item.minScore().setScale(2, RoundingMode.UNNECESSARY));
            copy.setMaxScore(item.maxScore().setScale(2, RoundingMode.UNNECESSARY));
            copy.setComment(dimension.getComment() == null ? "" : dimension.getComment());
            copy.setAiEvidence(dimension.getAiEvidence());
            normalized.add(copy);
        }
        try {
            return json.writeValueAsString(normalized);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private BigDecimal range(BigDecimal value, BigDecimal min, BigDecimal max, String field) {
        if (value == null) throw BusinessException.badRequest(field + "不能为空");
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() > 2) throw BusinessException.badRequest(field + "最多保留两位小数");
        if (value.compareTo(min) < 0 || value.compareTo(max) > 0) {
            throw BusinessException.badRequest(field + "超出允许范围");
        }
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private BigDecimal scale(BigDecimal value, String field) {
        if (value == null) throw BusinessException.badRequest(field + "无效");
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private Long parseId(String raw) {
        if (!raw.matches("[1-9][0-9]{0,18}")) throw BusinessException.badRequest("评分指标ID无效");
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw BusinessException.badRequest("评分指标ID无效");
        }
    }

    private List<SubmissionScoreVO.DimensionScoreVO> toDimensions(
            Long projectId, List<AiSubmissionResult.Dimension> dimensions) {
        if (dimensions == null || dimensions.isEmpty()) return List.of();
        Map<Long, SubmissionScoreVO.DimensionScoreVO> byId = new LinkedHashMap<>();
        for (AiSubmissionResult.Dimension dimension : dimensions) {
            Long id;
            try {
                id = Long.parseLong(dimension.indicatorId());
            } catch (RuntimeException invalid) {
                throw BusinessException.notFound("AI 评分指标无效");
            }
            var view = new SubmissionScoreVO.DimensionScoreVO()
                    .setDimensionId(id)
                    .setDimensionName(dimension.indicatorName())
                    .setScore(dimension.score())
                    .setMaxScore(dimension.maxScore())
                    .setMinScore(dimension.minScore())
                    .setComment(dimension.comment())
                    .setAiEvidence(dimension.evidence());
            if (dimension.rubric() != null) applyRubric(view, dimension.rubric());
            byId.put(id, view);
        }
        if (dimensions.stream().anyMatch(dimension -> dimension.rubric() != null)) return List.copyOf(byId.values());

        // 旧结果缺少分类。只按同一标准中的指标 ID 回填，已删除的指标保留原分数、依据和相对顺序。
        Project project = projects.selectById(projectId);
        if (project == null) return List.copyOf(byId.values());
        List<SubmissionScoreVO.DimensionScoreVO> result = new ArrayList<>();
        rubricLoader.load(project.getStandardId()).ifPresent(rubric -> {
            for (SubmissionRubric.Item item : rubric.items()) {
                var view = byId.remove(item.id());
                if (view == null) continue;
                applyRubric(view, item.snapshot());
                result.add(view);
            }
        });
        result.addAll(byId.values());
        return result;
    }

    private static void applyRubric(SubmissionScoreVO.DimensionScoreVO view, AiSubmissionResult.RubricSnapshot rubric) {
        view.setCategoryId(rubric.categoryId())
                .setCategoryName(rubric.categoryName())
                .setCategoryDescription(rubric.categoryDescription())
                .setDescription(rubric.description())
                .setRubricLevels(rubric.rubricLevels());
    }

    private SubmissionScoreVO teacherScoreView(SubmissionScore row, SubmissionRecord record) {
        SubmissionScoreVO vo = new SubmissionScoreVO()
                .setId(row.getId())
                .setSubmissionId(row.getSubmissionId())
                .setStatus(record.getStatus())
                .setScorerType("teacher")
                .setScorerId(row.getScorerId())
                .setTotalScore(row.getTotalScore())
                .setMaxScore(row.getMaxScore())
                .setComment(row.getComment())
                .setReviewComment(record.getReviewComment())
                .setIsFinal(Boolean.TRUE.equals(row.getIsFinal()))
                .setScoredAt(record.getReviewedAt());
        return vo;
    }

    private User requireGrader(Long currentUserId) {
        User user = currentUserId == null ? null : users.selectById(currentUserId);
        if (user == null || !Boolean.TRUE.equals(user.getIsEnabled()) || Boolean.TRUE.equals(user.getIsDeleted())
                || !GRADER_ROLES.contains(user.getRole())) {
            throw BusinessException.forbidden("无权评分作业");
        }
        return user;
    }

    private boolean isManager(User user) {
        return "admin".equals(user.getRole()) || "super_admin".equals(user.getRole());
    }

    private void requireProjectAccess(User user, Long projectId) {
        if (projectId == null || projectId <= 0) throw BusinessException.badRequest("项目ID无效");
        if (isManager(user)) return;
        if (!"scorer".equals(user.getRole())
                || projectScorers.countByProjectAndUser(projectId, user.getId()) == 0) {
            throw BusinessException.forbidden("无权查看该项目作业");
        }
    }

    private SubmissionRecord requireAiSubmission(Long currentUserId, Long submissionId, boolean forUpdate) {
        User user = requireGrader(currentUserId);
        if (submissionId == null || submissionId <= 0) throw BusinessException.badRequest("提交记录ID不能为空");
        SubmissionRecord record = forUpdate ? submissions.selectByIdForUpdate(submissionId)
                : submissions.selectById(submissionId);
        if (record == null || record.getSubmitCount() == null || record.getSubmitCount() <= 0) {
            throw BusinessException.notFound("提交记录不存在");
        }
        requireProjectAccess(user, record.getProjectId());
        return record;
    }

    private String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) return null;
        String normalized = status.strip().toLowerCase();
        if (!STATUSES.contains(normalized)) throw BusinessException.badRequest("状态筛选无效");
        return normalized;
    }

    private static String firstText(String... values) {
        if (values == null) return null;
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.strip();
        }
        return null;
    }

    private static String defaultString(String value) {
        return value == null ? "" : value;
    }

    private record PreparedScore(SubmissionRecord record, BigDecimal totalScore, BigDecimal maxScore,
                                 String dimensionJson) {}
}
