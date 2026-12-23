package com.eval.gameeval.controller;

import com.eval.gameeval.models.VO.GroupIndicatorStatisticsVO;
import com.eval.gameeval.models.VO.ProjectStatisticsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.IProjectStatisticsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

/**
 * 项目统计控制器
 */
@Slf4j
@Tag(name = "project-statistics", description = "项目统计与导出（admin/super_admin；导出接口返回 xlsx/csv 二进制流）")
@RestController
@RequestMapping("/projects")
public class ProjectStatisticsController {

    @Resource
    private CurrentUserContext currentUserContext;

    @Resource
    private IProjectStatisticsService projectStatisticsService;

    /**
     * 获取项目打分统计
     */
    @GetMapping("/{projectId}/statistics")
    public ResponseEntity<ResponseVO<ProjectStatisticsVO>> getProjectStatistics(
            @PathVariable Long projectId) {

        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<ProjectStatisticsVO> response = projectStatisticsService.getProjectStatistics(currentUserId, projectId);
        return ResponseEntity.ok(response);
    }

    /**
     * 获取项目内指定小组的指标平均得分明细
     */
    @GetMapping("/{projectId}/statistics/groups/{groupId}")
    public ResponseEntity<ResponseVO<GroupIndicatorStatisticsVO>> getGroupIndicatorStatistics(
            @PathVariable Long projectId,
            @PathVariable Long groupId) {

        Long currentUserId = currentUserContext.getCurrentUserId();
        ResponseVO<GroupIndicatorStatisticsVO> response =
            projectStatisticsService.getGroupIndicatorStatistics(currentUserId, projectId, groupId);
        return ResponseEntity.ok(response);
    }

    /**
     * 导出项目打分数据
     */
    @Operation(
            summary = "导出项目打分数据",
            description = "format=excel（默认）返回 xlsx，format=csv 返回 CSV 附件；成功时响应为二进制文件流（非 ResponseVO），文件名在 Content-Disposition 中。"
    )
    @ApiResponse(responseCode = "200", description = "二进制文件流（xlsx 或 csv）",
            content = {
                    @Content(mediaType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                    @Content(mediaType = "text/csv")
            })
    @GetMapping("/{projectId}/export")
    public void exportProjectData(
            @PathVariable Long projectId,
            @RequestParam(required = false, defaultValue = "excel") String format,
            HttpServletResponse response) throws IOException {

        Long currentUserId = currentUserContext.getCurrentUserId();
        projectStatisticsService.exportProjectData(currentUserId, projectId, format, response);
    }

    /**
     * 导出项目内各小组评分汇总（指标平均分 + 分类总分平均分）
     */
    @Operation(
            summary = "导出项目内各小组评分汇总",
            description = "format=excel（默认）返回 xlsx，format=csv 返回 CSV 附件；成功时响应为二进制文件流（非 ResponseVO）。"
    )
    @ApiResponse(responseCode = "200", description = "二进制文件流（xlsx 或 csv）",
            content = {
                    @Content(mediaType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                    @Content(mediaType = "text/csv")
            })
    @GetMapping("/{projectId}/export/group-indicator-items")
    public void exportProjectGroupIndicatorItemScores(
            @PathVariable Long projectId,
            @RequestParam(required = false, defaultValue = "excel") String format,
            HttpServletResponse response) throws IOException {

        Long currentUserId = currentUserContext.getCurrentUserId();
        projectStatisticsService.exportProjectGroupIndicatorItemScores(currentUserId, projectId, format, response);
    }

    /**
     * 导出项目内被判定为异常的打分记录（方案B）
     */
    @Operation(
            summary = "导出项目内异常打分记录",
            description = "固定返回 xlsx 二进制文件流（非 ResponseVO），文件名在 Content-Disposition 中。"
    )
    @ApiResponse(responseCode = "200", description = "xlsx 二进制文件流",
            content = @Content(mediaType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
    @GetMapping("/{projectId}/export/abnormal-scores")
    public void exportAbnormalScoringRecords(
            @PathVariable Long projectId,
            HttpServletResponse response) throws IOException {

        Long currentUserId = currentUserContext.getCurrentUserId();
        projectStatisticsService.exportAbnormalScoringRecords(currentUserId, projectId, response);
    }


}
