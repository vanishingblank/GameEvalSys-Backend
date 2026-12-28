package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.ClassroomPublicationMapper;
import com.eval.gameeval.mapper.ProjectMapper;
import com.eval.gameeval.mapper.SubmissionRecordMapper;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.DTO.Submission.SubmissionCreateDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionHistoryQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionUploadCallbackDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SubmissionHistoryPageVO;
import com.eval.gameeval.models.VO.SubmissionProjectVO;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.VO.SubmissionScoreVO;
import com.eval.gameeval.models.entity.Project;
import com.eval.gameeval.models.entity.SubmissionRecord;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.security.FileReceiptClaims;
import com.eval.gameeval.security.FileReceiptVerifier;
import com.eval.gameeval.service.ISubmissionGradingService;
import com.eval.gameeval.service.ISubmissionService;
import com.eval.gameeval.service.ScoringClock;
import com.eval.gameeval.service.submission.SubmissionGradeJobs;
import com.eval.gameeval.service.submission.SubmissionSourceException;
import com.eval.gameeval.service.submission.SubmissionStorage;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Slf4j
@Service
public class SubmissionServiceImpl implements ISubmissionService {
    private static final String STATUS_PENDING = "pending";
    private static final String STATUS_SCORING = "scoring";
    private static final String STATUS_SCORED = "scored";
    private static final String STATUS_RETURNED = "returned";
    private static final String DEFAULT_PROJECT_FILE_TYPES = "zip,rar,7z";
    private static final String DEFAULT_PPT_FILE_TYPES = "ppt,pptx,pdf";
    private static final Long DEFAULT_PROJECT_FILE_MAX_SIZE = 524288000L;
    private static final Long DEFAULT_PPT_FILE_MAX_SIZE = 104857600L;

    @Resource
    private SubmissionStorage storage;

    @Resource
    private ISubmissionGradingService gradingService;

    @Resource
    private ScoringClock scoringClock;

    @Resource
    private ProjectMapper projectMapper;

    @Resource
    private ClassroomPublicationMapper classroomPublications;

    @Resource
    private SubmissionRecordMapper submissionRecordMapper;

    @Resource
    private UserMapper userMapper;

    @Resource
    private FileReceiptVerifier fileReceiptVerifier;

    @Resource
    private SubmissionGradeJobs submissionGradeJobs;

    @Override
    public ResponseVO<Download> download(Long userId, Long submissionId, String fileType) {
        if (submissionId == null || submissionId <= 0 || !("project".equals(fileType) || "ppt".equals(fileType))) {
            return ResponseVO.badRequest("作业编号或文件类型无效");
        }
        User user = loadCurrentUser(userId);
        if (user == null || !Boolean.TRUE.equals(user.getIsEnabled()) || Boolean.TRUE.equals(user.getIsDeleted())) {
            return ResponseVO.unauthorized("登录状态已失效");
        }
        SubmissionRecordVO record;
        if ("normal".equals(user.getRole())) {
            record = submissionRecordMapper.selectGradingDetail(submissionId);
            if (record == null || !userId.equals(record.getUserId())) {
                return missingAttachment();
            }
        } else {
            try {
                record = gradingService.getGradingDetail(userId, submissionId).getData();
            } catch (BusinessException ex) {
                if (ex.getCode() == 403 || ex.getCode() == 404) return missingAttachment();
                throw ex;
            }
        }

        boolean project = "project".equals(fileType);
        String name = project ? record.getFileOriginalName() : record.getPptOriginalName();
        if (!hasText(name)) return missingAttachment();
        String path = project ? record.getFilePath() : record.getPptPath();
        String hash = project ? record.getFileHash() : record.getPptHash();
        Long size = project ? record.getFileSize() : record.getPptSize();
        try {
            var input = storage.openVerified(path, hash, size);
            return ResponseVO.success(new Download(name, size, input));
        } catch (SubmissionSourceException ex) {
            return missingAttachment();
        }
    }

    private ResponseVO<Download> missingAttachment() {
        return ResponseVO.notFound("作业附件不存在或不可访问");
    }

