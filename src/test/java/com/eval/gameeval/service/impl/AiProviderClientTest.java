package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.integration.ai.LoopbackDeepSeek;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class AiProviderClientTest {
    private static final String MARKER = "synthetic-provider-marker";
    private final AiProperties settings = new LoopbackDeepSeek.Settings();
    private final ObjectMapper json = new ObjectMapper();
    private final AiProviderClient client = new AiProviderClient(json, settings);
    private HttpServer provider;

    @BeforeEach
    void start() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        settings.setEndpoint("http://127.0.0.1:" + provider.getAddress().getPort() + "/chat/completions");
        settings.setEnabled(true);
        settings.setRubricEnabled(true);
        settings.setModel("deepseek-flash");
        settings.setApiKey(MARKER);
        settings.setDailyTokens(100000);
        settings.setRequestsPerMinute(5);
    }

    @AfterEach
    void stop() { provider.stop(0); }

    @Test
    void rejectMissingBudgetCredentialsOrRemoteCleartext() {
        assertThat(settings.available()).isTrue();
        settings.setDailyTokens(0);
        assertThat(settings.available()).isFalse();
        settings.setDailyTokens(100);
        settings.setEndpoint("http://example.invalid/chat");
        assertThat(settings.available()).isFalse();
        settings.setEndpoint("http://127.0.0.1:" + provider.getAddress().getPort() + "/chat/completions");
        assertThat(settings.available()).isTrue();
        settings.setApiKey("");
        assertThat(settings.available()).isFalse();
    }

    @Test
    void onlyOfficialDeepSeekConfigurationEnablesBothFeatures() {
        var production = new AiProperties();
        production.setEnabled(true);
        production.setRubricEnabled(true);
        production.setReportEnabled(true);
        production.setDailyTokens(10000);
        production.setReportDailyTokens(10000);
        production.setRequestsPerMinute(5);
        production.setApiKey(MARKER);
        production.setEndpoint("https://api.deepseek.com/chat/completions");
        production.setModel("deepseek-flash");
        assertThat(production.getProvider()).isEqualTo("deepseek");
        assertThat(production.available() && production.reportAvailable()).isTrue();
        production.setModel("deepseek-v4-pro");
        assertThat(production.available() && production.reportAvailable()).isTrue();
        production.setProvider("openai-compatible");
        assertThat(production.available() || production.reportAvailable()).isFalse();
        production.setProvider("deepseek");
        production.setModel("another-model");
        assertThat(production.available() || production.reportAvailable()).isFalse();
        production.setModel("deepseek-flash");
        for (String endpoint : java.util.List.of("", "http://127.0.0.1:9000/chat/completions",
                "http://api.deepseek.com/chat/completions", "https://api.deepseek.com.example.invalid/chat/completions",
                "https://api.deepseek.com@other.invalid/chat/completions", "https://api.deepseek.com:444/chat/completions",
                "https://api.deepseek.com/chat/completions?redirect=1", "https://api.deepseek.com/other")) {
            production.setEndpoint(endpoint);
            assertThat(production.available() || production.reportAvailable()).as(endpoint).isFalse();
        }
    }

    @Test
    void explicitlyAllowedOpenAiCompatibleEndpointAndModelRequireExactMatch() {
        var custom = new AiProperties();
        custom.setEnabled(true);
        custom.setRubricEnabled(true);
        custom.setDailyTokens(10000);
        custom.setRequestsPerMinute(5);
        custom.setApiKey(MARKER);
        String endpoint = "http://192.168.10.20:3425/v1/chat/completions";
        String model = "opencode-go/deepseek-v4.1-flash";
        custom.setEndpoint(endpoint);
        custom.setModel(model);
        assertThat(custom.available()).as("custom endpoint/model need explicit allowlists").isFalse();

        custom.setAllowedEndpoints("http://192.168.10.20:3425/v1/chat/completions, https://gateway.example/v1/chat/completions");
        assertThat(custom.available()).as("model still not allowed").isFalse();
        custom.setAllowedEndpoints(" " + endpoint + ",https://gateway.example/v1/chat/completions");
        custom.setAllowedModels("deepseek-v4-pro, " + model);
        assertThat(custom.available()).isTrue();
        assertThat(custom.chatEndpoint()).hasToString(endpoint);

        custom.setAllowedEndpoints(endpoint);
        for (String other : java.util.List.of(
                "http://192.168.10.20:3426/v1/chat/completions",
                "http://192.168.10.20:3425/v1/models",
                endpoint + "/")) {
            custom.setEndpoint(other);
            assertThat(custom.available()).as("not listed: " + other).isFalse();
        }
        // 即使运维把不安全地址写进白名单，也不能绕过 URI 校验。
        for (String unsafe : java.util.List.of(
                endpoint + "?redirect=1",
                endpoint + "#frag",
                "http://user:pass@192.168.10.20:3425/v1/chat/completions",
                "ftp://192.168.10.20:3425/v1/chat/completions",
                "not a url")) {
            custom.setAllowedEndpoints(unsafe);
            custom.setEndpoint(unsafe);
            assertThat(custom.available()).as("unsafe: " + unsafe).isFalse();
        }

        custom.setAllowedEndpoints("https://gateway.example/v1/chat/completions");
        custom.setEndpoint("https://gateway.example/v1/chat/completions");
        custom.setAllowedModels("another-model");
        custom.setModel("another-model");
        assertThat(custom.available()).isTrue();
        assertThat(custom.chatEndpoint()).hasToString("https://gateway.example/v1/chat/completions");
    }

    @Test
    void jsonModeKeepsSchemaInSystemMessageForFirstCallAndRepair() throws Exception {
        settings.setModel("deepseek-flash");
        var schema = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        for (boolean repair : new boolean[]{false, true}) {
            var body = json.readTree(client.request("生成草稿", "合成输入", schema, repair, settings.getMaxOutputTokens()));
            assertThat(body.at("/response_format/type").asText()).isEqualTo("json_object");
            assertThat(body.path("response_format").size()).isOne();
            assertThat(body.at("/thinking/type").asText()).isEqualTo("disabled");
            assertThat(body.path("stream").isBoolean() && !body.path("stream").booleanValue()).isTrue();
            assertThat(body.path("model").asText()).isEqualTo("deepseek-flash");
            assertThat(body.path("max_tokens").asInt()).isEqualTo(settings.getMaxOutputTokens());
            assertThat(body.at("/messages/0/content").asText()).contains("JSON", schema.toString())
                    .doesNotContain("合成输入", MARKER);
            assertThat(body.at("/messages/1/content").asText()).isEqualTo("合成输入");
            assertThat(body.at("/messages/0/content").asText().contains("校验失败")).isEqualTo(repair);
        }
    }

    @Test
    void incompatibleProviderNeverReceivesCredentialsEvenOnDirectDispatch() {
        var sent = new AtomicInteger();
        provider.createContext("/", exchange -> {
            try (exchange) {
                sent.incrementAndGet();
                exchange.sendResponseHeaders(400, -1);
            }
        });
        provider.start();
        byte[] body = request();
        settings.setProvider("openai-compatible");
        var cancelled = new AtomicInteger();
        assertThatThrownBy(() -> client.send(body, deadline(), cancelled::incrementAndGet))
                .isInstanceOf(AiException.class).extracting("status").isEqualTo(503);
        assertThat(sent.get()).isZero();
        assertThat(cancelled.get()).isOne();
    }

    @Test
    void unknownUsageRemainsUnknown() {
        reply(200, "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"draft\"}}]}");
        var result = client.send(request(), deadline(), this::unexpectedCancellation);
        assertThat(result.text()).isEqualTo("draft");
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"draft\"}}],\"usage\":{},\"usage\":{\"prompt_tokens\":0,\"completion_tokens\":0}}",
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"draft\"}}]} {}"
    })
    void refusesAmbiguousUpstreamEnvelope(String response) {
        reply(200, response);
        assertThatThrownBy(() -> client.send(request(), deadline(), this::unexpectedCancellation))
                .isInstanceOf(AiException.class).hasNoCause().extracting("status").isEqualTo(503);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"prompt_tokens\":0,\"completion_tokens\":0}",
            "{\"prompt_tokens\":5,\"completion_tokens\":0}",
            "{\"prompt_tokens\":5,\"completion_tokens\":2,\"total_tokens\":10}"
    })
    void treatsImpossibleUsageAsUnknown(String usage) {
        reply(200, "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"draft\"}}],\"usage\":" + usage + "}");
        var result = client.send(request(), deadline(), this::unexpectedCancellation);
        assertThat(result.text()).isEqualTo("draft");
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"message\":{\"content\":\"draft\"}}",
            "{\"finish_reason\":\"stop\",\"message\":{\"content\":\"   \",\"reasoning_content\":\"private\"}}",
            "{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}"
    })
    void incompleteDeepSeekChoicesCannotBeDeliveredButUsageStillCounts(String choice) {
        reply(200, "{\"choices\":[" + choice + "],\"usage\":{\"prompt_tokens\":6,\"completion_tokens\":3,"
                + "\"prompt_cache_hit_tokens\":4,\"prompt_cache_miss_tokens\":2,\"total_tokens\":9}}");
        var result = client.send(request(), deadline(), this::unexpectedCancellation);
        assertThat(result.text()).isNull();
        assertThat(result.inputTokens()).isEqualTo(6L);
        assertThat(result.outputTokens()).isEqualTo(3L);
    }

    @Test
    void slowResponseTimesOutAfterRequestStarted() {
        provider.createContext("/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                Thread.sleep(1200);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        provider.start();
        assertThatThrownBy(() -> client.send(request(), System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(450), this::unexpectedCancellation))
                .isInstanceOf(AiException.class).extracting("errorCode").isEqualTo("AI_TIMEOUT");
    }

    @Test
    void upstreamErrorsAreSanitized(CapturedOutput output) {
        reply(500, MARKER);
        assertThatThrownBy(() -> client.send(request(), deadline(), this::unexpectedCancellation))
                .isInstanceOf(AiException.class).hasNoCause().hasMessageNotContaining(MARKER)
                .extracting("status").isEqualTo(503);
        assertThat(output.getAll()).doesNotContain(MARKER);
    }

    @ParameterizedTest
    @ValueSource(ints = {262144, 262145})
    void enforcesChunkedResponseLimit(int bytes) {
        String body = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"draft\"}}]}";
        reply(200, body + " ".repeat(bytes - body.length()));
        if (bytes == 262144) {
            assertThat(client.send(request(), deadline(), this::unexpectedCancellation).text()).isEqualTo("draft");
        } else {
            assertThatThrownBy(() -> client.send(request(), deadline(), this::unexpectedCancellation))
                    .isInstanceOf(AiException.class).extracting("status").isEqualTo(503);
        }
    }

    @Test
    void quotaAndExpiredDeadline() {
        reply(429, MARKER);
        assertThatThrownBy(() -> client.send(request(), deadline(), this::unexpectedCancellation))
                .isInstanceOf(AiException.class).extracting("status").isEqualTo(429);
        var cancellations = new AtomicInteger();
        assertThatThrownBy(() -> client.send(request(), System.nanoTime() - 1, cancellations::incrementAndGet))
                .isInstanceOf(AiException.class).extracting("errorCode").isEqualTo("AI_TIMEOUT");
        assertThat(cancellations.get()).isEqualTo(1);
    }

    private void unexpectedCancellation() {
        fail("Must not refund a dispatched request");
    }

    private byte[] request() { return client.request("strict", MARKER, json.createObjectNode(), false, settings.getMaxOutputTokens()); }
    private long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(5); }
    private void reply(int status, String body) {
        provider.createContext("/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(status, 0);
                exchange.getResponseBody().write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        provider.start();
    }
}
