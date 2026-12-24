package com.eval.gameeval.controller;

import com.eval.gameeval.models.VO.ErrorDetailVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.service.report.AiReportService;
import com.eval.gameeval.service.report.AiReportService.History;
import com.eval.gameeval.service.report.AiReportService.Report;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@Tag(name = "ai-statistics-reports", description = "管理员项目报告，受理后从历史或详情轮询")
@ApiResponse(responseCode = "400", description = "参数格式错误",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = AiReportController.ReportError.class)))
@ApiResponse(responseCode = "503", description = "能力未开启或报告服务不可用",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = AiReportController.ReportError.class)))
@Validated
@RestController
@RequestMapping("/projects/{projectId}/ai-reports")
@RequiredArgsConstructor
public class AiReportController {
    /** Concrete OpenAPI type of the validation and AI error envelope. */
    public static class ReportError extends ResponseVO<ErrorDetailVO> {}

    private static final String ID = "[1-9][0-9]{0,18}";
    private static final String MAX_ID = "9223372036854775807";
    private static final String KEY = "[A-Za-z0-9._:-]{1,96}";
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private final AiReportService reports;

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiResponse(responseCode = "202", description = "受理或幂等返回原报告，业务码 200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "422", description = "没有有效样本",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ReportError.class)))
    public ResponseVO<Report> create(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = KEY) String key) {
        return ResponseVO.success(reports.create(Long.parseLong(projectId), key));
    }

    @PostMapping("/{reportId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiResponse(responseCode = "202", description = "显式重试，复用已冻结快照，业务码 200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "422", description = "尚未冻结且没有有效样本",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ReportError.class)))
    public ResponseVO<Report> retry(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId,
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String reportId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = KEY) String key) {
        return ResponseVO.success(reports.retry(Long.parseLong(projectId), Long.parseLong(reportId), key));
    }

    @GetMapping
    @ApiResponse(responseCode = "200", description = "报告历史", useReturnTypeSchema = true)
    public ResponseVO<History> history(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        return ResponseVO.success(reports.history(Long.parseLong(projectId), page, size));
    }

    @GetMapping("/{reportId}")
    @ApiResponse(responseCode = "200", description = "报告状态和已就绪内容", useReturnTypeSchema = true)
    public ResponseVO<Report> detail(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId,
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String reportId) {
        return ResponseVO.success(reports.detail(Long.parseLong(projectId), Long.parseLong(reportId)));
    }

    @GetMapping("/{reportId}/export")
    @ApiResponse(responseCode = "200", description = "仅 READY 返回附件，其他业务结果为 JSON",
            content = {@Content(mediaType = DOCX, schema = @Schema(type = "string", format = "binary")),
                    @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")),
                    @Content(mediaType = "application/json", schema = @Schema(implementation = ResponseVO.class))})
    public ResponseEntity<byte[]> export(
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String projectId,
            @PathVariable @Pattern(regexp = ID) @DecimalMax(MAX_ID) String reportId,
            @RequestParam @Pattern(regexp = "docx|pdf") String format) {
        byte[] file = reports.export(Long.parseLong(projectId), Long.parseLong(reportId), format);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType("pdf".equals(format) ? MediaType.APPLICATION_PDF : MediaType.parseMediaType(DOCX))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"report-" + reportId + "." + format + "\"")
                .body(file);
    }
}
