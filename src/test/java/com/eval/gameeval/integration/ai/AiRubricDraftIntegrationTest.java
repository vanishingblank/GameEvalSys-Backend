package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import com.eval.gameeval.logging.RecentWarnErrorLogStore;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(OutputCaptureExtension.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class AiRubricDraftIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final String DRAFTS = "/ai/scoring-standards/drafts";
    private static final String PROVIDER_PATH = "/v1/chat/completions";
    private static final String BRIEF = "根据合成作品的交互体验和基础功能完成度拟定课堂游戏评审标准";
    private static final String VALID_DRAFT = """
            {"name":" 课堂游戏评审 ","categories":[{"name":"功能质量","description":"","indicators":[
              {"name":"完成度","description":"关键交互流程","minScore":0,"maxScore":80,"rubricLevels":[
                {"label":"基础","minScore":0,"maxScore":39,"description":"实现核心流程"},
                {"label":"充分","minScore":40,"maxScore":80,"description":"完整且稳定"}
              ]}
            ]}]}
            """;
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<String> MODEL_OUTPUT = new AtomicReference<>(VALID_DRAFT);
    private static final AtomicReference<Connection> BUDGET_LOCK = new AtomicReference<>();
    private static final HttpServer PROVIDER = startProvider();

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private AiProperties settings;

    @Resource
    private DataSource dataSource;

    @DynamicPropertySource
    static void enableDrafts(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION innodb_lock_wait_timeout=1");
        registry.add("app.ai.enabled", () -> true);
        registry.add("app.ai.rubric-enabled", () -> true);
        registry.add("app.ai.endpoint", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort() + PROVIDER_PATH);
        registry.add("app.ai.api-key", () -> "synthetic-draft-test-key");
        registry.add("app.ai.model", () -> "test");
        registry.add("app.ai.daily-tokens", () -> 1_000_000);
        registry.add("app.ai.requests-per-minute", () -> 100);
    }

    @BeforeEach
    void resetProvider() {
        CALLS.set(0);
        MODEL_OUTPUT.set(VALID_DRAFT);
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop(0);
    }

    @Test
    void administratorReceivesValidatedDraftWithoutWritingStandardsAndReplayDoesNotCallProvider(CapturedOutput output) throws Exception {
        List<Integer> before = standardRowCounts();
        String token = login(ADMIN).token();
        String key = "synthetic-replay-" + UUID.randomUUID();
        Map<String, Object> request = Map.of("brief", BRIEF, "totalScore", 80);

        send(DRAFTS, token, key, request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.generationId").isString())
                .andExpect(jsonPath("$.data.draft.id").doesNotExist())
                .andExpect(jsonPath("$.data.draft.name").value("课堂游戏评审"))
                .andExpect(jsonPath("$.data.draft.categories[0].indicators[0].rubricLevels[1].minScore").value(40))
                .andExpect(jsonPath("$.data.validation.totalMaxScore").value(80))
                .andExpect(jsonPath("$.data.validation.indicatorCount").value(1))
                .andExpect(jsonPath("$.data.validation.rubricLevelsValid").value(true))
                .andExpect(jsonPath("$.data.validation.warnings").isEmpty());

        send(DRAFTS, token, key, Map.of("brief", "  " + BRIEF + "  ", "totalScore", 80, "includeRubricLevels", true))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.retryable").value(false));

        send(DRAFTS, token, key, Map.of("brief", BRIEF, "totalScore", 81))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.message").value("请求标识已用于其他内容，请重新发起"));

        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(standardRowCounts()).isEqualTo(before);
        assertThat(output.getAll().contains(key)).as("raw key in log").isFalse();
        assertThat(RecentWarnErrorLogStore.snapshot(5)).noneMatch(entry -> entry.content().contains(key));
        try (var c = dataSource.getConnection();
             var q = c.prepareStatement("SELECT COUNT(*) FROM ai_generation_run WHERE idempotency_key=?")) {
            q.setString(1, key);
            try (var rs = q.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isZero();
            }
        }
    }

    @Test
    void administratorEditsDraftBeforeExplicitSaveAndReadsBackTheEditedLevels(CapturedOutput output) throws Exception {
        String token = login(ADMIN).token();
        var generated = send(DRAFTS, token, UUID.randomUUID().toString(), Map.of("brief", BRIEF, "totalScore", 80))
                .andExpect(status().isOk()).andReturn();
        var form = readJson(generated).at("/data/draft");
        ObjectNode item = (ObjectNode) form.at("/categories/0/indicators/0");
        item.put("maxScore", 78);
        ((ObjectNode) item.at("/rubricLevels/1")).put("maxScore", 78);

        var saved = performPostJson("/scoring-standards", token, form);
        assertHttpStatusAndBodyCode(saved, 200, 200);
        var id = readJson(saved).at("/data/id");
        assertThat(id.isTextual()).isTrue();
        var result = performGet("/scoring-standards/" + id.asText(), token);
        assertHttpStatusAndBodyCode(result, 200, 200);
        var detail = readJson(result).path("data");
        assertThat(detail.path("id")).isEqualTo(id);
        var indicator = detail.at("/categories/0/indicators/0");
        assertThat(indicator.path("id").isTextual()).isTrue();
        assertThat(indicator.path("maxScore").asInt()).isEqualTo(78);
        assertThat(indicator.path("rubricLevels")).isEqualTo(item.path("rubricLevels"));
        assertThat(detail.at("/indicators/0/rubricLevels")).isEqualTo(item.path("rubricLevels"));
        var edited = performPutJson("/scoring-standards/" + id.asText(), token,
                Map.of("categories", detail.path("categories")));
        assertHttpStatusAndBodyCode(edited, 200, 200);
        assertThat(CALLS.get()).isEqualTo(1);
        for (String marker : List.of(BRIEF, "完整且稳定", "课堂游戏评审", "关键交互流程")) {
            assertThat(output.getAll().contains(marker)).as("private content in application or SQL log").isFalse();
            assertThat(RecentWarnErrorLogStore.snapshot(5)).noneMatch(entry -> entry.content().contains(marker));
        }
    }

    @Test
    void settlementLockTimeoutRetainsReservationAndDoesNotAdvertiseRetry() throws Exception {
        String token = login(ADMIN).token();
        String key = UUID.randomUUID().toString();
        Map<String, Object> params = Map.of("brief", BRIEF, "totalScore", 80);
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            BUDGET_LOCK.set(blocker);
            try {
                send(DRAFTS, token, key, params)
                        .andExpect(status().isServiceUnavailable())
                        .andExpect(jsonPath("$.data.errorCode").value("AI_UNAVAILABLE"))
                        .andExpect(jsonPath("$.retryable").doesNotExist());
                try (var query = blocker.createStatement();
                     var result = query.executeQuery("""
                        SELECT r.status,c.status,b.amount,c.reserved_tokens
                        FROM ai_generation_run r JOIN ai_generation_call c ON c.run_id=r.id
                        JOIN ai_budget_bucket b ON b.period_start=c.budget_day AND b.period_type='DAY'
                        WHERE r.feature='RUBRIC' ORDER BY r.id DESC LIMIT 1 FOR UPDATE
                        """)) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getString(1)).isEqualTo("FAILED");
                    assertThat(result.getString(2)).isEqualTo("UNKNOWN");
                    assertThat(result.getLong(3)).isGreaterThanOrEqualTo(result.getLong(4));
                }
            } finally {
                BUDGET_LOCK.set(null);
                blocker.rollback();
            }
        }
        send(DRAFTS, token, key, params).andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.retryable").value(false));
        assertThat(CALLS.get()).isEqualTo(1);
    }

    @Test
    void superAdministratorCanReviseCompleteDraft() throws Exception {
        List<Integer> before = standardRowCounts();
        MODEL_OUTPUT.set(VALID_DRAFT.replace("关键交互流程", "关键交互流程及反馈表现"));
        send(DRAFTS + "/revise", login(SUPER_ADMIN).token(), UUID.randomUUID().toString(),
                Map.of("draft", objectMapper.readTree(VALID_DRAFT), "instruction", "补充反馈要求", "totalScore", 80))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.generationId").isString())
                .andExpect(jsonPath("$.data.draft.categories[0].indicators[0].description").value("关键交互流程及反馈表现"))
                .andExpect(jsonPath("$.data.validation.totalMaxScore").value(80));

        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(standardRowCounts()).isEqualTo(before);
    }

    @Test
    void anonymousScorerAndNormalUserCannotCallEitherEndpointWhenEnabled() throws Exception {
        Map<String, Object> initial = Map.of("brief", BRIEF, "totalScore", 80);
        Map<String, Object> revision = Map.of("draft", objectMapper.readTree(VALID_DRAFT),
                "instruction", "补充反馈要求", "totalScore", 80);
        send(DRAFTS, null, UUID.randomUUID().toString(), initial).andExpect(status().isUnauthorized());
        send(DRAFTS + "/revise", null, UUID.randomUUID().toString(), revision).andExpect(status().isUnauthorized());
        for (String account : List.of(SCORER, NORMAL)) {
            String token = login(account).token();
            send(DRAFTS, token, UUID.randomUUID().toString(), initial).andExpect(status().isForbidden());
            send(DRAFTS + "/revise", token, UUID.randomUUID().toString(), revision).andExpect(status().isForbidden());
        }
        assertThat(CALLS.get()).isZero();
    }

    @Test
    void invalidClientInputIsRejectedBeforeCallingProvider() throws Exception {
        String token = login(ADMIN).token();
        send(DRAFTS, token, UUID.randomUUID().toString(), Map.of("brief", "太短", "totalScore", 80))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("VALIDATION_ERROR"));

        send(DRAFTS + "/revise", token, UUID.randomUUID().toString(),
                Map.of("draft", Map.of("name", "无分类", "categories", List.of()),
                        "instruction", "增加交互要求", "totalScore", 80))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("VALIDATION_ERROR"));

        assertThat(CALLS.get()).isZero();
    }

    @Test
    void capabilitiesRequireRoleAndBudgetAndOverQuotaNeverCallsProvider() throws Exception {
        String admin = login(ADMIN).token();
        mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(admin)))
                .andExpect(jsonPath("$.data.rubricDraft").value(true));
        mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(login(NORMAL).token())))
                .andExpect(jsonPath("$.data.rubricDraft").value(false));
        long budget = settings.getDailyTokens();
        try {
            settings.setDailyTokens(0);
            mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(admin)))
                    .andExpect(jsonPath("$.data.rubricDraft").value(false));
            send(DRAFTS, admin, UUID.randomUUID().toString(), Map.of("brief", BRIEF))
                    .andExpect(status().isServiceUnavailable()).andExpect(header().exists("X-Request-Id"));
            settings.setDailyTokens(1);
            send(DRAFTS, admin, UUID.randomUUID().toString(), Map.of("brief", BRIEF))
                    .andExpect(status().isTooManyRequests()).andExpect(header().exists("X-Request-Id"))
                    .andExpect(jsonPath("$.data.errorCode").value("AI_QUOTA_EXCEEDED"));
            assertThat(CALLS.get()).isZero();
        } finally {
            settings.setDailyTokens(budget);
        }
    }

    @Test
    void malformedIdempotencyKeyIsABadRequestBeforeCallingProvider() throws Exception {
        send(DRAFTS, login(ADMIN).token(), "draft/key", Map.of("brief", BRIEF, "totalScore", 80))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.data.errors[0].field").value("Idempotency-Key"));

        assertThat(CALLS.get()).isZero();
    }

    @Test
    void requestBodyLargerThanOneMebibyteIsRejectedBeforeCallingProvider() throws Exception {
        String body = " ".repeat(1024 * 1024) + objectMapper.writeValueAsString(Map.of("brief", BRIEF));
        mockMvc.perform(post(DRAFTS)
                        .header("Authorization", bearer(login(ADMIN).token()))
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.data.errors[0].field").value("body"));

        assertThat(CALLS.get()).isZero();
    }

    @Test
    void resultWithWrongTotalReceivesOneRepairBeforeReturningUnprocessable() throws Exception {
        List<Integer> before = standardRowCounts();
        MODEL_OUTPUT.set(VALID_DRAFT.replace("80", "100"));
        send(DRAFTS, login(ADMIN).token(), UUID.randomUUID().toString(), Map.of("brief", BRIEF, "totalScore", 80))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value(422))
                .andExpect(jsonPath("$.data.errorCode").value("AI_OUTPUT_INVALID"));

        assertThat(CALLS.get()).isEqualTo(2);
        assertThat(standardRowCounts()).isEqualTo(before);
    }

    private ResultActions send(String path, String token, String key, Map<String, Object> request) throws Exception {
        var httpRequest = post(path)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request));
        if (token != null) {
            httpRequest.header("Authorization", bearer(token));
        }
        return mockMvc.perform(httpRequest);
    }

    private List<Integer> standardRowCounts() {
        return List.of(jdbc.queryForObject("SELECT COUNT(*) FROM scoring_standard", Integer.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM scoring_indicator_category", Integer.class),
                jdbc.queryForObject("SELECT COUNT(*) FROM scoring_indicator", Integer.class));
    }

    private static HttpServer startProvider() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ObjectMapper mapper = new ObjectMapper();
            server.createContext(PROVIDER_PATH, exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    if (!"POST".equals(exchange.getRequestMethod())) {
                        exchange.sendResponseHeaders(405, -1);
                        return;
                    }
                    CALLS.incrementAndGet();
                    Connection blocker = BUDGET_LOCK.get();
                    if (blocker != null) {
                        // Hold the real database lock only after reservation and before settlement.
                        try (var sql = blocker.createStatement()) {
                            sql.executeQuery("SELECT amount FROM ai_budget_bucket WHERE period_type='DAY' FOR UPDATE").close();
                        } catch (SQLException ex) {
                            throw new IOException(ex);
                        }
                    }
                    byte[] response = mapper.writeValueAsBytes(Map.of(
                            "choices", List.of(Map.of("message", Map.of("content", MODEL_OUTPUT.get()), "finish_reason", "stop")),
                            "usage", Map.of("prompt_tokens", 40, "completion_tokens", 80, "total_tokens", 120)));
                    exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("Could not start draft provider stub", ex);
        }
    }
}
