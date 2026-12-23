package com.eval.gameeval.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.encoder.Encoder;
import com.eval.gameeval.interceptor.RequestIdFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * logback 日志模式测试（G06-B #35）。
 * <p>验证：控制台 pattern 携带 {@code %X{requestId:-}}，既有格式、根级别与 WARN+ 内存 appender 保持一致；
 * 且该 pattern 在 Logback 中可正确渲染 MDC 中的 requestId（缺失时为空标记而非 "null"）。</p>
 * <p>需在 Spring Boot 上下文内运行，以加载 {@code logback-spring.xml}（纯 Logback 单元测试只会加载默认配置）。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Logback requestId 日志模式测试")
class LogbackRequestIdPatternTest {

    private static final String EXPECTED_PATTERN_PREFIX =
            "%d{yyyy-MM-dd HH:mm:ss} [%thread] %-5level %logger{50}";
    private static final String EXPECTED_REQUEST_ID_SEGMENT = "[%X{requestId:-}]";

    @Test
    @DisplayName("CONSOLE appender 的 pattern 含 %X{requestId:-}，同时保留既有时间/线程/级别/logger 格式")
    void consolePatternContainsRequestIdAndKeepsExistingLayout() {
        String pattern = resolveConsolePattern();

        assertThat(pattern)
                .startsWith(EXPECTED_PATTERN_PREFIX)
                .contains(EXPECTED_REQUEST_ID_SEGMENT)
                .endsWith(" - %msg%n");
    }

    @Test
    @DisplayName("既有日志配置未被破坏：根级别 INFO、WARN+ 内存 appender 仍挂载")
    void existingLoggingConfigurationIsPreserved() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

        assertThat(root.getLevel()).isEqualTo(Level.INFO);
        assertThat(root.getAppender("RECENT_WARN_ERROR")).isNotNull();
        assertThat(root.getAppender("CONSOLE")).isNotNull();
    }

    @Test
    @DisplayName("pattern 渲染：有 requestId 时输出在固定位置；无 requestId 时输出空标记而非 null")
    void mappedDiagnosticContextRendersRequestIdAndEmptyMarker() {
        String pattern = resolveConsolePattern();
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger logger = context.getLogger("observability.logback.probe");

        PatternLayout layout = new PatternLayout();
        layout.setContext(context);
        layout.setPattern(pattern);
        layout.start();
        try {
            LoggingEvent withRequestId = new LoggingEvent(
                    LogbackRequestIdPatternTest.class.getName(), logger, Level.INFO, "probe-with-id", null, null);
            withRequestId.setMDCPropertyMap(Map.of(RequestIdFilter.MDC_KEY, "client-probe-0001"));
            String renderedWithId = layout.doLayout(withRequestId);
            assertThat(renderedWithId)
                    .contains("INFO")
                    .contains("[client-probe-0001] - probe-with-id");

            LoggingEvent withoutRequestId = new LoggingEvent(
                    LogbackRequestIdPatternTest.class.getName(), logger, Level.INFO, "probe-without-id", null, null);
            String renderedWithoutId = layout.doLayout(withoutRequestId);
            assertThat(renderedWithoutId)
                    .contains("[] - probe-without-id")
                    .doesNotContain("null");
        } finally {
            layout.stop();
        }
    }

    @SuppressWarnings("unchecked")
    private String resolveConsolePattern() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        Appender<ILoggingEvent> appender = root.getAppender("CONSOLE");
        assertThat(appender).isInstanceOf(ConsoleAppender.class);
        Encoder<ILoggingEvent> encoder = ((ConsoleAppender<ILoggingEvent>) appender).getEncoder();
        assertThat(encoder).isInstanceOf(PatternLayoutEncoder.class);
        return ((PatternLayoutEncoder) encoder).getPattern();
    }
}
