package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.interceptor.TokenAuthenticationFilter;
import com.eval.gameeval.service.impl.AiRubricDraftService;
import com.eval.gameeval.logging.RecentWarnErrorLogStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// The generation worker rechecks committed permissions on its own connection.
@Sql(scripts = "classpath:db/test-fixtures.sql", config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
@Import(LoopbackDeepSeek.class)
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class AiRubricDraftIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final String DRAFTS = "/ai/scoring-standards/drafts";
    private static final String PROVIDER_PATH = "/chat/completions";
    private static final String BRIEF = "根据合成作品的交互体验和基础功能完成度拟定课堂游戏评审标准";
    private static final String VALID_DRAFT = """
            {"name":" 课堂游戏评审 ","categories":[{"name":"功能质量","description":"","indicators":[
              {"name":"完成度","description":"关键交互流程","minScore":0,"maxScore":80,"rubricLevels":[
                {"label":"基础","minScore":0,"maxScore":39,"description":"实现核心流程"},
                {"label":"充分","minScore":40,"maxScore":80,"description":"完整且稳定"}
              ]}
            ]}]}
            """;
    private static final List<Integer> CAPS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicReference<String> MODEL_OUTPUT = new AtomicReference<>(VALID_DRAFT);
    private static final AtomicReference<Runnable> OCCUPY_POOL = new AtomicReference<>();
    private static final AtomicReference<String> ENVELOPE = new AtomicReference<>();
    private static final AtomicReference<JdbcTemplate> REVOKE_ADMIN = new AtomicReference<>();
    private static final AtomicReference<Connection> BUDGET_LOCK = new AtomicReference<>();
    private static final ExecutorService PROVIDER_THREADS = Executors.newFixedThreadPool(21);
    private static final AtomicReference<Runnable> PAUSE_RESPONSES = new AtomicReference<>();
    private static final HttpServer PROVIDER = startProvider();

    @Resource
    private JdbcTemplate jdbc;

    @Resource
    private AiProperties settings;

    @Resource
    private DataSource dataSource;

    @Resource
    private TokenAuthenticationFilter auth;

    @Resource
    private AiRubricDraftService drafts;

    @DynamicPropertySource
    static void enableDrafts(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION innodb_lock_wait_timeout=3");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 5);
        registry.add("app.ai.enabled", () -> true);
        registry.add("app.ai.provider", () -> "deepseek");
        registry.add("app.ai.timeout-seconds", () -> 25);
        registry.add("app.ai.max-output-tokens", () -> 4096);
        registry.add("app.ai.rubric-enabled", () -> true);
        registry.add("app.ai.endpoint", () -> "http://127.0.0.1:" + PROVIDER.getAddress().getPort() + PROVIDER_PATH);
        registry.add("app.ai.api-key", () -> "synthetic-draft-test-key");
        registry.add("app.ai.model", () -> "deepseek-flash");
        registry.add("app.ai.daily-tokens", () -> 1_000_000);
        registry.add("app.ai.requests-per-minute", () -> 100);
    }

    @BeforeEach
    void resetProvider() {
        CALLS.set(0);
        CAPS.clear();
        MODEL_OUTPUT.set(VALID_DRAFT);
        ENVELOPE.set(null);
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop(0);
        PROVIDER_THREADS.shutdownNow();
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
        // The worker commits outside this test's repeatable-read snapshot.
        try (var c = dataSource.getConnection();
             var audit = c.prepareStatement("""
                     SELECT COUNT(*) FROM ai_generation_run WHERE idempotency_key=SHA2(?,256)
                       AND provider='deepseek' AND model='deepseek-flash' AND prompt_version='rubric-v2'
                       AND schema_version='rubric_draft_v1'
                     """);
             var q = c.prepareStatement("SELECT COUNT(*) FROM ai_generation_run WHERE idempotency_key=?")) {
            audit.setString(1, key);
            try (var rs = audit.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isOne();
            }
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
    void asyncDraftAcceptsLongInputAndRestrictsResultToRequestingTeacher() throws Exception {
        var teacher = login(ADMIN).token();
        var other = login(SUPER_ADMIN).token();
        var before = standardRowCounts();
        mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(teacher)))
                .andExpect(jsonPath("$.data.rubricAsync").value(true))
                .andExpect(jsonPath("$.data.rubricBriefMaxChars").value(8000));
        send(DRAFTS + "/async", teacher, UUID.randomUUID().toString(), Map.of("brief", "字".repeat(8001)))
                .andExpect(status().isBadRequest());
        assertThat(CALLS.get()).isZero();
        var task = send(DRAFTS + "/async", teacher, UUID.randomUUID().toString(),
                Map.of("brief", "字".repeat(8000), "totalScore", 80))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PENDING")).andReturn();
        String path = DRAFTS + "/tasks/" + readJson(task).at("/data/taskId").asText();
        mockMvc.perform(get(path).header("Authorization", bearer(other))).andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(get(path).header("Authorization", bearer(login(NORMAL).token()))).andExpect(status().isForbidden());
        org.awaitility.Awaitility.await().atMost(8, TimeUnit.SECONDS).untilAsserted(() ->
                mockMvc.perform(get(path).header("Authorization", bearer(teacher)))
                        .andExpect(jsonPath("$.data.status").value("READY"))
                        .andExpect(jsonPath("$.data.result.validation.totalMaxScore").value(80))
                        .andExpect(jsonPath("$.data.result.generationId").isString()));
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(standardRowCounts()).isEqualTo(before);
    }

    @Test
    void pollingFailedRevisionPreservesTheTruncationErrorWithoutRedispatch() throws Exception {
        ENVELOPE.set("""
                {"choices":[{"finish_reason":"length","message":{"content":"partial"}}],
                 "usage":{"prompt_tokens":40,"completion_tokens":4096,"total_tokens":4136}}
                """);
        String token = login(ADMIN).token();
        String key = UUID.randomUUID().toString();
        var task = send(DRAFTS + "/revise/async", token, key,
                Map.of("draft", objectMapper.readTree(VALID_DRAFT), "instruction", "补充反馈要求", "totalScore", 80))
                .andExpect(jsonPath("$.data.status").value("PENDING")).andReturn();
        String path = DRAFTS + "/tasks/" + readJson(task).at("/data/taskId").asText();
        org.awaitility.Awaitility.await().atMost(8, TimeUnit.SECONDS).untilAsserted(() ->
                mockMvc.perform(get(path).header("Authorization", bearer(token)))
                        .andExpect(status().isUnprocessableEntity())
                        .andExpect(jsonPath("$.data.errorCode").value("AI_OUTPUT_TRUNCATED")));
        mockMvc.perform(get(path).header("Authorization", bearer(token)))
                .andExpect(status().isUnprocessableEntity());
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(attempts(key)).containsExactly("SETTLED");
    }

    @Test
    void explicitRefusalNeverExpandsEvenWithLengthAndValidUsage() throws Exception {
        int previous = settings.getMaxOutputTokens();
        try {
            settings.setMaxOutputTokens(8192);
            ENVELOPE.set("""
                    {"choices":[{"finish_reason":"length","message":{"refusal":"rejected"}}],
                    "usage":{"prompt_tokens":40,"completion_tokens":4096,"total_tokens":4136}}
                    """);
            String key = UUID.randomUUID().toString();
            send(DRAFTS, login(ADMIN).token(), key, Map.of("brief", BRIEF, "totalScore", 80))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.data.errorCode").value("AI_UNAVAILABLE"));
            assertThat(CAPS).containsExactly(4096);
            assertThat(attempts(key)).containsExactly("SETTLED");
        } finally {
            settings.setMaxOutputTokens(previous);
        }
    }

    @Test
    void expandsOnlyOnceForMeteredTruncationWithinConfiguredMaximum() throws Exception {
        int previous = settings.getMaxOutputTokens();
        try {
            settings.setMaxOutputTokens(8192);
            ENVELOPE.set("""
                    {"choices":[{"finish_reason":"length","message":{"content":"partial"}}],
                    "usage":{"prompt_tokens":40,"completion_tokens":4096,"total_tokens":4136}}
                    """);
            PAUSE_RESPONSES.set(() -> { if (CALLS.get() == 2) ENVELOPE.set(null); });
            String key = UUID.randomUUID().toString();
            send(DRAFTS, login(ADMIN).token(), key, Map.of("brief", BRIEF, "totalScore", 80))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.validation.totalMaxScore").value(80));
            assertThat(CAPS).containsExactly(4096, 8192);
            assertThat(attempts(key)).containsExactly("SETTLED", "SETTLED");
        } finally {
            PAUSE_RESPONSES.set(null);
            settings.setMaxOutputTokens(previous);
        }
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

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":{\"code\":\"timeout\"}}",
            "{\"choices\":[]}",
            "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}],"
                    + "\"usage\":{\"prompt_tokens\":9,\"completion_tokens\":0}}"
    })
    void upstreamFailureNeverTriggersARepair(String envelope) throws Exception {
        ENVELOPE.set(envelope);
        String token = login(ADMIN).token();
        String key = UUID.randomUUID().toString();
        var params = Map.<String, Object>of("brief", BRIEF, "totalScore", 80);
        var response = send(DRAFTS, token, key, params);
        assertThat(CALLS.get()).isEqualTo(1);
        response.andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.data.errorCode").value("AI_UNAVAILABLE"));
        assertThat(attempts(key)).containsExactly("UNKNOWN");
        send(DRAFTS, token, key, params).andExpect(jsonPath("$.code").value(409));
        assertThat(CALLS.get()).isEqualTo(1);
    }

    @Test
    void truncatedOutputStillSettlesTrustworthyUsage() throws Exception {
        ENVELOPE.set("""
                {"choices":[{"finish_reason":"length","message":{"content":"partial"}}],
                 "usage":{"prompt_tokens":40,"completion_tokens":4096,"total_tokens":4136}}
                """);
        String key = UUID.randomUUID().toString();
        long before = totalDebits();
        send(DRAFTS, login(ADMIN).token(), key, Map.of("brief", BRIEF, "totalScore", 80))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.data.errorCode").value("AI_OUTPUT_TRUNCATED"));
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(attempts(key)).containsExactly("SETTLED");
        assertThat(totalDebits()).isEqualTo(before + 4136 + 1);
        try (var connection = dataSource.getConnection(); var sql = connection.prepareStatement("""
                SELECT status, error_code, output_tokens FROM ai_generation_run
                WHERE feature='RUBRIC' AND idempotency_key=SHA2(?,256)
                """)) {
            sql.setString(1, key);
            try (var rows = sql.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString("status")).isEqualTo("FAILED");
                assertThat(rows.getString("error_code")).isEqualTo("AI_OUTPUT_TRUNCATED");
                assertThat(rows.getLong("output_tokens")).isEqualTo(4096);
                assertThat(rows.next()).isFalse();
            }
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void saturatedInstanceRejectsWithoutQueueingOrChargingThenRecovers() throws Exception {
        String token = login(ADMIN).token();
        String rejectedKey = UUID.randomUUID().toString();
        var params = Map.<String, Object>of("brief", BRIEF, "totalScore", 80);
        var arrived = new CountDownLatch(20);
        var release = new CountDownLatch(1);
        PAUSE_RESPONSES.set(() -> {
            arrived.countDown();
            try {
                if (!release.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("response gate timed out");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        });
        var clients = Executors.newFixedThreadPool(21);
        var active = new ArrayList<Future<ResultActions>>();
        try {
            long before = totalDebits();
            for (int i = 0; i < 20; i++) {
                active.add(clients.submit(() -> send(DRAFTS, token, UUID.randomUUID().toString(), params)));
            }
            assertThat(arrived.await(14, TimeUnit.SECONDS)).as("twenty requests reached the provider").isTrue();
            long reserved = totalDebits();
            clients.submit(() -> send(DRAFTS, token, rejectedKey, params)).get(3, TimeUnit.SECONDS)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.data.errorCode").value("AI_UNAVAILABLE"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_generation_run WHERE idempotency_key=SHA2(?,256)",
                    Long.class, rejectedKey)).isZero();
            assertThat(totalDebits()).isEqualTo(reserved);
            assertThat(CALLS.get()).isEqualTo(20);
            release.countDown();
            for (var request : active) {
                request.get(8, TimeUnit.SECONDS).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
            }
            assertThat(CALLS.get()).isEqualTo(20);
            assertThat(totalDebits()).isEqualTo(before + 20 * (120 + 1));
            send(DRAFTS, token, UUID.randomUUID().toString(), params)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
            assertThat(CALLS.get()).isEqualTo(21);
        } finally {
            PAUSE_RESPONSES.set(null);
            release.countDown();
            clients.shutdownNow();
            assertThat(clients.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void firstRoleLookupAfterAuthenticationIsInsideTheGenerationDeadline() throws Exception {
        var request = new MockHttpServletRequest("POST", DRAFTS);
        request.addHeader("Authorization", bearer(login(ADMIN).token()));
        var input = new ByteArrayInputStream(objectMapper.writeValueAsBytes(Map.of("brief", BRIEF, "totalScore", 80)));
        var held = new ArrayList<Connection>();
        int timeout = settings.getTimeoutSeconds();
        var release = new CountDownLatch(1);
        try {
            auth.doFilter(request, new MockHttpServletResponse(), (req, res) ->
                    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull());
            for (int i = 0; i < 5; i++) held.add(dataSource.getConnection());
            settings.setTimeoutSeconds(1);
            var unblock = CompletableFuture.runAsync(() -> {
                try {
                    release.await(4, TimeUnit.SECONDS);
                    for (var connection : held) connection.close();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            try {
                long start = System.nanoTime();
                assertThatThrownBy(() -> drafts.generate(UUID.randomUUID().toString(), input))
                        .isInstanceOfSatisfying(AiException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo("AI_TIMEOUT"));
                assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(2400);
            } finally {
                release.countDown();
                unblock.get(10, TimeUnit.SECONDS);
            }
        } finally {
            settings.setTimeoutSeconds(timeout);
            SecurityContextHolder.clearContext();
            for (var connection : held) connection.close();
        }
        assertThat(CALLS.get()).isZero();
    }

    @Test
    void poolExhaustionAfterDispatchCannotExtendTheRequestToThePoolTimeout() throws Exception {
        String token = login(ADMIN).token();
        String key = UUID.randomUUID().toString();
        var held = new CopyOnWriteArrayList<Connection>();
        var release = new CountDownLatch(1);
        var occupied = new CountDownLatch(1);
        int timeout = settings.getTimeoutSeconds();
        OCCUPY_POOL.set(() -> {
            try {
                // The test transaction holds one of the five connections.
                for (int i = 0; i < 4; i++) held.add(dataSource.getConnection());
                occupied.countDown();
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        });
        var unblock = CompletableFuture.runAsync(() -> {
            try {
                if (occupied.await(8, TimeUnit.SECONDS)) release.await(4, TimeUnit.SECONDS);
                for (var connection : held) connection.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        try {
            settings.setTimeoutSeconds(1);
            long start = System.nanoTime();
            var response = send(DRAFTS, token, key, Map.of("brief", BRIEF, "totalScore", 80));
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertThat(held).hasSize(4);
            assertThat(elapsed).as("pool checkout must be bounded").isLessThan(2400);
            response.andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.data.errorCode").value("AI_TIMEOUT"));
        } finally {
            OCCUPY_POOL.set(null);
            release.countDown();
            unblock.get(10, TimeUnit.SECONDS);
            settings.setTimeoutSeconds(timeout);
        }
        assertThat(CALLS.get()).isEqualTo(1);
        assertThat(attempts(key)).hasSize(1).allMatch(state -> state.equals("RESERVED") || state.equals("UNKNOWN"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void budgetLockWaitIsBoundedByTheRequestDeadline(boolean afterDispatch) throws Exception {
        String token = login(ADMIN).token();
        String key = UUID.randomUUID().toString();
        var params = Map.<String, Object>of("brief", BRIEF, "totalScore", 80);
        int timeout = settings.getTimeoutSeconds();
        try (Connection blocker = dataSource.getConnection(); var sql = blocker.createStatement()) {
            sql.executeUpdate("""
                    INSERT INTO ai_budget_bucket(period_type,period_start,requester_id,feature)
                    VALUES ('DAY',DATE(CONVERT_TZ(UTC_TIMESTAMP(),'+00:00','+08:00')),0,'RUBRIC')
                    ON DUPLICATE KEY UPDATE amount=amount
                    """);
            long before = totalDebits();
            blocker.setAutoCommit(false);
            if (afterDispatch) BUDGET_LOCK.set(blocker);
            else sql.executeQuery("SELECT amount FROM ai_budget_bucket WHERE period_type='DAY' FOR UPDATE").close();
            settings.setTimeoutSeconds(1);
            long start = System.nanoTime();
            var result = send(DRAFTS, token, key, params);
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            blocker.rollback();
            assertThat(elapsed).as("AI deadline vs 3-second database lock wait").isLessThan(2400);
            result.andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.data.errorCode").value("AI_TIMEOUT"));
            if (afterDispatch) {
                assertThat(attempts(key)).containsExactly("UNKNOWN");
                assertThat(totalDebits()).isGreaterThan(before + 1);
            } else {
                assertThat(attempts(key)).isEmpty();
                assertThat(totalDebits()).isEqualTo(before);
            }
            send(DRAFTS, token, key, params).andExpect(jsonPath("$.code").value(409));
            assertThat(CALLS.get()).isEqualTo(afterDispatch ? 1 : 0);
        } finally {
            BUDGET_LOCK.set(null);
            settings.setTimeoutSeconds(timeout);
        }
    }

    private long totalDebits() throws SQLException {
        try (var connection = dataSource.getConnection(); var sql = connection.createStatement();
             var result = sql.executeQuery("SELECT COALESCE(SUM(amount),0) FROM ai_budget_bucket")) {
            result.next();
            return result.getLong(1);
        }
    }

    private List<String> attempts(String key) throws SQLException {
        try (var connection = dataSource.getConnection(); var sql = connection.prepareStatement("""
                SELECT c.status FROM ai_generation_call c JOIN ai_generation_run r ON c.run_id=r.id
                WHERE r.idempotency_key=SHA2(?,256) ORDER BY c.attempt
                """)) {
            sql.setString(1, key);
            try (var result = sql.executeQuery()) {
                var states = new java.util.ArrayList<String>();
                while (result.next()) states.add(result.getString(1));
                return states;
            }
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void committedRoleRevocationDuringGenerationBlocksPublication() throws Exception {
        // Commit the fixtures so a different connection can revoke access during the provider call.
        String token = login(ADMIN).token();
        String key = UUID.randomUUID().toString();
        REVOKE_ADMIN.set(jdbc);
        try {
            send(DRAFTS, token, key, Map.of("brief", BRIEF, "totalScore", 80))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(403))
                    .andExpect(jsonPath("$.data.draft").doesNotExist());
            assertThat(CALLS.get()).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT role FROM sys_user WHERE username=?", String.class, ADMIN))
                    .isEqualTo("normal");
            assertThat(attempts(key)).containsExactly("SETTLED");
        } finally {
            REVOKE_ADMIN.set(null);
        }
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
                    var body = mapper.readTree(exchange.getRequestBody());
                    if (!"json_object".equals(body.at("/response_format/type").asText())
                            || !"disabled".equals(body.at("/thinking/type").asText())
                            || !body.at("/messages/0/content").asText().contains("rubric_draft_v1")
                            || !"Bearer synthetic-draft-test-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    if (!"POST".equals(exchange.getRequestMethod())) {
                        exchange.sendResponseHeaders(405, -1);
                        return;
                    }
                    CAPS.add(body.path("max_tokens").asInt());
                    CALLS.incrementAndGet();
                    Runnable pause = PAUSE_RESPONSES.get();
                    if (pause != null) pause.run();
                    Runnable occupy = OCCUPY_POOL.getAndSet(null);
                    if (occupy != null) occupy.run();
                    JdbcTemplate revoke = REVOKE_ADMIN.getAndSet(null);
                    if (revoke != null) revoke.update("UPDATE sys_user SET role='normal' WHERE username=?", ADMIN);
                    Connection blocker = BUDGET_LOCK.get();
                    if (blocker != null) {
                        // Hold the real database lock only after reservation and before settlement.
                        try (var sql = blocker.createStatement()) {
                            sql.executeQuery("SELECT amount FROM ai_budget_bucket WHERE period_type='DAY' FOR UPDATE").close();
                        } catch (SQLException ex) {
                            throw new IOException(ex);
                        }
                    }
                    String envelope = ENVELOPE.get();
                    byte[] response = envelope != null ? envelope.getBytes(StandardCharsets.UTF_8) : mapper.writeValueAsBytes(Map.of(
                            "choices", List.of(Map.of("message", Map.of("content", MODEL_OUTPUT.get()), "finish_reason", "stop")),
                            "usage", Map.of("prompt_tokens", 40, "completion_tokens", 80, "total_tokens", 120)));
                    exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.setExecutor(PROVIDER_THREADS);
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("Could not start draft provider stub", ex);
        }
    }
}
