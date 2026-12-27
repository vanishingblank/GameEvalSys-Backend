package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.service.impl.AiSettingsCrypto;
import com.eval.gameeval.service.impl.AiSettingsService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 超管 AI 配置界面接口：权限、密钥不回显/加密落库、校验失败不落库、保存后实时生效与重启恢复。
 * 使用 AI 独立测试库，避免 ai_settings 单行配置污染其他用例。
 */
@ExtendWith(OutputCaptureExtension.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql(executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS,
        scripts = {"/db/test-fixtures.sql", "/db/auth-fixtures.sql"})
@DisplayName("AI 运行配置 Web 集成测试")
class AiSettingsWebIntegrationTest extends BaseAuthWebIntegrationTest {
    private static final String SECRET_KEY = "synthetic-ai-settings-web-secret-0123456789";
    private static final String CUSTOM_ENDPOINT = "http://192.168.1.52:3425/v1/chat/completions";
    private static final String CUSTOM_MODEL = "opencode-go/deepseek-v4.1-flash";

    @Autowired
    AiProperties settings;
    @Autowired
    AiSettingsService service;
    @Autowired
    AiSettingsCrypto crypto;
    @Autowired
    JdbcTemplate jdbc;

    @DynamicPropertySource
    static void initialEnvironment(DynamicPropertyRegistry registry) {
        registry.add("app.ai.enabled", () -> false);
        registry.add("app.ai.rubric-enabled", () -> false);
        registry.add("app.ai.review-enabled", () -> false);
        registry.add("app.ai.report-enabled", () -> false);
        registry.add("app.ai.submission-enabled", () -> false);
        registry.add("app.ai.submission-worker-enabled", () -> false);
        registry.add("app.ai.report-worker-enabled", () -> false);
        registry.add("app.ai.endpoint", () -> "http://127.0.0.1:1/chat/completions");
        registry.add("app.ai.allowed-endpoints", () -> "http://127.0.0.1:1/chat/completions");
        registry.add("app.ai.model", () -> "deepseek-flash");
        registry.add("app.ai.api-key", () -> "");
        registry.add("app.ai.daily-tokens", () -> 0);
        registry.add("app.ai.review-daily-tokens", () -> 0);
        registry.add("app.ai.report-daily-tokens", () -> 0);
        registry.add("app.ai.submission-daily-tokens", () -> 0);
        registry.add("app.ai.requests-per-minute", () -> 0);
        registry.add("app.ai.max-output-tokens", () -> 4096);
        registry.add("app.ai.timeout-seconds", () -> 25);
    }

    @Test
    @DisplayName("仅超级管理员可读写，管理员/评分员/学生均被拒绝且不落库")
    void onlySuperAdminCanReadOrWrite() throws Exception {
        Map<String, Object> payload = validPayload();
        payload.put("apiKey", SECRET_KEY);
        int rowsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM ai_settings", Integer.class);

        for (String account : new String[]{ADMIN, SCORER, NORMAL}) {
            AuthSession session = login(account);
            assertHttpStatusAndBodyCode(performGet("/admin/ai-settings", session.token()), 403, 403);
            assertHttpStatusAndBodyCode(performPutJson("/admin/ai-settings", session.token(), payload), 403, 403);
        }
        assertHttpStatusAndBodyCode(performGet("/admin/ai-settings", null), 401, 401);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_settings", Integer.class)).isEqualTo(rowsBefore);

        AuthSession superAdmin = login(SUPER_ADMIN);
        MvcResult result = performGet("/admin/ai-settings", superAdmin.token());
        assertHttpStatusAndBodyCode(result, 200, 200);
        String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain(SECRET_KEY).doesNotContain("apiKeyCiphertext");
    }

    @Test
    @DisplayName("环境变量初始值可读、非法保存被拒、密钥加密保存不回显、无 Key 更新保留旧密钥并可重启恢复")
    void configLifecycleFromEnvironmentToDatabase(CapturedOutput output) throws Exception {
        AuthSession superAdmin = login(SUPER_ADMIN);

        MvcResult initial = performGet("/admin/ai-settings", superAdmin.token());
        assertHttpStatusAndBodyCode(initial, 200, 200);
        JsonNode env = readJson(initial).path("data");
        assertThat(env.path("source").asText()).isEqualTo("environment");
        assertThat(env.path("revision").asInt()).isZero();
        assertThat(env.path("endpoint").asText()).isEqualTo("http://127.0.0.1:1/chat/completions");
        assertThat(env.path("model").asText()).isEqualTo("deepseek-flash");
        assertThat(env.path("apiKeyConfigured").asBoolean()).isFalse();
        assertThat(env.path("apiKeySource").asText()).isEqualTo("none");
        assertThat(env.path("provider").asText()).isEqualTo("deepseek");
        assertThat(env.path("runtime").path("rubricDraft").asBoolean()).isFalse();
        assertThat(initial.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("apiKeyCiphertext");

        // 启用功能但未提供 Key：拒绝
        Map<String, Object> missingKey = validPayload();
        assertBusinessError(performPutJson("/admin/ai-settings", superAdmin.token(), missingKey), "API Key");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_settings", Integer.class)).isZero();

        // 非法地址、过短租约、启用但预算为 0、非法 Key、缺必填字段：均拒绝且不写库
        Map<String, Object> badEndpoint = validPayload();
        badEndpoint.put("apiKey", SECRET_KEY);
        badEndpoint.put("endpoint", "ftp://model.example/v1/chat/completions");
        assertBusinessError(performPutJson("/admin/ai-settings", superAdmin.token(), badEndpoint), "http/https");

        Map<String, Object> badLease = validPayload();
        badLease.put("apiKey", SECRET_KEY);
        badLease.put("timeoutSeconds", 25);
        badLease.put("reportLeaseSeconds", 29);
        assertBusinessError(performPutJson("/admin/ai-settings", superAdmin.token(), badLease), "租约时长");

        Map<String, Object> zeroBudget = validPayload();
        zeroBudget.put("apiKey", SECRET_KEY);
        zeroBudget.put("submissionDailyTokens", 0);
        assertBusinessError(performPutJson("/admin/ai-settings", superAdmin.token(), zeroBudget), "Token");

        Map<String, Object> shortKey = validPayload();
        shortKey.put("apiKey", "short");
        assertBusinessError(performPutJson("/admin/ai-settings", superAdmin.token(), shortKey), "API Key");

        Map<String, Object> invalidField = new LinkedHashMap<>(validPayload());
        invalidField.remove("enabled");
        invalidField.put("apiKey", SECRET_KEY);
        MvcResult invalidFieldResult = performPutJson("/admin/ai-settings", superAdmin.token(), invalidField);
        assertHttpStatusAndBodyCode(invalidFieldResult, 400, 400);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_settings", Integer.class)).isZero();

        // 合法保存：密钥加密落库、响应脱敏、运行时立即可用
        Map<String, Object> first = validPayload();
        first.put("apiKey", SECRET_KEY);
        MvcResult saved = performPutJson("/admin/ai-settings", superAdmin.token(), first);
        assertHttpStatusAndBodyCode(saved, 200, 200);
        String savedRaw = saved.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(savedRaw).doesNotContain(SECRET_KEY).doesNotContain("apiKeyCiphertext").doesNotContain("\"apiKey\":");
        JsonNode savedView = readJson(saved).path("data");
        assertThat(savedView.path("source").asText()).isEqualTo("database");
        assertThat(savedView.path("revision").asInt()).isEqualTo(1);
        assertThat(savedView.path("updatedBy").asLong()).isEqualTo(1L);
        assertThat(savedView.path("updatedByName").asText()).isEqualTo("测试超级管理员");
        assertThat(savedView.path("updatedAt").asText()).isNotBlank();
        assertThat(savedView.path("apiKeyConfigured").asBoolean()).isTrue();
        assertThat(savedView.path("apiKeySource").asText()).isEqualTo("database");
        assertThat(savedView.path("runtime").path("rubricDraft").asBoolean()).isTrue();
        assertThat(savedView.path("runtime").path("review").asBoolean()).isTrue();
        assertThat(savedView.path("runtime").path("report").asBoolean()).isTrue();
        assertThat(savedView.path("runtime").path("submission").asBoolean()).isTrue();

        Map<String, Object> row = jdbc.queryForMap("SELECT endpoint, model, api_key_ciphertext, revision, updated_by " +
                "FROM ai_settings WHERE id = 1");
        assertThat(row.get("endpoint")).isEqualTo(CUSTOM_ENDPOINT);
        assertThat(row.get("model")).isEqualTo(CUSTOM_MODEL);
        assertThat(row.get("revision")).isEqualTo(1);
        assertThat(row.get("updated_by")).isEqualTo(1L);
        String firstCipher = (String) row.get("api_key_ciphertext");
        assertThat(firstCipher).startsWith("v1:").doesNotContain(SECRET_KEY);
        assertThat(crypto.decrypt(firstCipher)).contains(SECRET_KEY);

        assertThat(settings.isEnabled()).isTrue();
        assertThat(settings.isRubricEnabled()).isTrue();
        assertThat(settings.isReviewEnabled()).isTrue();
        assertThat(settings.isReportEnabled()).isTrue();
        assertThat(settings.isSubmissionEnabled()).isTrue();
        assertThat(settings.getApiKey()).isEqualTo(SECRET_KEY);
        assertThat(settings.getEndpoint()).isEqualTo(CUSTOM_ENDPOINT);
        assertThat(settings.getModel()).isEqualTo(CUSTOM_MODEL);
        assertThat(settings.chatEndpoint()).isNotNull();
        assertThat(settings.chatEndpoint().toString()).isEqualTo(CUSTOM_ENDPOINT);
        assertThat(settings.getDailyTokens()).isEqualTo(30_000L);
        assertThat(settings.getReviewDailyTokens()).isEqualTo(20_000L);
        assertThat(settings.getReportDailyTokens()).isEqualTo(50_000L);
        assertThat(settings.getSubmissionDailyTokens()).isEqualTo(50_000L);
        assertThat(settings.getRequestsPerMinute()).isEqualTo(4);
        assertThat(settings.getMaxOutputTokens()).isEqualTo(2048);
        assertThat(settings.getTimeoutSeconds()).isEqualTo(25);
        assertThat(settings.getSubmissionQueueLimit()).isEqualTo(100);
        assertThat(settings.getReportLeaseSeconds()).isEqualTo(60);

        // 再次读取不回显密钥
        MvcResult readBack = performGet("/admin/ai-settings", superAdmin.token());
        assertHttpStatusAndBodyCode(readBack, 200, 200);
        String readBackRaw = readBack.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(readBackRaw).doesNotContain(SECRET_KEY).doesNotContain(firstCipher);
        assertThat(readJson(readBack).path("data").path("source").asText()).isEqualTo("database");

        // 空白 Key 不覆盖旧密文；修改地址/模型后立即按新值精确授权
        String secondEndpoint = "http://192.168.1.53:3425/v1/chat/completions";
        Map<String, Object> second = new LinkedHashMap<>(first);
        second.remove("apiKey");
        second.put("endpoint", secondEndpoint);
        second.put("model", "opencode-go/deepseek-v4.1-flash-pro");
        MvcResult updated = performPutJson("/admin/ai-settings", superAdmin.token(), second);
        assertHttpStatusAndBodyCode(updated, 200, 200);
        JsonNode updatedView = readJson(updated).path("data");
        assertThat(updatedView.path("revision").asInt()).isEqualTo(2);
        assertThat(updatedView.path("endpoint").asText()).isEqualTo(secondEndpoint);
        assertThat(updatedView.path("apiKeySource").asText()).isEqualTo("database");
        Map<String, Object> updatedRow = jdbc.queryForMap(
                "SELECT endpoint, model, api_key_ciphertext, revision FROM ai_settings WHERE id = 1");
        assertThat(updatedRow.get("endpoint")).isEqualTo(secondEndpoint);
        assertThat(updatedRow.get("model")).isEqualTo("opencode-go/deepseek-v4.1-flash-pro");
        assertThat(updatedRow.get("api_key_ciphertext")).isEqualTo(firstCipher);
        assertThat(updatedRow.get("revision")).isEqualTo(2);
        assertThat(settings.getEndpoint()).isEqualTo(secondEndpoint);
        assertThat(settings.getModel()).isEqualTo("opencode-go/deepseek-v4.1-flash-pro");
        assertThat(settings.chatEndpoint()).isNotNull();
        assertThat(settings.chatEndpoint().toString()).isEqualTo(secondEndpoint);
        assertThat(settings.available()).isTrue();

        // 模拟重启后从数据库恢复：清空进程内配置再重载，应恢复密文解密后的 Key 与全部参数
        settings.setEnabled(false);
        settings.setRubricEnabled(false);
        settings.setReviewEnabled(false);
        settings.setReportEnabled(false);
        settings.setSubmissionEnabled(false);
        settings.setEndpoint("");
        settings.setModel("");
        settings.setAllowedEndpoints("");
        settings.setAllowedModels("");
        settings.setApiKey("");
        settings.setDailyTokens(0);
        settings.setReviewDailyTokens(0);
        settings.setReportDailyTokens(0);
        settings.setSubmissionDailyTokens(0);
        settings.setRequestsPerMinute(0);
        settings.setMaxOutputTokens(4096);
        settings.setTimeoutSeconds(25);
        settings.setReportWorkerEnabled(false);
        settings.setReportWorkers(1);
        settings.setReportLeaseSeconds(60);
        settings.setReportQueueLimit(100);
        settings.setSubmissionWorkerEnabled(false);
        settings.setSubmissionWorkers(1);
        settings.setSubmissionLeaseSeconds(60);
        settings.setSubmissionQueueLimit(100);
        service.reloadPersisted();

        assertThat(settings.isEnabled()).isTrue();
        assertThat(settings.isRubricEnabled()).isTrue();
        assertThat(settings.isReviewEnabled()).isTrue();
        assertThat(settings.isReportEnabled()).isTrue();
        assertThat(settings.isSubmissionEnabled()).isTrue();
        assertThat(settings.getApiKey()).isEqualTo(SECRET_KEY);
        assertThat(settings.getEndpoint()).isEqualTo(secondEndpoint);
        assertThat(settings.getModel()).isEqualTo("opencode-go/deepseek-v4.1-flash-pro");
        assertThat(settings.getDailyTokens()).isEqualTo(30_000L);
        assertThat(settings.getReviewDailyTokens()).isEqualTo(20_000L);
        assertThat(settings.getReportDailyTokens()).isEqualTo(50_000L);
        assertThat(settings.getSubmissionDailyTokens()).isEqualTo(50_000L);
        assertThat(settings.getRequestsPerMinute()).isEqualTo(4);
        assertThat(settings.getMaxOutputTokens()).isEqualTo(2048);
        assertThat(settings.getTimeoutSeconds()).isEqualTo(25);
        assertThat(settings.available()).isTrue();
        assertThat(settings.reviewAvailable()).isTrue();
        assertThat(settings.reportAvailable()).isTrue();
        assertThat(settings.submissionAvailable()).isTrue();
        MvcResult restored = performGet("/admin/ai-settings", superAdmin.token());
        assertThat(readJson(restored).path("data").path("apiKeySource").asText()).isEqualTo("database");
        assertThat(readJson(restored).path("data").path("source").asText()).isEqualTo("database");

        // 多实例同步：另一实例更新数据库并使 revision 递增后，本实例轮询重新加载
        String thirdEndpoint = "http://192.168.1.54:3425/v1/chat/completions";
        jdbc.update("UPDATE ai_settings SET enabled=0, endpoint=?, revision=revision+1, updated_at=NOW(6) WHERE id=1",
                thirdEndpoint);
        assertThat(settings.isEnabled()).isTrue();
        service.refreshIfChanged();
        assertThat(settings.isEnabled()).isFalse();
        assertThat(settings.getEndpoint()).isEqualTo(thirdEndpoint);
        assertThat(settings.getApiKey()).isEqualTo(SECRET_KEY);
        assertThat(settings.chatEndpoint()).isNotNull();
        assertThat(settings.chatEndpoint().toString()).isEqualTo(thirdEndpoint);

        // 轮询读到较小 revision（本实例事务尚未提交/陈旧读）时不得回退当前内存配置
        String staleEndpoint = "http://192.168.1.55:3425/v1/chat/completions";
        jdbc.update("UPDATE ai_settings SET enabled=1, endpoint=?, revision=1, updated_at=NOW(6) WHERE id=1",
                staleEndpoint);
        service.refreshIfChanged();
        assertThat(settings.getEndpoint()).isEqualTo(thirdEndpoint);
        assertThat(settings.isEnabled()).isFalse();
        // revision 推进后重新应用最新行
        String fourthEndpoint = "http://192.168.1.56:3425/v1/chat/completions";
        jdbc.update("UPDATE ai_settings SET enabled=0, endpoint=?, revision=4, updated_at=NOW(6) WHERE id=1",
                fourthEndpoint);
        service.refreshIfChanged();
        assertThat(settings.getEndpoint()).isEqualTo(fourthEndpoint);
        assertThat(settings.chatEndpoint()).isNotNull();
        assertThat(settings.chatEndpoint().toString()).isEqualTo(fourthEndpoint);

        assertThat(savedView.path("reportMaxOutputTokens").asInt()).isEqualTo(2048);
        assertThat(savedView.path("submissionTimeoutSeconds").asInt()).isEqualTo(25);
        verifyIndependentLimits(superAdmin.token(), second);
        // 审计/应用日志不得出现明文密钥或密文
        assertThat(output.getAll()).doesNotContain(SECRET_KEY).doesNotContain(firstCipher);
    }

    private void verifyIndependentLimits(String token, Map<String, Object> legacy) throws Exception {
        var independent = new LinkedHashMap<>(legacy);
        independent.put("maxOutputTokens", 8192);
        independent.put("timeoutSeconds", 90);
        independent.put("reviewMaxOutputTokens", 256);
        independent.put("reviewTimeoutSeconds", 30);
        independent.put("reportMaxOutputTokens", 512);
        independent.put("reportTimeoutSeconds", 30);
        independent.put("submissionMaxOutputTokens", 7200);
        independent.put("submissionTimeoutSeconds", 120);
        independent.put("submissionLeaseSeconds", 125);
        independent.put("rubricBriefMaxChars", 8000);
        independent.put("submissionMaterialMaxChars", 32000);
        var saved = performPutJson("/admin/ai-settings", token, independent);
        assertHttpStatusAndBodyCode(saved, 200, 200);
        var response = readJson(saved).path("data");
        assertThat(response.path("runtime").path("submission").asBoolean()).isTrue();
        assertThat(response.path("runtime").path("report").asBoolean()).isTrue();
        assertThat(response.path("reviewMaxOutputTokens").asInt()).isEqualTo(256);
        assertThat(response.path("reportMaxOutputTokens").asInt()).isEqualTo(512);
        assertThat(response.path("submissionMaxOutputTokens").asInt()).isEqualTo(7200);
        var invalid = new LinkedHashMap<>(independent);
        invalid.put("submissionLeaseSeconds", 124);
        assertBusinessError(performPutJson("/admin/ai-settings", token, invalid), "租约时长");
        invalid.put("submissionLeaseSeconds", 125);
        invalid.put("reportLeaseSeconds", 34);
        assertBusinessError(performPutJson("/admin/ai-settings", token, invalid), "租约时长");
        for (var entry : Map.of("timeoutSeconds", 101, "reviewTimeoutSeconds", 31,
                "reportTimeoutSeconds", 301, "submissionTimeoutSeconds", 0, "reportMaxOutputTokens", 32769,
                "submissionMaxOutputTokens", 0, "reviewMaxOutputTokens", -1, "rubricBriefMaxChars", 8001,
                "submissionMaterialMaxChars", 1999).entrySet()) {
            var bad = new LinkedHashMap<>(independent);
            bad.put(entry.getKey(), entry.getValue());
            assertHttpStatusAndBodyCode(performPutJson("/admin/ai-settings", token, bad), 400, 400);
        }
        var compatible = new LinkedHashMap<>(legacy);
        compatible.put("submissionLeaseSeconds", 125);
        var updated = performPutJson("/admin/ai-settings", token, compatible);
        assertHttpStatusAndBodyCode(updated, 200, 200);
        assertThat(readJson(updated).path("data").path("revision").asInt())
                .isEqualTo(response.path("revision").asInt() + 1);
        service.reloadPersisted();
        var restored = readJson(performGet("/admin/ai-settings", token)).path("data");
        assertThat(restored.path("maxOutputTokens").asInt()).isEqualTo(2048);
        assertThat(restored.path("timeoutSeconds").asInt()).isEqualTo(25);
        for (String field : new String[]{"reportMaxOutputTokens", "reviewMaxOutputTokens", "submissionMaxOutputTokens",
                "reportTimeoutSeconds", "reviewTimeoutSeconds", "submissionTimeoutSeconds", "rubricBriefMaxChars",
                "submissionMaterialMaxChars"}) {
            assertThat(restored.path(field).asInt()).as(field).isEqualTo(independent.get(field));
        }
    }

    private void assertBusinessError(MvcResult result, String messagePart) throws Exception {
        JsonNode body = readJson(result);
        assertThat(result.getResponse().getStatus()).as("business error stays HTTP 200: %s", body).isEqualTo(200);
        assertThat(body.path("code").asInt()).as("body: %s", body).isEqualTo(400);
        assertThat(body.path("message").asText()).contains(messagePart);
    }

    private static Map<String, Object> validPayload() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("enabled", true);
        body.put("rubricEnabled", true);
        body.put("reviewEnabled", true);
        body.put("reportEnabled", true);
        body.put("submissionEnabled", true);
        body.put("endpoint", CUSTOM_ENDPOINT);
        body.put("model", CUSTOM_MODEL);
        body.put("dailyTokens", 30_000);
        body.put("reviewDailyTokens", 20_000);
        body.put("reportDailyTokens", 50_000);
        body.put("submissionDailyTokens", 50_000);
        body.put("requestsPerMinute", 4);
        body.put("maxOutputTokens", 2048);
        body.put("timeoutSeconds", 25);
        body.put("reportWorkerEnabled", false);
        body.put("reportWorkers", 1);
        body.put("reportLeaseSeconds", 60);
        body.put("reportQueueLimit", 100);
        body.put("submissionWorkerEnabled", false);
        body.put("submissionWorkers", 1);
        body.put("submissionLeaseSeconds", 60);
        body.put("submissionQueueLimit", 100);
        return body;
    }
}
