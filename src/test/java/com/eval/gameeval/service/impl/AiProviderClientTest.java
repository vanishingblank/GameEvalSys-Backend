package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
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
    private final AiProperties settings = new AiProperties();
    private final ObjectMapper json = new ObjectMapper();
    private final AiProviderClient client = new AiProviderClient(json, settings);
    private HttpServer provider;

    @BeforeEach
    void start() throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        settings.setEndpoint("http://127.0.0.1:" + provider.getAddress().getPort() + "/chat");
        settings.setEnabled(true);
        settings.setRubricEnabled(true);
        settings.setModel("synthetic");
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
        settings.setEndpoint("https://example.invalid/chat");
        settings.setApiKey("");
        assertThat(settings.available()).isFalse();
    }

    @Test
    void unknownUsageRemainsUnknown() {
        reply(200, "{\"choices\":[{\"message\":{\"content\":\"draft\"}}]}");
        var result = client.send(request(), deadline(), this::unexpectedCancellation);
        assertThat(result.text()).isEqualTo("draft");
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"choices\":[{\"message\":{\"content\":\"draft\"}}],\"usage\":{},\"usage\":{\"prompt_tokens\":0,\"completion_tokens\":0}}",
            "{\"choices\":[{\"message\":{\"content\":\"draft\"}}]} {}"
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
        reply(200, "{\"choices\":[{\"message\":{\"content\":\"draft\"}}],\"usage\":" + usage + "}");
        var result = client.send(request(), deadline(), this::unexpectedCancellation);
        assertThat(result.text()).isEqualTo("draft");
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
    }

    @Test
    void slowResponseTimesOutAfterRequestStarted() {
        provider.createContext("/chat", exchange -> {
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
        String body = "{\"choices\":[{\"message\":{\"content\":\"draft\"}}]}";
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

    private byte[] request() { return client.request("strict", MARKER, json.createObjectNode(), false); }
    private long deadline() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(5); }
    private void reply(int status, String body) {
        provider.createContext("/chat", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(status, 0);
                exchange.getResponseBody().write(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
        provider.start();
    }
}