    @Override
    public ResponseVO<List<SubmissionProjectVO>> getMySubmissionProjects(Long currentUserId) {
        try {
            User currentUser = loadCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            List<Project> projects = projectMapper.selectSubmissionEnabledProjects(currentUserId);
            List<SubmissionProjectVO> result = new ArrayList<>();
            for (Project project : projects) {
                if (project == null) {
                    continue;
                }
                result.add(buildSubmissionProject(project));
            }
            return ResponseVO.success("查询成功", result);
        } catch (Exception e) {
            log.error("查询学生可提交项目列表异常: userId={}", currentUserId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<SubmissionRecordVO> getMySubmission(Long currentUserId, Long projectId) {
        try {
            User currentUser = loadCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }
            if (projectId == null || projectId <= 0) {
                return ResponseVO.badRequest("项目ID不能为空");
            }

            if (!classroomPublications.canSubmit(projectId, currentUserId)) {
                return ResponseVO.forbidden("无权在该课堂项目提交作业");
            }
            SubmissionRecordVO record = submissionRecordMapper.selectDetailByUserAndProjectId(currentUserId, projectId);
            return ResponseVO.success("查询成功", record);
        } catch (Exception e) {
            log.error("查询我的提交记录异常: userId={}, projectId={}", currentUserId, projectId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<SubmissionRecordVO> createSubmission(Long currentUserId, SubmissionCreateDTO request) {
        try {
            User currentUser = loadCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            Project project = projectMapper.selectById(request.getProjectId());
            if (project == null) {
                return ResponseVO.badRequest("项目不存在");
            }
            if (!Boolean.TRUE.equals(project.getIsEnabled())) {
                return ResponseVO.badRequest("当前项目未启用");
            }
            if (!Boolean.TRUE.equals(project.getAllowSubmission())) {
                return ResponseVO.badRequest("当前项目未开启作业提交");
            }
            if (!classroomPublications.canSubmit(project.getId(), currentUser.getId())) {
                return ResponseVO.forbidden("无权在该课堂项目提交作业");
            }

            FileReceiptClaims projectFile;
            FileReceiptClaims pptFile;
            try {
                projectFile = fileReceiptVerifier.verify(
                        request.getFileReceipt(), currentUserId, request.getProjectId(), "project");
                pptFile = verifyDefenseFile(request, currentUserId, project.getSubmissionPptMode());
            } catch (IllegalArgumentException e) {
                return ResponseVO.badRequest(e.getMessage());
            }

            if (!storage.accepts(projectFile.filePath(), projectFile.size())
                    || (pptFile != null && !storage.accepts(pptFile.filePath(), pptFile.size()))) {
                return ResponseVO.badRequest("文件存储位置不可用，请重新上传或联系管理员");
            }

            LocalDateTime now = scoringClock.now().toLocalDateTime();
            String submissionWindowError = validateSubmissionWindow(project, now);
            if (submissionWindowError != null) {
                return ResponseVO.badRequest(submissionWindowError);
            }

            SubmissionRecord existingRecord = submissionRecordMapper.selectByUserAndProjectId(currentUserId, request.getProjectId());
            boolean hasSubmitted = existingRecord != null
                    && existingRecord.getSubmitCount() != null
                    && existingRecord.getSubmitCount() > 0;
            if (hasSubmitted && !Boolean.TRUE.equals(project.getEnableResubmit())) {
                return ResponseVO.badRequest("当前项目不允许覆盖提交");
            }

            SubmissionRecord submission = existingRecord == null
                    ? new SubmissionRecord().setProjectId(request.getProjectId()).setUserId(currentUserId).setCreateTime(now)
                    : existingRecord;
            submission.setDescription(defaultString(request.getDescription()))
                    .setStatus(STATUS_PENDING)
                    .setSubmitCount(hasSubmitted ? existingRecord.getSubmitCount() + 1 : 1)
                    .setFilePath(projectFile.filePath())
                    .setFileHash(projectFile.fileHash())
                    .setFileSize(projectFile.size())
                    .setFileOriginalName(projectFile.originalFileName())
                    .setPptPath(pptFile == null ? null : pptFile.filePath())
                    .setPptHash(pptFile == null ? null : pptFile.fileHash())
                    .setPptSize(pptFile == null ? null : pptFile.size())
                    .setPptOriginalName(pptFile == null ? null : pptFile.originalFileName())
                    .setReviewerId(null)
                    .setFinalScore(null)
                    .setReviewComment(null)
                    .setReviewedAt(null)
                    .setUpdateTime(now);
            if (existingRecord == null) {
                submissionRecordMapper.insert(submission);
            } else {
                submissionRecordMapper.updateById(submission);
            }

            SubmissionRecordVO record = submissionRecordMapper.selectDetailByUserAndProjectId(currentUserId, request.getProjectId());
            if (Boolean.TRUE.equals(project.getEnableAiScoring()) && record != null && record.getId() != null) {
                enqueueAiGradingAfterCommit(currentUserId, record.getId());
            }
            return ResponseVO.success(existingRecord == null ? "提交成功" : "覆盖提交成功", record);
        } catch (Exception e) {
            log.error("创建学生提交记录异常: userId={}, projectId={}", currentUserId, request.getProjectId(), e);
            return ResponseVO.error("提交失败: " + e.getMessage());
        }
    }

    private FileReceiptClaims verifyDefenseFile(SubmissionCreateDTO request, Long userId, String mode) {
        boolean omitted = request.getPptReceipt() == null && request.getPptPath() == null
                && request.getPptHash() == null && request.getPptSize() == null && request.getPptOriginalName() == null;
        if (omitted) {
            if ("OPTIONAL".equals(mode) || "DISABLED".equals(mode)) {
                return null;
            }
            throw new IllegalArgumentException("当前项目必须提交答辩材料");
        }
        if ("DISABLED".equals(mode)) {
            throw new IllegalArgumentException("当前项目不收取答辩材料");
        }
        if (!hasText(request.getPptReceipt()) || !hasText(request.getPptPath()) || !hasText(request.getPptHash())
                || request.getPptSize() == null || !hasText(request.getPptOriginalName())) {
            throw new IllegalArgumentException("答辩材料信息不完整，请重新上传");
        }
        return fileReceiptVerifier.verify(request.getPptReceipt(), userId, request.getProjectId(), "ppt");
    }

    /**
     * 学生请求只负责登记任务；AI 失败、额度不足或队列已满都不能回滚已成功的提交。
     * 提交事务提交后再用独立事务登记，避免在 HTTP 线程调用模型。
     */
    private void enqueueAiGradingAfterCommit(Long userId, Long submissionId) {
        Runnable task = () -> {
            try {
                submissionGradeJobs.enqueue(userId, submissionId);
            } catch (RuntimeException failure) {
                log.warn("登记 AI 作业评分失败: submissionId={}, error={}", submissionId,
                        failure.getClass().getSimpleName());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    @Override
    public ResponseVO<SubmissionHistoryPageVO> getMySubmissionHistory(Long currentUserId, SubmissionHistoryQueryDTO query) {
        try {
            User currentUser = loadCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            SubmissionHistoryQueryDTO safeQuery = query != null ? query : new SubmissionHistoryQueryDTO();
            int page = safeQuery.getPage() != null ? safeQuery.getPage() : 1;
            int size = safeQuery.getSize() != null ? safeQuery.getSize() : 10;
            page = Math.max(page, 1);
            size = Math.max(size, 1);
            int offset = (page - 1) * size;

            List<SubmissionRecordVO> list = submissionRecordMapper.selectHistory(currentUserId, safeQuery.getProjectId(), offset, size);
            Long total = submissionRecordMapper.countHistory(currentUserId, safeQuery.getProjectId());

            SubmissionHistoryPageVO pageVO = new SubmissionHistoryPageVO()
                    .setList(list)
                    .setTotal(total == null ? 0L : total)
                    .setPage(page)
                    .setSize(size);
            return ResponseVO.success("查询成功", pageVO);
        } catch (Exception e) {
            log.error("查询我的提交历史异常: userId={}", currentUserId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    public ResponseVO<SubmissionScoreVO> getMySubmissionScore(Long currentUserId, Long submissionId) {
        try {
            User currentUser = loadCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }
            if (submissionId == null || submissionId <= 0) {
                return ResponseVO.badRequest("提交记录ID不能为空");
            }

            SubmissionRecord record = submissionRecordMapper.selectByIdAndUserId(submissionId, currentUserId);
            if (record == null) {
                return ResponseVO.notFound("提交记录不存在");
            }

            if (!STATUS_SCORED.equals(record.getStatus()) && record.getFinalScore() == null && !hasText(record.getReviewComment())) {
                return ResponseVO.success("查询成功", null);
            }

            SubmissionScoreVO scoreVO = new SubmissionScoreVO()
                    .setSubmissionId(record.getId())
                    .setStatus(record.getStatus())
                    .setTotalScore(record.getFinalScore())
                    .setMaxScore(null)
                    .setReviewComment(record.getReviewComment())
                    .setScoredAt(record.getReviewedAt());
            return ResponseVO.success("查询成功", scoreVO);
        } catch (Exception e) {
            log.error("查询学生提交评分结果异常: userId={}, submissionId={}", currentUserId, submissionId, e);
            return ResponseVO.error("查询失败: " + e.getMessage());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ResponseVO<SubmissionRecordVO> handleUploadCallback(SubmissionUploadCallbackDTO request) {
        try {
            User currentUser = loadCurrentUser(request.getUserId());
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            Project project = projectMapper.selectById(request.getProjectId());
            if (project == null) {
                return ResponseVO.badRequest("项目不存在");
            }
            if (!Boolean.TRUE.equals(project.getIsEnabled())) {
                return ResponseVO.badRequest("当前项目未启用");
            }
            if (!Boolean.TRUE.equals(project.getAllowSubmission())) {
                return ResponseVO.badRequest("当前项目未开启作业提交");
            }
            if (!classroomPublications.canSubmit(project.getId(), currentUser.getId())) {
                return ResponseVO.forbidden("无权在该课堂项目提交作业");
            }

            String normalizedFileType = request.getFileType() == null ? "" : request.getFileType().trim().toLowerCase();
            if (!"project".equals(normalizedFileType) && !"ppt".equals(normalizedFileType)) {
                return ResponseVO.badRequest("文件类型不支持");
            }

            // 旧回调没有签名回执，不能为新模式写入附件，也不能利用可空列创建缺少材料的记录。
            if (!"REQUIRED".equals(project.getSubmissionPptMode())) {
                return ResponseVO.badRequest("请通过作业提交接口提交文件和上传回执");
            }
            SubmissionRecord record = submissionRecordMapper.selectByUserAndProjectId(request.getUserId(), request.getProjectId());
            if (record == null || !hasText(record.getPptPath()) || !hasText(record.getPptHash())
                    || record.getPptSize() == null || !hasText(record.getPptOriginalName())) {
                return ResponseVO.badRequest("请先提交完整的作业及上传回执");
            }
            if (record.getSubmitCount() != null && record.getSubmitCount() > 0 && !Boolean.TRUE.equals(project.getEnableResubmit())) {
                return ResponseVO.badRequest("当前项目不允许覆盖提交");
            }
            // 旧回调只能确认已签收文件。更换下载目标必须提交带签名的回执。
            if (!matchesCallback(record, request, normalizedFileType)) {
                return ResponseVO.badRequest("更换附件请重新提交作业和上传回执");
            }

            SubmissionRecordVO result = submissionRecordMapper.selectDetailByUserAndProjectId(request.getUserId(), request.getProjectId());
            return ResponseVO.success("上传回调处理成功", result);
        } catch (Exception e) {
            log.error("处理BFF上传回调异常: userId={}, projectId={}, fileType={}",
                    request.getUserId(), request.getProjectId(), request.getFileType(), e);
            return ResponseVO.error("上传回调处理失败: " + e.getMessage());
        }
    }

    private User loadCurrentUser(Long currentUserId) {
        if (currentUserId == null) {
            return null;
        }
        return userMapper.selectById(currentUserId);
    }

    private boolean matchesCallback(SubmissionRecord record, SubmissionUploadCallbackDTO request, String fileType) {
        boolean project = "project".equals(fileType);
        return Objects.equals(request.getFilePath(), project ? record.getFilePath() : record.getPptPath())
                && Objects.equals(request.getFileHash(), project ? record.getFileHash() : record.getPptHash())
                && Objects.equals(request.getSize(), project ? record.getFileSize() : record.getPptSize())
                && Objects.equals(request.getOriginalFileName(), project ? record.getFileOriginalName() : record.getPptOriginalName());
    }

    private SubmissionProjectVO buildSubmissionProject(Project project) {
        LocalDateTime startDate = project.getSubmissionStartDate() != null ? project.getSubmissionStartDate() : project.getStartDate();
        LocalDateTime endDate = project.getSubmissionEndDate() != null ? project.getSubmissionEndDate() : project.getEndDate();
        return new SubmissionProjectVO()
                .setId(project.getId())
                .setName(project.getName())
                .setStatus(project.getStatus())
                .setAllowSubmission(Boolean.TRUE.equals(project.getAllowSubmission()))
                .setSubmissionStartDate(startDate)
                .setSubmissionEndDate(endDate)
                .setSubmissionFileTypes(hasText(project.getSubmissionFileTypes()) ? project.getSubmissionFileTypes() : DEFAULT_PROJECT_FILE_TYPES)
                .setSubmissionPptMode(project.getSubmissionPptMode())
                .setSubmissionPptTypes(hasText(project.getSubmissionPptTypes()) ? project.getSubmissionPptTypes() : DEFAULT_PPT_FILE_TYPES)
                .setSubmissionMaxSize(project.getSubmissionMaxSize() != null ? project.getSubmissionMaxSize() : DEFAULT_PROJECT_FILE_MAX_SIZE)
                .setSubmissionPptMaxSize(project.getSubmissionPptMaxSize() != null ? project.getSubmissionPptMaxSize() : DEFAULT_PPT_FILE_MAX_SIZE)
                .setSubmissionRequired(Boolean.TRUE.equals(project.getSubmissionRequired()))
                .setEnableAiScoring(Boolean.TRUE.equals(project.getEnableAiScoring()))
                .setEnableResubmit(project.getEnableResubmit() == null ? true : project.getEnableResubmit());
    }

    private String validateSubmissionWindow(Project project, LocalDateTime now) {
        LocalDateTime startDate = project.getSubmissionStartDate() != null ? project.getSubmissionStartDate() : project.getStartDate();
        LocalDateTime endDate = project.getSubmissionEndDate() != null ? project.getSubmissionEndDate() : project.getEndDate();

        if (startDate != null && now.isBefore(startDate)) {
            return "提交时间尚未开始";
        }
        if (endDate != null && now.isAfter(endDate)) {
            return "提交已截止";
        }
        return null;
    }

    private boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private String defaultString(String value) {
        return value == null ? "" : value;
    }
}
