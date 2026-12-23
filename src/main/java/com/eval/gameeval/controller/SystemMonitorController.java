package com.eval.gameeval.controller;

import com.eval.gameeval.aspect.LogRecord;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.models.VO.SystemMonitorVO;
import com.eval.gameeval.service.ISystemMonitorService;
import jakarta.annotation.Resource;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@Tag(name = "admin-monitor", description = "系统监控、日志与 SSE 事件流（super_admin）")
@RestController
@RequestMapping("/admin/monitor")
public class SystemMonitorController {

    @Resource
    private ISystemMonitorService systemMonitorService;

    @GetMapping(value = "/stream", produces = "text/event-stream")
    public ResponseEntity<SseEmitter> stream() {
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .header(HttpHeaders.CONNECTION, "keep-alive")
                .header("X-Accel-Buffering", "no")
                .body(systemMonitorService.openStream());
    }

    @GetMapping("/dashboard")
    @LogRecord(value = "查询服务监控总览", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO>> getDashboard() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getDashboard()));
    }

    @GetMapping("/overview")
    @LogRecord(value = "查询服务监控总览信息", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.OverviewVO>> getOverview() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getOverview()));
    }

    @GetMapping("/health")
    @LogRecord(value = "查询服务健康状态", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.HealthVO>> getHealth() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getHealth()));
    }

    @GetMapping("/datasource")
    @LogRecord(value = "查询数据源状态", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.DataSourceVO>> getDataSource() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getDataSource()));
    }

    @GetMapping("/redis")
    @LogRecord(value = "查询Redis状态", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.RedisVO>> getRedis() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getRedis()));
    }

    @GetMapping("/jvm")
    @LogRecord(value = "查询JVM状态", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.JvmVO>> getJvm() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getJvm()));
    }

    @GetMapping("/os")
    @LogRecord(value = "查询主机状态", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.OsVO>> getOs() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getOs()));
    }

    @GetMapping("/config")
    @LogRecord(value = "查询监控配置摘要", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<SystemMonitorVO.ConfigVO>> getConfig() {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getConfig()));
    }

    @GetMapping("/logs")
    @LogRecord(value = "查询最近告警日志", module = "SystemMonitor")
    public ResponseEntity<ResponseVO<List<SystemMonitorVO.LogVO>>> getLogs(
            @RequestParam(value = "limit", defaultValue = "5") Integer limit
    ) {
        return ResponseEntity.ok(ResponseVO.success("查询成功", systemMonitorService.getLogs(limit)));
    }
}
