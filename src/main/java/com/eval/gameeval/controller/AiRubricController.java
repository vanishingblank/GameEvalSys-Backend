package com.eval.gameeval.controller;

import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.GenerateRequest;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.Result;
import com.eval.gameeval.models.DTO.Scoring.AiRubricDraft.ReviseRequest;
import com.eval.gameeval.models.VO.ErrorDetailVO;
import com.eval.gameeval.models.VO.FieldErrorVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.service.impl.AiRubricDraftService;
import com.eval.gameeval.service.impl.AiRubricDraftService.InvalidRequest;
import com.eval.gameeval.service.impl.AiRubricTasks;
import com.eval.gameeval.service.impl.AiRubricTasks.TaskStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.util.List;

@Tag(name = "ai-rubric-drafts", description = "AI 评分标准草稿，仅 admin/super_admin")
@ApiResponse(responseCode = "200", description = "成功为 code 200，任务不存在或已过期为 code 404，幂等键冲突或结果不可回放为 code 409", useReturnTypeSchema = true)
@ApiResponse(responseCode = "400", description = "请求校验失败，data.errorCode 与 data.errors 提供详情",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ResponseVO.class)))
@ApiResponse(responseCode = "401", description = "未登录或登录已过期",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ResponseVO.class)))
@ApiResponse(responseCode = "403", description = "当前角色没有草稿权限",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ResponseVO.class)))
@ApiResponse(responseCode = "422", description = "生成结果未通过校验，data.errorCode 为 AI_OUTPUT_INVALID 或 AI_OUTPUT_TRUNCATED",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ResponseVO.class)))
@ApiResponse(responseCode = "429", description = "生成额度或频率超限，data.errorCode 为 AI_QUOTA_EXCEEDED",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ResponseVO.class)))
@ApiResponse(responseCode = "503", description = "能力关闭或服务不可用为 AI_UNAVAILABLE，生成超时为 AI_TIMEOUT，详见 data.errorCode",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ResponseVO.class)))
@RestController
@RequestMapping(path = "/ai/scoring-standards/drafts", produces = MediaType.APPLICATION_JSON_VALUE)
public class AiRubricController {
    private final AiRubricDraftService drafts;

    private final AiRubricTasks tasks;

    public AiRubricController(AiRubricDraftService drafts, AiRubricTasks tasks) {
        this.tasks = tasks;
        this.drafts = drafts;
    }

    @Operation(requestBody = @RequestBody(required = true, description = "请求体最大 1 MiB",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = GenerateRequest.class))))
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseVO<Result> generate(@RequestHeader("Idempotency-Key") String key,
                                       @Parameter(hidden = true) InputStream body) {
        return ResponseVO.success(drafts.generate(key, body));
    }

    @Operation(requestBody = @RequestBody(required = true, description = "请求体最大 1 MiB",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ReviseRequest.class))))
    @PostMapping(path = "/revise", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseVO<Result> revise(@RequestHeader("Idempotency-Key") String key,
                                     @Parameter(hidden = true) InputStream body) {
        return ResponseVO.success(drafts.revise(key, body));
    }

    @Operation(requestBody = @RequestBody(required = true, description = "请求体最大 1 MiB",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = GenerateRequest.class))))
    @PostMapping(path = "/async", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseVO<TaskStatus> generateAsync(@RequestHeader("Idempotency-Key") String key,
                                       @Parameter(hidden = true) InputStream body) {
        return ResponseVO.success(tasks.start(drafts.prepareGenerate(key, body)));
    }

    @Operation(requestBody = @RequestBody(required = true, description = "请求体最大 1 MiB",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE, schema = @Schema(implementation = ReviseRequest.class))))
    @PostMapping(path = "/revise/async", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseVO<TaskStatus> reviseAsync(@RequestHeader("Idempotency-Key") String key,
                                     @Parameter(hidden = true) InputStream body) {
        return ResponseVO.success(tasks.start(drafts.prepareRevise(key, body)));
    }

    @GetMapping("/tasks/{taskId}")
    public ResponseVO<TaskStatus> status(@PathVariable String taskId) {
        return ResponseVO.success(tasks.status(taskId));
    }

    @ExceptionHandler(InvalidRequest.class)
    public ResponseEntity<ResponseVO<ErrorDetailVO>> invalidRequest(InvalidRequest ex) {
        List<FieldErrorVO> errors = "JSON_PARSE_ERROR".equals(ex.errorCode())
                ? List.of() : List.of(new FieldErrorVO(ex.field(), ex.getMessage()));
        ErrorDetailVO detail = new ErrorDetailVO(ex.errorCode(), errors);
        return ResponseEntity.badRequest().body(new ResponseVO<>(400, ex.getMessage(), detail));
    }
}
