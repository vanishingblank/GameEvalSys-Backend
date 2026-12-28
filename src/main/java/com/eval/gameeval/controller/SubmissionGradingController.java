package com.eval.gameeval.controller;

import com.eval.gameeval.models.DTO.Submission.SubmissionAiRetryRequest;
import com.eval.gameeval.models.DTO.Submission.SubmissionGradingQueryDTO;
import com.eval.gameeval.models.DTO.Submission.SubmissionReturnRequest;
import com.eval.gameeval.models.DTO.Submission.SubmissionScoreRequest;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SubmissionPageVO;
import com.eval.gameeval.models.VO.SubmissionRecordVO;
import com.eval.gameeval.models.VO.SubmissionScoreVO;
import com.eval.gameeval.models.VO.SubmissionStatsVO;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.ISubmissionGradingService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "submission-grading", description = "教师作业评分与 AI 参考评分（admin/super_admin/scorer）")
@RestController
@RequestMapping("/submissions")
public class SubmissionGradingController {
    @Resource
    private CurrentUserContext currentUserContext;

    @Resource
    private ISubmissionGradingService gradingService;

    @GetMapping("/grading-list")
    public ResponseEntity<ResponseVO<SubmissionPageVO>> getGradingList(@Valid SubmissionGradingQueryDTO query) {
        ResponseVO<SubmissionPageVO> response = gradingService.getGradingList(
                currentUserContext.getCurrentUserId(), query);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/grading-stats")
    public ResponseEntity<ResponseVO<SubmissionStatsVO>> getGradingStats(
            @RequestParam(required = false) Long projectId) {
        ResponseVO<SubmissionStatsVO> response = gradingService.getGradingStats(
                currentUserContext.getCurrentUserId(), projectId);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{submissionId}")
    public ResponseEntity<ResponseVO<SubmissionRecordVO>> getGradingDetail(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId) {
        ResponseVO<SubmissionRecordVO> response = gradingService.getGradingDetail(
                currentUserContext.getCurrentUserId(), submissionId);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{submissionId}/ai-score")
    public ResponseEntity<ResponseVO<SubmissionScoreVO>> getAiScore(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId) {
        ResponseVO<SubmissionScoreVO> response = gradingService.getAiScore(
                currentUserContext.getCurrentUserId(), submissionId);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{submissionId}/ai-score/retry")
    public ResponseEntity<ResponseVO<SubmissionScoreVO>> retryAiScore(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId,
            @Valid @RequestBody SubmissionAiRetryRequest request) {
        return ResponseEntity.ok(gradingService.retryAiScore(
                currentUserContext.getCurrentUserId(), submissionId, Long.parseLong(request.runId())));
    }

    @PostMapping("/{submissionId}/score")
    public ResponseEntity<ResponseVO<SubmissionScoreVO>> saveScore(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId,
            @Valid @RequestBody SubmissionScoreRequest request) {
        ResponseVO<SubmissionScoreVO> response = gradingService.saveScore(
                currentUserContext.getCurrentUserId(), submissionId, request);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/{submissionId}/score/finalize")
    public ResponseEntity<ResponseVO<SubmissionScoreVO>> finalizeScore(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId,
            @Valid @RequestBody SubmissionScoreRequest request) {
        ResponseVO<SubmissionScoreVO> response = gradingService.finalizeScore(
                currentUserContext.getCurrentUserId(), submissionId, request);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/{submissionId}/return")
    public ResponseEntity<ResponseVO<SubmissionScoreVO>> returnSubmission(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId,
            @Valid @RequestBody(required = false) SubmissionReturnRequest request) {
        ResponseVO<SubmissionScoreVO> response = gradingService.returnSubmission(
                currentUserContext.getCurrentUserId(), submissionId, request);
        return ResponseEntity.ok(response);
    }
}
