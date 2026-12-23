package com.eval.gameeval.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.eval.gameeval.aspect.LogAspect;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.interceptor.RequestIdFilter;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 请求 ID 端到端 Web 集成测试（G06-B #35）。
 * <p>使用 MockMvc + 真实隔离 MariaDB/Redis，验证：</p>
 * <ul>
 *   <li>成功/400/401/403/404 响应均回写或生成 {@code X-Request-Id}，既有响应体结构不变；</li>
 *   <li>业务日志（{@code @LogRecord}/LogAspect）通过 MDC 自动携带同一 requestId，请求后 MDC 清理；</li>
 *   <li>CORS 预检允许 {@code X-Request-Id} 请求头，实际响应通过 {@code Access-Control-Expose-Headers} 暴露；</li>
 *   <li>现有监控/Actuator 诊断能力：数据库与 Redis 状态可见、仅 super_admin 可访问、响应不泄露口令/连接串敏感部分。</li>
 * </ul>
 */
@DisplayName("请求 ID / CORS / 监控诊断 Web 集成测试")
class RequestIdWebIntegrationTest extends BaseAuthWebIntegrationTest {

    private static final String HEADER = RequestIdFilter.HEADER_NAME;
    private static final String MDC_KEY = RequestIdFilter.MDC_KEY;
    private static final String UUID_REGEX =
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
    private static final String SAFE_ID = "it-req-0001.abc_DEF";
    private static final String ALLOWED_ORIGIN = "http://localhost:5173";

    @Value("${spring.datasource.url}")
    private String datasourceUrl;

    @Value("${spring.datasource.username:}")
    private String datasourceUsername;

    @Value("${spring.datasource.password:}")
    private String datasourcePassword;

    @Value("${spring.data.redis.password:}")
    private String redisPassword;

    // ---------------------------------------------------------------- 请求 ID 契约

