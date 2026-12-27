package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.service.report.jobs.ReportWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(LoopbackDeepSeek.class)
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"/db/test-fixtures.sql", "/db/statistics-fixtures.sql"},
        statements = {"ALTER TABLE ai_statistics_report AUTO_INCREMENT=9007199254740993",
                "INSERT INTO project (id,name,start_date,end_date,status,standard_id,creator_id) "
                        + "SELECT 9350,'空项目',start_date,end_date,status,standard_id,creator_id FROM project WHERE id=9301"})
class AiReportWebIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final String PATH = "/projects/9301/ai-reports";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("app.ai.enabled", () -> true);
        r.add("app.ai.report-enabled", () -> true);
        r.add("app.ai.report-worker-enabled", () -> false);
        r.add("app.ai.endpoint", () -> "http://127.0.0.1:1/chat/completions");
        r.add("app.ai.api-key", () -> "synthetic");
        r.add("app.ai.model", () -> "deepseek-flash");
        r.add("app.ai.report-max-output-tokens", () -> 100);
        r.add("app.ai.requests-per-minute", () -> 100);
        r.add("app.ai.report-daily-tokens", () -> 10000000);
    }

    @Test
    void independentReportSwitchAndHistory() throws Exception {
        var admin = bearer(login(ADMIN).token());
        mockMvc.perform(get(PATH).header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.items").isArray());
        mockMvc.perform(get("/ai/capabilities").header("Authorization", admin))
                .andExpect(jsonPath("$.data.rubricDraft").value(false))
                .andExpect(jsonPath("$.data.statisticsReport").value(true));
    }
    private static final String OTHER = "/projects/9302/ai-reports";
    private static final String ANSWER = """
            {"executiveSummary":["S1"],"overallAnalysis":["A1"],"teachingSuggestions":["T1"]}
            """;
    @Autowired ReportWorker worker;
    @Autowired AiProperties settings;
    @Autowired JdbcTemplate db;
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile String answer = ANSWER;
    private volatile int providerStatus = 200;
    private volatile int promptTokens = 120;
    private volatile int completionTokens = 30;
    private volatile boolean changeLimitInFlight;
    private HttpServer upstream;

    @BeforeEach
    void startSyntheticProvider() throws Exception {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", exchange -> {
            try (exchange) {
                requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (changeLimitInFlight) settings.setReportMaxOutputTokens(10);
                if (providerStatus != 200) {
                    exchange.sendResponseHeaders(providerStatus, -1);
                    return;
                }
                byte[] body = objectMapper.writeValueAsBytes(Map.of(
                        "choices", List.of(Map.of("finish_reason", "stop", "message", Map.of("content", answer))),
                        "usage", Map.of("prompt_tokens", promptTokens, "completion_tokens", completionTokens)));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        upstream.start();
        settings.setEndpoint("http://127.0.0.1:" + upstream.getAddress().getPort() + "/chat/completions");
    }

    @AfterEach
    void stopProvider() {
        settings.setReportEnabled(true);
        if (upstream != null) upstream.stop(0);
    }

    @Test
    void deniesInvalidAndEmptyRequestsWithoutRegisteringRuns() throws Exception {
        String admin = bearer(login(ADMIN).token());
        long before = runs(), tokens = dailyTokens();
        mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        for (String account : List.of(NORMAL, SCORER)) {
            String auth = bearer(login(account).token());
            mockMvc.perform(get("/ai/capabilities").header("Authorization", auth))
                    .andExpect(jsonPath("$.data.statisticsReport").value(false));
            for (var request : List.of(post(PATH), get(PATH), get(PATH + "/1"), post(PATH + "/1/retry"),
                    get(PATH + "/1/export?format=pdf"))) {
                mockMvc.perform(request.header("Authorization", auth)).andExpect(status().isForbidden());
            }
        }
        for (var request : List.of(post(PATH), post(PATH).header("Idempotency-Key", "bad key"),
                get(PATH + "?page=0"), get(PATH + "?size=101"), get(PATH + "/9223372036854775808"),
                get(PATH + "/01"), get(PATH + "/1/export?format=html"))) {
            mockMvc.perform(request.header("Authorization", admin)).andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/projects/9350/ai-reports").header("Authorization", admin)
                        .header("Idempotency-Key", "empty"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value(422))
                .andExpect(jsonPath("$.data.errorCode").value("NO_VALID_SAMPLES"));
        settings.setReportEnabled(false);
        mockMvc.perform(get(PATH).header("Authorization", admin)).andExpect(status().isServiceUnavailable());
        mockMvc.perform(post(PATH).header("Idempotency-Key", "disabled").header("Authorization", admin))
                .andExpect(status().isServiceUnavailable());
        assertThat(runs()).isEqualTo(before);
        assertThat(dailyTokens()).isEqualTo(tokens);
        assertThat(requests).isEmpty();
    }

    @Test
    void reportSettlesAgainstTheLimitSentBeforeAnAdminChange() throws Exception {
        int original = settings.getReportMaxOutputTokens();
        try {
            String admin = bearer(login(ADMIN).token());
            long before = dailyTokens();
            String id = submit(PATH, "change-limit-in-flight", admin);
            changeLimitInFlight = true;
            assertThat(worker.runNext()).isTrue();
            assertThat(requests).hasSize(1);
            assertThat(objectMapper.readTree(requests.get(0)).path("max_tokens").asInt()).isEqualTo(original);
            assertThat(settings.getReportMaxOutputTokens()).isEqualTo(10);
            assertThat(dailyTokens() - before).isEqualTo(promptTokens + completionTokens);
            assertThat(db.queryForObject("""
                    SELECT c.status FROM ai_generation_call c JOIN ai_generation_run r ON r.id=c.run_id
                    WHERE r.feature='REPORT' AND r.report_id=?
                    """, String.class, id)).isEqualTo("SETTLED");
        } finally {
            settings.setReportMaxOutputTokens(original);
        }
    }

    @Test
    void reportHistoryAndDownloadsRemainProjectBoundAndImmutable() throws Exception {
        String admin = bearer(login(SUPER_ADMIN).token());
        String id = submit(PATH, "first", admin);
        assertThat(Long.parseLong(id)).isGreaterThan(9007199254740992L);
        assertThat(submit(PATH, "first", admin)).isEqualTo(id);
        String path = PATH + "/" + id;
        var early = query(get(path + "/export?format=pdf"), admin, 409);
        assertThat(early.hasNonNull("data")).isFalse();
        query(post(OTHER).header("Idempotency-Key", "first"), admin, 409);
        assertThat(worker.runNext()).isTrue();
        var ready = query(get(path), admin, 200).path("data");
        assertThat(ready.path("status").asText()).isEqualTo("READY");
        assertThat(ready.path("asOf").asText()).endsWith("+08:00");
        assertThat(ready.get("projectId").textValue()).isEqualTo("9301");
        assertThat(ready.path("content").toString()).doesNotContain("9302", "9311");
        assertThat(ready.toString()).doesNotContain("aliases", "standardHash", "统计测试", "test_admin");
        assertThat(ready.at("/content/executiveSummary/0").asText()).contains("样本6条", "异常3条");
        assertThat(requests).singleElement().satisfies(input ->
                assertThat(input).contains("statistics_report_v1", "SMALL_SAMPLE", "S1")
                        .doesNotContain("aliases", "standardHash", "统计测试", "统计指标", "test_", "9311", "9301"));
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM ai_generation_run WHERE report_id=?
                  AND provider='deepseek' AND model='deepseek-flash' AND prompt_version='report-v2'
                  AND schema_version='statistics_report_v1'
                """, Integer.class, id)).isOne();
        var sent = objectMapper.readTree(requests.get(0));
        assertThat(sent.path("max_tokens").intValue()).isEqualTo(100);
        assertThat(sent.at("/response_format/type").asText()).isEqualTo("json_object");
        assertThat(sent.at("/messages/0/content").asText()).contains("JSON", "statistics_report_v1");
        assertThat(sent.at("/thinking/type").asText()).isEqualTo("disabled");
        assertThat(sent.get("model").asText()).isEqualTo("deepseek-flash");
        for (var request : List.of(get(OTHER + "/" + id), get(OTHER + "/" + id + "/export?format=pdf"),
                post(OTHER + "/" + id + "/retry").header("Idempotency-Key", "wrong"))) {
            query(request, admin, 404);
        }
        query(post(path + "/retry").header("Idempotency-Key", "ready"), admin, 409);
        db.update("UPDATE project_group_info SET name='已更名的合成组' WHERE id=9311");
        db.update("UPDATE scoring_record SET total_score=18 WHERE id=9303");
        try {
            assertThat(query(get(path), admin, 200).path("data")).isEqualTo(ready);
            assertDownloads(path, admin, ready);
        } finally {
            db.update("UPDATE scoring_record SET total_score=20 WHERE id=9303");
        }
        assertThat(requests).hasSize(1);
        String next = submit(PATH, "regenerate", admin);
        assertThat(next).isNotEqualTo(id);
        assertThat(worker.runNext()).isTrue();
        JsonNode history = query(get(PATH + "?page=1&size=1"), admin, 200).path("data");
        assertThat(history.path("total").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(history.at("/items/0/reportId").textValue()).isEqualTo(next);
        assertThat(history.at("/items/0").hasNonNull("content")).isFalse();
        assertThat(query(get(PATH + "?page=2&size=1"), admin, 200).at("/data/items/0/reportId").textValue())
                .isEqualTo(id);
    }

    @Test
    void oneRepairThenExplicitRetryUsesOnlyFrozenInput() throws Exception {
        String admin = bearer(login(ADMIN).token());
        answer = ANSWER.replace("A1", "虚构两组高于90%");
        String id = submit(PATH, "initial", admin);
        String path = PATH + "/" + id;
        assertThat(worker.runNext()).isTrue();
        var failed = query(get(path), admin, 200).path("data");
        assertThat(failed.path("status").textValue()).isEqualTo("FAILED");
        assertThat(failed.path("errorCode").textValue()).isEqualTo("AI_OUTPUT_INVALID");
        assertThat(failed.path("retryable").booleanValue()).isTrue();
        assertThat(failed.hasNonNull("content")).isFalse();
        assertThat(requests).hasSize(2).noneMatch(input -> input.contains("虚构"));
        assertThat(requests.get(1)).contains("上次校验失败");
        String original = input(requests.get(0));
        db.update("UPDATE scoring_record SET total_score=17 WHERE id=9303");
        try {
            answer = ANSWER;
            assertThat(submit(path + "/retry", "retry", admin)).isEqualTo(id);
            query(post(path + "/retry").header("Idempotency-Key", "other-retry"), admin, 409);
            assertThat(worker.runNext()).isTrue();
            assertThat(requests).hasSize(3);
            assertThat(input(requests.get(2))).isEqualTo(original);
            var ready = query(get(path), admin, 200).path("data");
            assertThat(ready.path("status").asText()).isEqualTo("READY");
            assertThat(ready.path("asOf")).isEqualTo(failed.path("asOf"));
        } finally {
            db.update("UPDATE scoring_record SET total_score=20 WHERE id=9303");
        }
    }

    @Test
    void rebuildGapNeverDispatchesOrFreezesAndIsRetryableAfterConvergence() throws Exception {
        String admin = bearer(login(ADMIN).token());
        var id = submit(OTHER, "gap", admin);
        String path = OTHER + "/" + id;
        assertThat(db.update("UPDATE scoring_record SET is_malicious=0 WHERE id=9314")).isOne();
        try {
            assertThat(worker.runNext()).isTrue();
            var failed = query(get(path), admin, 200).path("data");
            assertThat(failed.path("status").textValue()).isEqualTo("FAILED");
            assertThat(failed.path("errorCode").textValue()).isEqualTo("FLAGS_NOT_READY");
            assertThat(failed.path("retryable").booleanValue()).isTrue();
            assertThat(failed.hasNonNull("asOf")).isFalse();
            assertThat(requests).isEmpty();
            assertThat(db.queryForObject("SELECT snapshot_json IS NULL FROM ai_statistics_report WHERE id=?",
                    Boolean.class, id)).isTrue();
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM ai_generation_call c JOIN ai_generation_run r ON r.id=c.run_id
                    WHERE r.report_id=?
                    """, Integer.class, id)).isZero();
        } finally {
            db.update("UPDATE scoring_record SET is_malicious=1 WHERE id=9314");
        }
        assertThat(submit(path + "/retry", "converged", admin)).isEqualTo(id);
        assertThat(worker.runNext()).isTrue();
        assertThat(query(get(path), admin, 200).at("/data/status").textValue()).isEqualTo("READY");
        assertThat(requests).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"429,AI_QUOTA_EXCEEDED", "500,AI_UNAVAILABLE", "504,AI_TIMEOUT"})
    void auditRetainsUpstreamCauseWhenChargeCannotBeEstablished(int status, String reason) throws Exception {
        String admin = bearer(login(ADMIN).token());
        providerStatus = status;
        var id = submit(PATH, "response-" + status, admin);
        assertThat(worker.runNext()).isTrue();
        assertThat(requests).hasSize(1);
        assertUnknown(admin, id);
        assertThat(db.queryForObject("SELECT error_code FROM ai_generation_run WHERE report_id=?", String.class, id))
                .isEqualTo(reason);
    }

    @ParameterizedTest
    @CsvSource({"120,101", "99999999,20"})
    void contradictoryUsageCannotReleaseTheReservationOrTriggerRepair(int input, int output) throws Exception {
        String admin = bearer(login(ADMIN).token());
        promptTokens = input;
        completionTokens = output;
        answer = "{}";
        long before = dailyTokens();
        String id = submit(PATH, "over-" + input, admin);
        assertThat(worker.runNext()).isTrue();
        assertThat(requests).hasSize(1);
        assertUnknown(admin, id);
        assertThat(dailyTokens() - before).isEqualTo(db.queryForObject("""
                SELECT c.reserved_tokens FROM ai_generation_call c JOIN ai_generation_run r ON r.id=c.run_id
                WHERE r.report_id=?
                """, Long.class, id));
    }

    private void assertUnknown(String admin, String id) throws Exception {
        var row = query(get(PATH + "/" + id), admin, 200).path("data");
        assertThat(row.path("status").textValue()).isEqualTo("FAILED");
        assertThat(row.path("retryable").booleanValue()).isFalse();
        assertThat(row.path("errorCode").textValue()).isEqualTo("AI_USAGE_UNKNOWN");
        assertThat(db.queryForObject("""
                SELECT c.status FROM ai_generation_call c JOIN ai_generation_run r ON r.id=c.run_id
                WHERE r.report_id=?
                """, String.class, id)).isEqualTo("UNKNOWN");
    }

    private long dailyTokens() {
        return db.queryForObject("""
                SELECT COALESCE(SUM(amount),0) FROM ai_budget_bucket WHERE period_type='DAY' AND feature='REPORT'
                """, Long.class);
    }

    private String input(String request) throws Exception {
        return objectMapper.readTree(request).at("/messages/1/content").textValue();
    }

    private long runs() {
        return db.queryForObject("SELECT COUNT(*) FROM ai_generation_run WHERE feature='REPORT'", Long.class);
    }

    private String submit(String path, String key, String admin) throws Exception {
        var response = mockMvc.perform(post(path).header("Authorization", admin).header("Idempotency-Key", key))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("GENERATING"))
                .andExpect(jsonPath("$.data.projectId").value(path.split("/")[2]))
                .andExpect(jsonPath("$.data.reportId").isString()).andReturn().getResponse();
        return objectMapper.readTree(response.getContentAsByteArray()).at("/data/reportId").textValue();
    }

    private JsonNode query(MockHttpServletRequestBuilder request, String admin, int code) throws Exception {
        var response = mockMvc.perform(request.header("Authorization", admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code)).andReturn().getResponse();
        assertThat(response.getHeader("Content-Disposition")).isNull();
        return objectMapper.readTree(response.getContentAsByteArray());
    }

    private void assertDownloads(String path, String admin, JsonNode ready) throws Exception {
        for (String format : List.of("pdf", "docx")) {
            byte[] data = mockMvc.perform(get(path + "/export?format=" + format).header("Authorization", admin))
                    .andExpect(status().isOk()).andExpect(header().exists("Content-Disposition"))
                    .andReturn().getResponse().getContentAsByteArray();
            String text;
            if ("pdf".equals(format)) {
                try (var pdf = Loader.loadPDF(data)) {
                    text = new PDFTextStripper().getText(pdf);
                }
            } else {
                try (var word = new XWPFDocument(new ByteArrayInputStream(data));
                     var extractor = new XWPFWordExtractor(word)) {
                    text = extractor.getText();
                }
            }
            String compact = text.replaceAll("\\s", "");
            assertThat(compact).contains(ready.path("asOf").asText()).doesNotContain("已更名", "aliases");
            for (var lines : ready.path("content")) {
                for (var line : lines) assertThat(compact).contains(line.asText().replaceAll("\\s", ""));
            }
        }
    }
}
