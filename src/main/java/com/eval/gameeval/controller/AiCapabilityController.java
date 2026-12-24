package com.eval.gameeval.controller;

import com.eval.gameeval.models.VO.ResponseVO;
import com.eval.gameeval.service.impl.AiGenerationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AiCapabilityController {
    private final AiGenerationService service;

    @GetMapping("/ai/capabilities")
    public ResponseVO<AiGenerationService.Capabilities> capabilities() {
        return ResponseVO.success(service.capabilities());
    }
}
