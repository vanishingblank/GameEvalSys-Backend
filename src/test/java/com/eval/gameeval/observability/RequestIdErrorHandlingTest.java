package com.eval.gameeval.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.exception.GlobalExceptionHandler;
import com.eval.gameeval.interceptor.RequestIdFilter;
import com.eval.gameeval.models.VO.ResponseVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 错误路径 requestId 关联测试（G06-B #35）。
 * <p>独立 MockMvc（真实 {@link RequestIdFilter} + 真实 {@link GlobalExceptionHandler}）验证：
 * 未预期异常返回 HTTP 500 + {@code ResponseVO}（code=500、retryable=false）时，
 * 响应头 {@code X-Request-Id} 与异常日志中的 MDC requestId 一致，且响应体结构不变。</p>
 */
@DisplayName("错误响应与异常日志的 requestId 关联测试")
class RequestIdErrorHandlingTest {

    private static final String UUID_REGEX = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
    private static final String SAFE_REQUEST_ID = "error-probe-0001";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new RequestIdFilter())
                .build();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("500 异常响应：回写请求 ID、响应体保持 {code,message,data,retryable=false}、异常日志 MDC 带同一 requestId")
    void unexpectedErrorKeepsResponseContractAndCorrelatesExceptionLog() throws Exception {
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);
        try {
            MvcResult result = mockMvc.perform(get("/__observability/boom")
                            .header(RequestIdFilter.HEADER_NAME, SAFE_REQUEST_ID))
                    .andReturn();

            assertThat(result.getResponse().getStatus()).isEqualTo(500);
            assertThat(result.getResponse().getHeader(RequestIdFilter.HEADER_NAME)).isEqualTo(SAFE_REQUEST_ID);

            JsonNode body = objectMapper.readTree(
                    result.getResponse().getContentAsString(StandardCharsets.UTF_8));
            assertThat(body.path("code").asInt()).isEqualTo(500);
            assertThat(body.path("message").asText()).isNotBlank();
            assertThat(body.path("data").isNull()).isTrue();
            assertThat(body.path("retryable").asBoolean()).isFalse();
            // 不改动既有 ResponseVO 结构：不向错误体新增 requestId 字段，客户端通过响应头关联
            assertThat(body.has("requestId")).isFalse();

            List<ILoggingEvent> errorEvents = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.ERROR)
                    .filter(event -> GlobalExceptionHandler.class.getName().equals(event.getLoggerName()))
                    .toList();
            assertThat(errorEvents).isNotEmpty();
            assertThat(errorEvents).allSatisfy(event ->
                    assertThat(event.getMDCPropertyMap()).containsEntry(RequestIdFilter.MDC_KEY, SAFE_REQUEST_ID));
            assertThat(errorEvents.get(0).getFormattedMessage()).contains("未预期的运行时异常");

            // 请求结束后 MDC 已清理，避免线程复用串号
            assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
        } finally {
            rootLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("非法/缺失请求头触发 500 时：响应头与异常日志使用同一生成的 UUID")
    void generatedRequestIdIsUsedForErrorResponseAndExceptionLog() throws Exception {
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);
        try {
            MvcResult invalidHeader = mockMvc.perform(get("/__observability/boom")
                            .header(RequestIdFilter.HEADER_NAME, "bad id!"))
                    .andReturn();
            String generated = invalidHeader.getResponse().getHeader(RequestIdFilter.HEADER_NAME);
            assertThat(generated).matches(UUID_REGEX).isNotEqualTo("bad id!");

            MvcResult missingHeader = mockMvc.perform(get("/__observability/boom")).andReturn();
            String generatedAgain = missingHeader.getResponse().getHeader(RequestIdFilter.HEADER_NAME);
            assertThat(generatedAgain).matches(UUID_REGEX).isNotEqualTo(generated);

            List<ILoggingEvent> errorEvents = appender.list.stream()
                    .filter(event -> event.getLevel() == Level.ERROR)
                    .filter(event -> GlobalExceptionHandler.class.getName().equals(event.getLoggerName()))
                    .toList();
            assertThat(errorEvents).hasSize(2);
            assertThat(errorEvents.get(0).getMDCPropertyMap())
                    .containsEntry(RequestIdFilter.MDC_KEY, generated);
            assertThat(errorEvents.get(1).getMDCPropertyMap())
                    .containsEntry(RequestIdFilter.MDC_KEY, generatedAgain);
        } finally {
            rootLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("控制器处理期间可读取 MDC 中的 requestId，请求结束后 MDC 为空")
    void controllerSeesRequestIdInMdcDuringRequestAndMdcIsClearedAfter() throws Exception {
        MvcResult result = mockMvc.perform(get("/__observability/mdc")
                        .header(RequestIdFilter.HEADER_NAME, SAFE_REQUEST_ID))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(result.getResponse().getHeader(RequestIdFilter.HEADER_NAME)).isEqualTo(SAFE_REQUEST_ID);
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(body.path("code").asInt()).isEqualTo(200);
        assertThat(body.path("data").path("requestId").asText()).isEqualTo(SAFE_REQUEST_ID);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @RestController
    static class ProbeController {

        @GetMapping(value = "/__observability/boom", produces = MediaType.APPLICATION_JSON_VALUE)
        public ResponseVO<Void> boom() {
            throw new IllegalStateException("simulated failure for request id correlation");
        }

        @GetMapping(value = "/__observability/mdc", produces = MediaType.APPLICATION_JSON_VALUE)
        public ResponseVO<Map<String, String>> mdc() {
            return ResponseVO.success(Map.of(RequestIdFilter.MDC_KEY, String.valueOf(MDC.get(RequestIdFilter.MDC_KEY))));
        }
    }
}
