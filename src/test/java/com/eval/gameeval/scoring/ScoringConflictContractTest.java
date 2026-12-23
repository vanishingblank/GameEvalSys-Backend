package com.eval.gameeval.scoring;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.exception.GlobalExceptionHandler;
import com.eval.gameeval.exception.ScoringConflictException;
import com.eval.gameeval.models.VO.ResponseVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B04（Issue #29）冲突/重试响应契约测试。
 *
 * <p>契约（前端需知）：</p>
 * <ul>
 *   <li>业务校验失败：HTTP 200 + {@code code=400/401/403/404}，不携带 retryable。</li>
 *   <li>并发冲突：HTTP 200 + {@code code=409} + {@code retryable=true}，事务已回滚，可安全重试。</li>
 *   <li>服务端/数据库非预期错误：HTTP 500 + {@code code=500} + {@code retryable=false}。</li>
 *   <li>成功响应结构保持不变：{@code code=200, message, data}，不新增必填字段。</li>
 * </ul>
 */
@DisplayName("B04 冲突/重试响应契约测试")
class ScoringConflictContractTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ContractProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("U-B04-C01: 业务校验错误 → HTTP 200 + code=400，且不携带 retryable")
    void businessErrorShouldReturnHttp200WithBusinessCode() throws Exception {
        mockMvc.perform(get("/contract-probe/business"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("评分必须包含全部指标，缺少: 创新程度(9003)"))
                .andExpect(jsonPath("$.retryable").doesNotExist());
    }

    @Test
    @DisplayName("U-B04-C02: 评分并发冲突异常 → HTTP 200 + code=409 + retryable=true")
    void scoringConflictShouldReturnRetryable409() throws Exception {
        mockMvc.perform(get("/contract-probe/conflict"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("评分正在被其他请求同时提交，请稍后重试"))
                .andExpect(jsonPath("$.retryable").value(true));
    }

    @Test
    @DisplayName("U-B04-C03: 通用业务冲突 → HTTP 200 + code=409 + retryable=true")
    void genericBusinessConflictShouldReturnRetryable409() throws Exception {
        mockMvc.perform(get("/contract-probe/business-conflict"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.retryable").value(true));
    }

    @Test
    @DisplayName("U-B04-C04: 唯一约束冲突/行锁冲突/锁等待超时 → HTTP 200 + code=409 + retryable=true")
    void springConcurrencyExceptionsShouldReturnRetryable409() throws Exception {
        for (String path : new String[]{"/contract-probe/duplicate", "/contract-probe/lock", "/contract-probe/timeout"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(409))
                    .andExpect(jsonPath("$.message").value("数据正在被同时写入，请稍后重试"))
                    .andExpect(jsonPath("$.retryable").value(true));
        }
    }

    @Test
    @DisplayName("U-B04-C05: 数据完整性/非预期运行时异常 → HTTP 500 + code=500 + retryable=false")
    void unexpectedErrorsShouldReturnNonRetryable500() throws Exception {
        for (String path : new String[]{"/contract-probe/integrity", "/contract-probe/runtime"}) {
            mockMvc.perform(get(path))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value(500))
                    .andExpect(jsonPath("$.retryable").value(false));
        }
    }

    @Test
    @DisplayName("U-B04-C06: ResponseVO.conflict 工厂返回 code=409、retryable=true，data 仍为 null")
    void responseVoConflictFactory() {
        ResponseVO<Void> conflict = ResponseVO.conflict("冲突");
        org.assertj.core.api.Assertions.assertThat(conflict.getCode()).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(conflict.getRetryable()).isTrue();
        org.assertj.core.api.Assertions.assertThat(conflict.getData()).isNull();

        ResponseVO<Void> nonRetryable = ResponseVO.conflict("冲突", false);
        org.assertj.core.api.Assertions.assertThat(nonRetryable.getCode()).isEqualTo(409);
        org.assertj.core.api.Assertions.assertThat(nonRetryable.getRetryable()).isFalse();
    }

    @RestController
    @RequestMapping("/contract-probe")
    static class ContractProbeController {

        @GetMapping("/business")
        public ResponseVO<Void> business() {
            throw BusinessException.badRequest("评分必须包含全部指标，缺少: 创新程度(9003)");
        }

        @GetMapping("/business-conflict")
        public ResponseVO<Void> businessConflict() {
            throw BusinessException.conflict("业务冲突");
        }

        @GetMapping("/conflict")
        public ResponseVO<Void> conflict() {
            throw new ScoringConflictException("评分正在被其他请求同时提交，请稍后重试");
        }

        @GetMapping("/duplicate")
        public ResponseVO<Void> duplicate() {
            throw new DuplicateKeyException("uk_project_group_user");
        }

        @GetMapping("/lock")
        public ResponseVO<Void> lock() {
            throw new CannotAcquireLockException("lock wait timeout");
        }

        @GetMapping("/timeout")
        public ResponseVO<Void> timeout() {
            throw new QueryTimeoutException("query timeout");
        }

        @GetMapping("/integrity")
        public ResponseVO<Void> integrity() {
            throw new DataIntegrityViolationException("integrity constraint");
        }

        @GetMapping("/runtime")
        public ResponseVO<Void> runtime() {
            throw new IllegalStateException("unexpected");
        }
    }
}
