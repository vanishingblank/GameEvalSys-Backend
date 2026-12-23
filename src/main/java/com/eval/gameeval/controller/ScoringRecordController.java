package com.eval.gameeval.controller;

import com.eval.gameeval.models.DTO.Scoring.ScoringRecordCreateDTO;
import com.eval.gameeval.models.DTO.Scoring.ScoringRecordQueryDTO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.ScoringRecordVO;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.IScoringRecordService;
import jakarta.annotation.Resource;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 打分记录控制器
 */
@Slf4j
@Tag(name = "scoring-records", description = "评分记录提交与查询（scorer 仅能读写自己的记录）")
@RestController
@RequestMapping("/scoring/records")
public class ScoringRecordController {
    @Resource
    private CurrentUserContext currentUserContext;

    @Resource
    private IScoringRecordService scoringRecordService;

    /**
     * 提交/修改打分（幂等 upsert：同一用户对同一项目-小组只存在一条评分记录）。
     *
     * <p>响应契约：</p>
     * <ul>
     *   <li>成功：HTTP 200，{@code code=200}，{@code data} 为评分记录（总分由服务端按明细汇总）。</li>
     *   <li>业务校验失败（空/重复/缺失/无效指标、越界、精度、项目状态/时间窗口、小组归属、评审资格）：
     *       HTTP 200 + {@code code=400/401/403/404}，数据库零变更。</li>
     *   <li>请求体结构校验失败（Bean Validation，如 scores 缺失/为空、字段为 null）：
     *       沿用既有全局约定，HTTP 400 + {@code code=400} + {@code data.errorCode=VALIDATION_ERROR}。</li>
     *   <li>并发冲突：HTTP 200 + {@code code=409} + {@code retryable=true}；事务已完整回滚，
     *       前端可重试同一请求或刷新后重试。</li>
     *   <li>非预期服务端/数据库错误：HTTP 500 + {@code code=500} + {@code retryable=false}。</li>
     * </ul>
     */
    @PostMapping
    public ResponseEntity<ResponseVO<ScoringRecordVO>> submitScore(@Valid @RequestBody ScoringRecordCreateDTO request) {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<ScoringRecordVO> response = scoringRecordService.submitScore(currentUserId, request);
        return ResponseEntity.ok(response);
    }

    /**
     * 获取用户对指定小组的打分记录
     */
    @GetMapping
    public ResponseEntity<ResponseVO<ScoringRecordVO>> getScoreRecord(ScoringRecordQueryDTO query) {
        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<ScoringRecordVO> response = scoringRecordService.getScoreRecord(currentUserId, query);
        return ResponseEntity.ok(response);
    }

}
