package com.eval.gameeval.controller;

import com.eval.gameeval.aspect.LogRecord;
import com.eval.gameeval.models.DTO.Ai.AiSettingsUpdateDTO;
import com.eval.gameeval.models.VO.AiSettingsVO;
import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.impl.AiSettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** AI 运行配置：仅超级管理员可读/写；API Key 只入不出，审计不记录请求与响应体。 */
@Tag(name = "admin-ai-settings", description = "AI 运行配置，仅超级管理员")
@RestController
@RequestMapping(path = "/admin/ai-settings", produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class AiSettingsController {
    private final AiSettingsService service;
    private final CurrentUserContext currentUserContext;

    @Operation(summary = "读取 AI 运行配置（脱敏，不返回 API Key）")
    @GetMapping
    public ResponseVO<AiSettingsVO> get() {
        return ResponseVO.success(service.getSettings());
    }

    @Operation(summary = "保存 AI 运行配置（实时生效；API Key 留空表示保持不变）")
    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @LogRecord(value = "更新 AI 运行配置", module = "AI配置", includePayload = false)
    public ResponseVO<AiSettingsVO> update(@Valid @RequestBody AiSettingsUpdateDTO request) {
        return ResponseVO.success("AI 配置已保存",
                service.update(currentUserContext.getCurrentUserId(), request));
    }
}
