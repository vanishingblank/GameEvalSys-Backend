package com.eval.gameeval.integration.ai;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// The generation worker rechecks committed permissions on its own connection.
@Sql(scripts = "classpath:db/test-fixtures.sql", config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
@Import(LoopbackDeepSeek.class)
@ContextConfiguration(initializers = AiLedgerTestDatabase.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AiCapabilityWebIntegrationTest extends BaseAuthWebIntegrationTest {
    @Autowired
    AiProperties settings;

    @DynamicPropertySource
    static void isolateAiSettings(DynamicPropertyRegistry registry) {
        registry.add("app.ai.enabled", () -> false);
        registry.add("app.ai.rubric-enabled", () -> false);
        registry.add("app.ai.endpoint", () -> "");
        registry.add("app.ai.api-key", () -> "");
        registry.add("app.ai.provider", () -> "deepseek");
        registry.add("app.ai.model", () -> "");
        registry.add("app.ai.daily-tokens", () -> 0);
        registry.add("app.ai.requests-per-minute", () -> 0);
        registry.add("app.ai.max-output-tokens", () -> 4096);
        registry.add("app.ai.timeout-seconds", () -> 25);
    }

    @Test
    void disabledDraftsCannotBeCalledEvenWithAdminCredentials() throws Exception {
        assertDraftUnavailable(login(ADMIN).token());
    }

    @Test
    void authenticatedDiscoveryDefaultsToDisabled() throws Exception {
        assertThat(settings.isEnabled()).isFalse();
        assertThat(settings.isRubricEnabled()).isFalse();
        assertThat("".equals(settings.getEndpoint())).as("provider endpoint is empty").isTrue();
        assertThat("".equals(settings.getApiKey())).as("provider credential is empty").isTrue();
        mockMvc.perform(get("/ai/capabilities")).andExpect(status().isUnauthorized());
        for (String account : new String[]{ADMIN, NORMAL}) {
            mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(login(account).token())))
                    .andExpect(status().isOk()).andExpect(header().exists("X-Request-Id"))
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.rubricDraft").value(false))
                    .andExpect(jsonPath("$.data.statisticsReport").value(false))
                    .andExpect(jsonPath("$.data.submissionReview").value(false));
        }
    }

    @ParameterizedTest(name = "AI enabled={0}, rubric enabled is the opposite")
    @ValueSource(booleans = {false, true})
    void eitherDisabledSwitchPreventsProviderCalls(boolean aiEnabled) throws Exception {
        var calls = new AtomicInteger();
        var provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.sendResponseHeaders(502, -1);
            }
        });
        provider.start();

        boolean previousEnabled = settings.isEnabled();
        boolean previousRubricEnabled = settings.isRubricEnabled();
        String previousEndpoint = settings.getEndpoint();
        String previousApiKey = settings.getApiKey();
        String previousModel = settings.getModel();
        long previousDailyTokens = settings.getDailyTokens();
        int previousRate = settings.getRequestsPerMinute();
        try {
            settings.setEndpoint("http://127.0.0.1:" + provider.getAddress().getPort() + "/chat/completions");
            settings.setApiKey("synthetic-switch-test-key");
            settings.setModel("deepseek-flash");
            settings.setDailyTokens(1_000_000);
            settings.setRequestsPerMinute(10);
            settings.setEnabled(true);
            settings.setRubricEnabled(true);
            assertThat(settings.available()).isTrue();

            settings.setEnabled(aiEnabled);
            settings.setRubricEnabled(!aiEnabled);

            String token = login(ADMIN).token();
            mockMvc.perform(get("/ai/capabilities").header("Authorization", bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.rubricDraft").value(false));
            assertDraftUnavailable(token);
            assertThat(calls.get()).isZero();
        } finally {
            settings.setEnabled(previousEnabled);
            settings.setRubricEnabled(previousRubricEnabled);
            settings.setEndpoint(previousEndpoint);
            settings.setApiKey(previousApiKey);
            settings.setModel(previousModel);
            settings.setDailyTokens(previousDailyTokens);
            settings.setRequestsPerMinute(previousRate);
            provider.stop(0);
        }
    }

    private void assertDraftUnavailable(String token) throws Exception {
        mockMvc.perform(post("/ai/scoring-standards/drafts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", bearer(token))
                        .header("Idempotency-Key", "disabled-" + UUID.randomUUID())
                        .content("{\"brief\":\"请为课程合成的电子游戏作业拟定一份打分标准和指标说明\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.data.errorCode").value("AI_UNAVAILABLE"));
    }
}
