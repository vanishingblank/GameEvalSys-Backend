package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AiProviderResponseTest {
    private final AiProviderClient client = new AiProviderClient(new ObjectMapper(), new AiProperties());

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "length | AI_OUTPUT_TRUNCATED",
            "content_filter | AI_OUTPUT_REFUSED",
            "stop | AI_OUTPUT_EMPTY",
            "private-marker | AI_FINISH_UNEXPECTED"
    })
    void identifiesWhyAnEmptyAnswerWasRejectedWithoutExposingProviderData(String finish, String code) {
        var result = decode("""
                {"choices":[{"finish_reason":"%s","message":{"content":"","reasoning_content":"private-marker"}}],
                 "usage":{"prompt_tokens":40,"completion_tokens":4096,"total_tokens":4136}}
                """.formatted(finish));
        assertThat(result.text()).isNull();
        assertThat(result.inputTokens()).isEqualTo(40);
        assertThat(result.outputTokens()).isEqualTo(4096);
        assertUnavailable(assertThrows(AiException.class, result::requireText), code);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":\"partial\"}}]} | AI_OUTPUT_TRUNCATED",
            "{\"choices\":[{\"message\":{\"content\":\"private-marker\"}}]} | AI_FINISH_MISSING",
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"refusal\":\"private-marker\",\"content\":\"no\"}}]} | AI_OUTPUT_REFUSED",
            "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":[]}}]} | AI_CONTENT_FORMAT",
            "{\"error\":{\"message\":\"private-marker\"}} | AI_PROVIDER_ERROR",
            "{\"choices\":[]} | AI_NO_CHOICE",
            "{\"choices\":[{},{}]} | AI_MULTIPLE_CHOICES"
    })
    void rejectedEnvelopesRemainUnusableWithUnknownUsage(String envelope, String code) {
        var result = decode(envelope);
        assertThat(result.text()).isNull();
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
        assertUnavailable(assertThrows(AiException.class, result::requireText), code);
    }

    @Test
    void distinguishesBadEnvelopeAndHttpStatusFromAnEmptyCompletion() {
        for (String malformed : new String[]{"private-marker", "{} {}", "{\"choices\":[],\"choices\":[]}"}) {
            assertUnavailable(assertThrows(AiException.class, () -> decode(malformed)), "AI_RESPONSE_INVALID");
        }
        assertUnavailable(assertThrows(AiException.class, () -> client.decode(502, new byte[0])), "AI_HTTP_502");
    }

    @ParameterizedTest
    @CsvSource({"408,503,AI_TIMEOUT", "504,503,AI_TIMEOUT", "429,429,AI_QUOTA_EXCEEDED"})
    void keepsTimeoutAndQuotaCodes(int upstream, int status, String code) {
        var error = assertThrows(AiException.class, () -> client.decode(upstream, new byte[0]));
        assertThat(error.getStatus()).isEqualTo(status);
        assertThat(error.getErrorCode()).isEqualTo(code);
        assertThat(error.auditCode()).isEqualTo(code);
    }

    @Test
    void distinguishesOversizedChunkedBodyFromAnInterruptedTransfer() throws Exception {
        assertThat(receiveChunks(262144).get(1, TimeUnit.SECONDS)).hasSize(262144);
        var overflow = assertThrows(ExecutionException.class, () -> receiveChunks(262145).get(1, TimeUnit.SECONDS));
        assertUnavailable(readFailure(overflow.getCause()), "AI_RESPONSE_TOO_LARGE");
        assertUnavailable(readFailure(new IOException("private-marker")), "AI_PROVIDER_IO");
    }

    private CompletableFuture<byte[]> receiveChunks(int bytes) {
        var subscriber = new AiProviderClient.LimitedBody();
        try (var stream = new SubmissionPublisher<List<ByteBuffer>>(Runnable::run, 2)) {
            stream.subscribe(subscriber);
            stream.submit(List.of(ByteBuffer.allocate(262143)));
            stream.submit(List.of(ByteBuffer.allocate(bytes - 262143)));
        }
        return subscriber.getBody().toCompletableFuture();
    }

    private AiException readFailure(Throwable cause) {
        return assertThrows(AiException.class, () -> client.read(
                CompletableFuture.failedFuture(cause), System.nanoTime() + TimeUnit.SECONDS.toNanos(1)));
    }

    @Test
    void acceptsOnlyCompletedContentAndKeepsAmbiguousUsageUnknown() {
        var result = decode("""
                {"choices":[{"finish_reason":"stop","message":{"content":"draft"}}],
                 "usage":{"prompt_tokens":40,"completion_tokens":10,"total_tokens":49}}
                """);
        assertThat(result.requireText()).isEqualTo("draft");
        assertThat(result.inputTokens()).isNull();
        assertThat(result.outputTokens()).isNull();
    }

    private AiProviderClient.Result decode(String envelope) {
        return client.decode(200, envelope.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertUnavailable(AiException error, String expected) {
        assertThat(error.getStatus()).isEqualTo(503);
        assertThat(error.getErrorCode()).isEqualTo("AI_UNAVAILABLE");
        assertThat(error.auditCode()).isEqualTo(expected);
        assertThat(error).hasNoCause().hasMessageNotContaining("private-marker");
    }
}
