package com.eval.gameeval.controller;

import com.eval.gameeval.models.DTO.Submission.SubmissionCreateDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionHistoryQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionScoreQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionUploadCallbackDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SubmissionHistoryPageVO;
import com.eval.gameeval.models.VO.SubmissionProjectVO;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.VO.SubmissionScoreVO;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.ISubmissionService;
import jakarta.annotation.Resource;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "submissions", description = "作品提交记录、历史与上传回调")
@RestController
@RequestMapping("/submissions")
public class SubmissionController {
    @Resource
    private CurrentUserContext currentUserContext;

    @Resource
    private ISubmissionService submissionService;

    @GetMapping("/my/projects")
    public ResponseEntity<ResponseVO<List<SubmissionProjectVO>>> getMySubmissionProjects() {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<List<SubmissionProjectVO>> response = submissionService.getMySubmissionProjects(currentUserId);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/my")
    public ResponseEntity<ResponseVO<SubmissionRecordVO>> getMySubmission(@Valid SubmissionQueryDTO query) {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<SubmissionRecordVO> response = submissionService.getMySubmission(currentUserId, query.getProjectId());
        return ResponseEntity.ok(response);
    }

    @PostMapping
    public ResponseEntity<ResponseVO<SubmissionRecordVO>> createSubmission(@Valid @RequestBody SubmissionCreateDTO request) {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<SubmissionRecordVO> response = submissionService.createSubmission(currentUserId, request);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/my/history")
    public ResponseEntity<ResponseVO<SubmissionHistoryPageVO>> getMySubmissionHistory(@Valid SubmissionHistoryQueryDTO query) {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<SubmissionHistoryPageVO> response = submissionService.getMySubmissionHistory(currentUserId, query);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/my/score")
    public ResponseEntity<ResponseVO<SubmissionScoreVO>> getMySubmissionScore(@Valid SubmissionScoreQueryDTO query) {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<SubmissionScoreVO> response = submissionService.getMySubmissionScore(currentUserId, query.getSubmissionId());
        return ResponseEntity.ok(response);
    }

    @PostMapping("/callback")
    public ResponseEntity<ResponseVO<SubmissionRecordVO>> handleUploadCallback(@Valid @RequestBody SubmissionUploadCallbackDTO request) {
        request.setUserId(currentUserContext.getCurrentUserId());
        ResponseVO<SubmissionRecordVO> response = submissionService.handleUploadCallback(request);
        return ResponseEntity.ok(response);
    }
}
