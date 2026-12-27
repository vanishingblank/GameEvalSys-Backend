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
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Tag(name = "submissions", description = "作品提交记录、历史与上传回调")
@RestController
@RequestMapping("/submissions")
public class SubmissionController {
    @Resource
    private CurrentUserContext currentUserContext;

    @Resource
    private ISubmissionService submissionService;

    @GetMapping("/{submissionId}/files/{fileType}")
    @ApiResponse(responseCode = "200", description = "已核验的作业附件",
            content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "400", description = "作业编号或文件类型无效")
    @ApiResponse(responseCode = "401", description = "未登录")
    @ApiResponse(responseCode = "404", description = "作业附件不存在、不可访问或完整性校验失败")
    public ResponseEntity<?> download(
            @Parameter(schema = @Schema(type = "string", pattern = "^[1-9][0-9]*$"))
            @PathVariable Long submissionId,
            @Parameter(schema = @Schema(allowableValues = {"project", "ppt"}))
            @PathVariable String fileType) {
        var result = submissionService.download(currentUserContext.getCurrentUserId(), submissionId, fileType);
        var file = result.getData();
        if (file == null) {
            return ResponseEntity.status(result.getCode()).cacheControl(CacheControl.noStore())
                    .header("X-Error-Written", "1").body(result);
        }
        String name = file.name().replaceAll("[\\p{Cntrl}\\\\/\"]", "_");
        var disposition = ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(file.size())
                .body(new InputStreamResource(file.input()));
    }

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
