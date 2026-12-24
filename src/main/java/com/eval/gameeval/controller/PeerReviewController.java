package com.eval.gameeval.controller;

import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.service.impl.PeerReviewService;
import com.eval.gameeval.service.impl.PeerReviewService.PeerReviewBasis;
import com.eval.gameeval.service.impl.PeerReviewService.PeerReviewGroup;
import com.eval.gameeval.service.impl.PeerReviewService.PeerReviewResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/projects/{projectId}/score-reviews")
@RequiredArgsConstructor
@Tag(name = "peer-score-reviews", description = "教师手动复核已截止的互评项目，仅 admin/super_admin")
public class PeerReviewController {
    private final PeerReviewService reviews;

    @GetMapping
    @Operation(summary = "列出互评项目的作品组，普通项目返回空列表")
    public ResponseVO<List<PeerReviewGroup>> listPeerReviewGroups(
            @Parameter(schema = @Schema(type = "string")) @PathVariable long projectId) {
        return ResponseVO.success(reviews.groups(projectId));
    }

    @GetMapping("/{groupId}")
    @Operation(summary = "核对复核依据版本，截止前不返回样本数")
    public ResponseVO<PeerReviewBasis> peerReviewBasis(
            @Parameter(schema = @Schema(type = "string")) @PathVariable long projectId,
            @Parameter(schema = @Schema(type = "string")) @PathVariable long groupId) {
        return ResponseVO.success(reviews.basis(projectId, groupId));
    }

    public record PeerReviewRequest(String version) {}

    @PostMapping("/{groupId}")
    @Operation(summary = "按当前版本生成一次性匿名复核结果，依据变化或重复请求返回业务码 409")
    public ResponseVO<PeerReviewResult> generatePeerReview(
            @Parameter(schema = @Schema(type = "string")) @PathVariable long projectId,
            @Parameter(schema = @Schema(type = "string")) @PathVariable long groupId,
            @RequestBody PeerReviewRequest request, @RequestHeader("Idempotency-Key") String key,
            HttpServletRequest http) {
        return ResponseVO.success(reviews.generate(projectId, groupId, request.version(), key,
                http.getHeader("Authorization")));
    }
}