    @Test
    @DisplayName("成功与 400/401/403/404 响应均携带 X-Request-Id；非法/缺失被替换为 UUID；响应体结构不变")
    void requestIdHeaderContractAcrossSuccessAndErrorResponses() throws Exception {
        AuthSession normal = login(NORMAL);

        // 成功响应：合法 ID 原样回写
        MvcResult success = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token()))
                        .header(HEADER, SAFE_ID))
                .andReturn();
        assertHttpStatusAndBodyCode(success, 200, 200);
        assertThat(success.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);
        assertThat(readJson(success).has("requestId")).isFalse();

        // 缺失：生成 UUID
        MvcResult generated = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token())))
                .andReturn();
        assertHttpStatusAndBodyCode(generated, 200, 200);
        assertThat(generated.getResponse().getHeader(HEADER)).matches(UUID_REGEX);

        // 非法（过短）：不沿用，生成 UUID
        MvcResult invalid = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token()))
                        .header(HEADER, "short"))
                .andReturn();
        assertHttpStatusAndBodyCode(invalid, 200, 200);
        assertThat(invalid.getResponse().getHeader(HEADER)).matches(UUID_REGEX).isNotEqualTo("short");

        // 401 未认证
        MvcResult unauthorized = mockMvc.perform(get("/auth/me").header(HEADER, SAFE_ID)).andReturn();
        assertHttpStatusAndBodyCode(unauthorized, 401, 401);
        assertThat(unauthorized.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);
        assertThat(readJson(unauthorized).has("requestId")).isFalse();

        // 403 无权限（normal 访问 super_admin 监控接口）
        MvcResult forbidden = mockMvc.perform(get("/admin/monitor/health")
                        .header("Authorization", bearer(normal.token()))
                        .header(HEADER, SAFE_ID))
                .andReturn();
        assertHttpStatusAndBodyCode(forbidden, 403, 403);
        assertThat(forbidden.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);

        // 404 已认证未知路由
        MvcResult notFound = mockMvc.perform(get("/__observability_no_such_route__")
                        .header("Authorization", bearer(normal.token()))
                        .header(HEADER, SAFE_ID))
                .andReturn();
        assertThat(notFound.getResponse().getStatus()).isEqualTo(404);
        assertThat(readJson(notFound).path("code").asInt()).isEqualTo(404);
        assertThat(notFound.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);

        // 400 参数/请求体解析错误（允许匿名访问的登录接口）
        MvcResult badRequest = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json")
                        .header(HEADER, SAFE_ID))
                .andReturn();
        assertThat(badRequest.getResponse().getStatus()).isEqualTo(400);
        JsonNode badRequestBody = readJson(badRequest);
        assertThat(badRequestBody.path("code").asInt()).isEqualTo(400);
        assertThat(badRequestBody.has("requestId")).isFalse();
        assertThat(badRequest.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);
    }

    @Test
    @DisplayName("业务日志通过 MDC 自动携带 requestId（沿用与生成两种场景），且不泄露 Access Token")
    void businessLogsCarryRequestIdFromMdc() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);
        Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        rootLogger.addAppender(appender);
        try {
            // 1. 客户端提供合法 X-Request-Id：日志 MDC 与响应头一致
            MvcResult echoed = mockMvc.perform(get("/admin/monitor/overview")
                            .header("Authorization", bearer(superAdmin.token()))
                            .header(HEADER, SAFE_ID))
                    .andReturn();
            assertHttpStatusAndBodyCode(echoed, 200, 200);
            assertThat(echoed.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);

            List<ILoggingEvent> echoedEvents = logAspectEvents(appender, SAFE_ID);
            assertThat(echoedEvents).isNotEmpty();
            assertThat(echoedEvents).allSatisfy(event ->
                    assertThat(event.getMDCPropertyMap()).containsEntry(MDC_KEY, SAFE_ID));
            String echoedMessages = echoedEvents.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.joining("\n"));
            assertThat(echoedMessages).contains("查询服务监控总览信息");
            assertThat(echoedMessages).doesNotContain(superAdmin.token());

            // 2. 未提供 X-Request-Id：响应头生成的 UUID 同样进入日志 MDC，可按响应头检索
            appender.list.clear();
            MvcResult generated = mockMvc.perform(get("/admin/monitor/overview")
                            .header("Authorization", bearer(superAdmin.token())))
                    .andReturn();
            assertHttpStatusAndBodyCode(generated, 200, 200);
            String generatedId = generated.getResponse().getHeader(HEADER);
            assertThat(generatedId).matches(UUID_REGEX);

            List<ILoggingEvent> generatedEvents = logAspectEvents(appender, generatedId);
            assertThat(generatedEvents).isNotEmpty();
            assertThat(generatedEvents).allSatisfy(event ->
                    assertThat(event.getMDCPropertyMap()).containsEntry(MDC_KEY, generatedId));
        } finally {
            rootLogger.detachAppender(appender);
            appender.stop();
        }
        // 请求结束后 MDC 已清理，避免 Servlet 线程复用串号
        assertThat(MDC.get(MDC_KEY)).isNull();
    }

    // ---------------------------------------------------------------- CORS

    @Test
    @DisplayName("CORS：预检允许 X-Request-Id，实际响应暴露 X-Request-Id；来源/凭据策略不变")
    void corsAllowsRequestIdHeaderAndExposesItOnActualResponses() throws Exception {
        MvcResult preflight = mockMvc.perform(options("/auth/me")
                        .header("Origin", ALLOWED_ORIGIN)
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "authorization,content-type,x-request-id"))
                .andReturn();
        assertThat(preflight.getResponse().getStatus()).isEqualTo(200);
        assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo(ALLOWED_ORIGIN);
        assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Headers"))
                .containsIgnoringCase("authorization")
                .containsIgnoringCase("x-request-id");
        assertThat(preflight.getResponse().getHeader("Access-Control-Allow-Methods")).contains("GET");
        assertThat(preflight.getResponse().getHeader(HEADER)).matches(UUID_REGEX);

        AuthSession normal = login(NORMAL);
        MvcResult actual = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token()))
                        .header("Origin", ALLOWED_ORIGIN)
                        .header(HEADER, "cors-probe-0001"))
                .andReturn();
        assertHttpStatusAndBodyCode(actual, 200, 200);
        assertThat(actual.getResponse().getHeader("Access-Control-Allow-Origin")).isEqualTo(ALLOWED_ORIGIN);
        assertThat(actual.getResponse().getHeader("Access-Control-Allow-Credentials")).isEqualTo("true");
        assertThat(actual.getResponse().getHeader("Access-Control-Expose-Headers"))
                .containsIgnoringCase(HEADER);
        assertThat(actual.getResponse().getHeader(HEADER)).isEqualTo("cors-probe-0001");

        // 未列入白名单的来源仍被拒绝，响应不带 CORS 允许/暴露头，但请求 ID 关联头保留
        MvcResult disallowed = mockMvc.perform(get("/auth/me")
                        .header("Authorization", bearer(normal.token()))
                        .header("Origin", "http://evil.example")
                        .header(HEADER, "cors-probe-0002"))
                .andReturn();
        assertThat(disallowed.getResponse().getStatus()).isEqualTo(403);
        assertThat(disallowed.getResponse().getHeader("Access-Control-Allow-Origin")).isNull();
        assertThat(disallowed.getResponse().getHeader("Access-Control-Expose-Headers")).isNull();
        assertThat(disallowed.getResponse().getHeader(HEADER)).isEqualTo("cors-probe-0002");
    }

    // ---------------------------------------------------------------- 诊断能力

    @Test
    @DisplayName("super_admin 可读取数据库/Redis 健康状态与错误摘要字段，且响应不泄露口令/原始连接串")
    void monitorDiagnosticsExposeDatabaseAndRedisHealthWithoutSecrets() throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);

        // 1. /admin/monitor/health：数据库与 Redis 的 UP/DOWN 状态 + 汇总状态
        MvcResult health = mockMvc.perform(get("/admin/monitor/health")
                        .header("Authorization", bearer(superAdmin.token()))
                        .header(HEADER, SAFE_ID))
                .andReturn();
        assertHttpStatusAndBodyCode(health, 200, 200);
        assertThat(health.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);
        JsonNode healthData = readJson(health).path("data");
        assertThat(healthData.path("overallStatus").asText()).isEqualTo("UP");
        assertThat(healthData.path("datasourceStatus").asText()).isEqualTo("UP");
        assertThat(healthData.path("redisStatus").asText()).isEqualTo("UP");
        assertThat(healthData.path("message").asText()).isNotBlank();

        // 2. /admin/monitor/datasource：连接状态、错误摘要字段（message）与脱敏摘要
        MvcResult datasource = mockMvc.perform(get("/admin/monitor/datasource")
                        .header("Authorization", bearer(superAdmin.token())))
                .andReturn();
        assertHttpStatusAndBodyCode(datasource, 200, 200);
        String datasourceRaw = datasource.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode datasourceData = readJson(datasource).path("data");
        assertThat(datasourceData.path("status").asText()).isEqualTo("UP");
        assertThat(datasourceData.path("message").asText()).isNotBlank();
        assertThat(datasourceData.path("jdbcUrlMasked").asText())
                .startsWith("jdbc:mariadb://")
                .doesNotContain("?")
                .doesNotContain("useUnicode")
                .doesNotContain("allowPublicKeyRetrieval");
        if (datasourceUsername.length() > 2) {
            assertThat(datasourceData.path("usernameMasked").asText())
                    .contains("***")
                    .isNotEqualTo(datasourceUsername);
        }
        assertNoSecrets(datasourceRaw);

        // 3. /admin/monitor/redis：Ping 与状态/错误摘要字段
        MvcResult redis = mockMvc.perform(get("/admin/monitor/redis")
                        .header("Authorization", bearer(superAdmin.token())))
                .andReturn();
        assertHttpStatusAndBodyCode(redis, 200, 200);
        String redisRaw = redis.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode redisData = readJson(redis).path("data");
        assertThat(redisData.path("status").asText()).isEqualTo("UP");
        assertThat(redisData.path("message").asText()).isNotBlank();
        assertThat(redisData.path("ping").asText()).isNotBlank();
        assertNoSecrets(redisRaw);

        // 4. /admin/monitor/config：仅脱敏摘要，不含口令字段
        MvcResult config = mockMvc.perform(get("/admin/monitor/config")
                        .header("Authorization", bearer(superAdmin.token())))
                .andReturn();
        assertHttpStatusAndBodyCode(config, 200, 200);
        String configRaw = config.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertNoSecrets(configRaw);
        assertThat(configRaw).doesNotContain(datasourceUrl);

        // 5. /actuator/health：原生 {"status":"UP"}，不展开组件明细，仍带请求 ID 响应头
        MvcResult actuator = mockMvc.perform(get("/actuator/health")
                        .header("Authorization", bearer(superAdmin.token()))
                        .header(HEADER, SAFE_ID))
                .andReturn();
        assertThat(actuator.getResponse().getStatus()).isEqualTo(200);
        assertThat(actuator.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);
        String actuatorRaw = actuator.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(actuatorRaw).contains("UP");
        assertThat(actuatorRaw)
                .doesNotContain("datasource")
                .doesNotContain("redis")
                .doesNotContain("jdbc")
                .doesNotContain("password");
    }

    @Test
    @DisplayName("监控与 Actuator 仅 super_admin 可访问：admin/scorer/normal 返回 403、未认证 401，且不泄露诊断明细")
    void monitorAndActuatorDiagnosticsRejectNonSuperAdminAndUnauthenticated() throws Exception {
        AuthSession admin = login(ADMIN);
        AuthSession scorer = login(SCORER);
        AuthSession normal = login(NORMAL);

        for (AuthSession session : List.of(admin, scorer, normal)) {
            for (String path : List.of("/admin/monitor/health", "/admin/monitor/datasource",
                    "/admin/monitor/redis", "/actuator/health")) {
                MvcResult denied = mockMvc.perform(get(path)
                                .header("Authorization", bearer(session.token()))
                                .header(HEADER, SAFE_ID))
                        .andReturn();
                assertHttpStatusAndBodyCode(denied, 403, 403);
                assertThat(denied.getResponse().getHeader(HEADER)).as("request id header on 403 %s", path)
                        .isEqualTo(SAFE_ID);
                assertThat(denied.getResponse().getContentAsString(StandardCharsets.UTF_8))
                        .as("403 body must not leak diagnostics for %s", path)
                        .doesNotContain("datasourceStatus")
                        .doesNotContain("redisStatus")
                        .doesNotContain("jdbc")
                        .doesNotContain("PONG")
                        .doesNotContain("UP");
            }
        }

        // 未认证访问受保护诊断端点：401，同样带请求 ID 响应头
        for (String path : List.of("/admin/monitor/health", "/actuator/health")) {
            MvcResult unauthorized = mockMvc.perform(get(path).header(HEADER, SAFE_ID)).andReturn();
            assertHttpStatusAndBodyCode(unauthorized, 401, 401);
            assertThat(unauthorized.getResponse().getHeader(HEADER)).isEqualTo(SAFE_ID);
            assertThat(unauthorized.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .doesNotContain("datasourceStatus")
                    .doesNotContain("redisStatus")
                    .doesNotContain("jdbc");
        }
    }

    // ---------------------------------------------------------------- helpers

    private List<ILoggingEvent> logAspectEvents(ListAppender<ILoggingEvent> appender, String requestId) {
        return appender.list.stream()
                .filter(event -> LogAspect.class.getName().equals(event.getLoggerName()))
                .filter(event -> requestId.equals(event.getMDCPropertyMap().get(MDC_KEY)))
                .toList();
    }

    private void assertNoSecrets(String rawBody) {
        assertThat(rawBody.toLowerCase()).doesNotContain("password");
        if (!datasourcePassword.isBlank()) {
            assertThat(rawBody).doesNotContain(datasourcePassword);
        }
        if (!redisPassword.isBlank()) {
            assertThat(rawBody).doesNotContain(redisPassword);
        }
        assertThat(rawBody).doesNotContain(datasourceUrl);
    }
}
