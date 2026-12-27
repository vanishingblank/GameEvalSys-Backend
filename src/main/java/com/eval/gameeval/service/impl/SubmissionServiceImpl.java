package com.eval.gameeval.service.impl;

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
import com.eval.gameeval.service.ISubmissionService;
import com.eval.gameeval.service.submission.SubmissionGradeJobs;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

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
    private ProjectMapper projectMapper;

    @Resource
    private SubmissionRecordMapper submissionRecordMapper;

    @Resource
    private UserMapper userMapper;

    @Resource
    private FileReceiptVerifier fileReceiptVerifier;

    @Resource
    private SubmissionGradeJobs submissionGradeJobs;

    @Override
    public ResponseVO<List<SubmissionProjectVO>> getMySubmissionProjects(Long currentUserId) {
        try {
            User currentUser = loadCurrentUser(currentUserId);
            if (currentUser == null) {
                return ResponseVO.unauthorized("Token无效");
            }

            List<Project> projects = projectMapper.selectSubmissionEnabledProjects();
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

            FileReceiptClaims projectFile;
            FileReceiptClaims pptFile;
            try {
                projectFile = fileReceiptVerifier.verify(
                        request.getFileReceipt(), currentUserId, request.getProjectId(), "project");
                pptFile = fileReceiptVerifier.verify(
                        request.getPptReceipt(), currentUserId, request.getProjectId(), "ppt");
            } catch (IllegalArgumentException e) {
                return ResponseVO.badRequest(e.getMessage());
            }

            LocalDateTime now = LocalDateTime.now();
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

            if (existingRecord == null) {
                SubmissionRecord newRecord = new SubmissionRecord()
                        .setProjectId(request.getProjectId())
                        .setUserId(currentUserId)
                        .setDescription(defaultString(request.getDescription()))
                        .setStatus(STATUS_PENDING)
                        .setSubmitCount(1)
                        .setFilePath(projectFile.filePath())
                        .setFileHash(projectFile.fileHash())
                        .setFileSize(projectFile.size())
                        .setFileOriginalName(projectFile.originalFileName())
                        .setPptPath(pptFile.filePath())
                        .setPptHash(pptFile.fileHash())
                        .setPptSize(pptFile.size())
                        .setPptOriginalName(pptFile.originalFileName())
                        .setReviewerId(null)
                        .setFinalScore(null)
                        .setReviewComment(null)
                        .setReviewedAt(null)
                        .setCreateTime(now)
                        .setUpdateTime(now);
                submissionRecordMapper.insert(newRecord);
            } else {
                existingRecord
                        .setDescription(defaultString(request.getDescription()))
                        .setStatus(STATUS_PENDING)
                        .setSubmitCount(hasSubmitted ? existingRecord.getSubmitCount() + 1 : 1)
                        .setFilePath(projectFile.filePath())
                        .setFileHash(projectFile.fileHash())
                        .setFileSize(projectFile.size())
                        .setFileOriginalName(projectFile.originalFileName())
                        .setPptPath(pptFile.filePath())
                        .setPptHash(pptFile.fileHash())
                        .setPptSize(pptFile.size())
                        .setPptOriginalName(pptFile.originalFileName())
                        .setReviewerId(null)
                        .setFinalScore(null)
                        .setReviewComment(null)
                        .setReviewedAt(null)
                        .setUpdateTime(now);
                submissionRecordMapper.updateById(existingRecord);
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

            String normalizedFileType = request.getFileType() == null ? "" : request.getFileType().trim().toLowerCase();
            if (!"project".equals(normalizedFileType) && !"ppt".equals(normalizedFileType)) {
                return ResponseVO.badRequest("文件类型不支持");
            }

            LocalDateTime now = LocalDateTime.now();
            SubmissionRecord record = submissionRecordMapper.selectByUserAndProjectId(request.getUserId(), request.getProjectId());
            boolean hasSubmitted = record != null
                    && record.getSubmitCount() != null
                    && record.getSubmitCount() > 0;
            if (hasSubmitted && !Boolean.TRUE.equals(project.getEnableResubmit())) {
                return ResponseVO.badRequest("当前项目不允许覆盖提交");
            }

            if (record == null) {
                record = new SubmissionRecord()
                        .setProjectId(request.getProjectId())
                        .setUserId(request.getUserId())
                        .setDescription("")
                        .setStatus(STATUS_PENDING)
                        .setSubmitCount(0)
                        .setReviewerId(null)
                        .setFinalScore(null)
                        .setReviewComment(null)
                        .setReviewedAt(null)
                        .setCreateTime(now);
                applyCallbackFile(record, request, normalizedFileType);
                record.setUpdateTime(now);
                submissionRecordMapper.insert(record);
            } else {
                applyCallbackFile(record, request, normalizedFileType);
                record.setUpdateTime(now);
                submissionRecordMapper.updateById(record);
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

    private void applyCallbackFile(SubmissionRecord record, SubmissionUploadCallbackDTO request, String fileType) {
        if ("project".equals(fileType)) {
            record
                    .setFilePath(request.getFilePath())
                    .setFileHash(request.getFileHash())
                    .setFileSize(request.getSize())
                    .setFileOriginalName(request.getOriginalFileName());
            return;
        }

        record
                .setPptPath(request.getFilePath())
                .setPptHash(request.getFileHash())
                .setPptSize(request.getSize())
                .setPptOriginalName(request.getOriginalFileName());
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
