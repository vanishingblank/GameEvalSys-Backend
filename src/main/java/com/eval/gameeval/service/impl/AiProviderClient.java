package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.AiException.ProviderFailure;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

@Component
@RequiredArgsConstructor
public class AiProviderClient {
    private static final int MAX_BYTES = 256 * 1024;
    private final ObjectMapper json;
    private final AiProperties settings;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    record Result(String text, Long inputTokens, Long outputTokens, ProviderFailure failure) {
        // The caller settles usage before checking whether the content can be delivered.
        boolean truncated() {
            return failure == ProviderFailure.AI_OUTPUT_TRUNCATED;
        }

        String requireText() {
            if (failure != null) throw AiException.unavailable(failure);
            return text;
        }
    }

    // The second call shares the original deadline and must never exceed the configured ceiling.
    static int outputLimit(int ceiling, int attempt) {
        return attempt == 1 ? Math.min(4096, ceiling) : ceiling;
    }

    byte[] request(String instructions, String input, JsonNode schema, boolean repair, int limit) {
        String system = repair ? instructions + "\n校验失败：请重新检查完整 JSON 结构、总分、分档连续性及名称唯一性。" : instructions;
        return encode(system, input, schema, AiRunLedger.SCHEMA_VERSION, limit);
    }

    byte[] encode(String system, String input, JsonNode schema, String schemaName, int limit) {
        // DeepSeek JSON mode constrains syntax only. Local validators enforce the full contract.
        String instructions = system + "\n只输出一个符合以下 JSON Schema 的 JSON 对象，不要解释或使用代码块。"
                + "\n" + schemaName + "\n" + schema;
        try {
            return json.writeValueAsBytes(Map.of(
                    "model", settings.getModel(), "max_tokens", limit,
                    "stream", false, "thinking", Map.of("type", "disabled"),
                    "response_format", Map.of("type", "json_object"), "messages", List.of(
                            Map.of("role", "system", "content", instructions),
                            Map.of("role", "user", "content", input))));
        } catch (IOException ex) {
            throw AiException.unavailable();
        }
    }

    Result send(byte[] body, long deadline, Runnable cancelUnsent) {
        CompletableFuture<HttpResponse<byte[]>> future;
        try {
            future = dispatch(body, deadline);
        } catch (RuntimeException notSubmitted) {
            cancelUnsent.run();
            if (notSubmitted instanceof AiException ai) throw ai;
            throw AiException.unavailable();
        }
        return read(future, deadline);
    }

    private CompletableFuture<HttpResponse<byte[]>> dispatch(byte[] body, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw AiException.timeout();
        if (!settings.available() && !settings.reportAvailable() && !settings.reviewAvailable()
                && !settings.submissionAvailable()) throw AiException.unavailable();
        HttpRequest request = HttpRequest.newBuilder(settings.chatEndpoint())
                .header("Authorization", "Bearer " + settings.getApiKey())
                .header("Content-Type", "application/json")
                .timeout(Duration.ofNanos(remaining))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        if (deadline - System.nanoTime() <= 0) throw AiException.timeout();
        return client.sendAsync(request, info -> new LimitedBody());
    }

    Result read(CompletableFuture<HttpResponse<byte[]>> future, long deadline) {
        try {
            var response = future.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            return decode(response.statusCode(), response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw AiException.unavailable();
        } catch (TimeoutException ex) {
            throw AiException.timeout();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof java.net.http.HttpTimeoutException) throw AiException.timeout();
            // Upstream exceptions can contain credentials or request/response bodies.
            throw AiException.unavailable(e.getCause() instanceof ResponseTooLarge
                    ? ProviderFailure.AI_RESPONSE_TOO_LARGE : ProviderFailure.AI_PROVIDER_IO);
        } finally {
            future.cancel(true);
        }
    }

    Result decode(int status, byte[] body) {
        if (status == 408 || status == 504) throw AiException.timeout();
        if (status == 429) throw AiException.quota();
        if (status != 200) throw AiException.upstreamHttp(status);
        JsonNode result;
        try {
            result = json.readerFor(JsonNode.class)
                    .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(body);
        } catch (IOException invalid) {
            throw AiException.unavailable(ProviderFailure.AI_RESPONSE_INVALID);
        }
        JsonNode content = result.at("/choices/0/message/content");
        ProviderFailure failure = rejection(result, content);
        String text = failure == null ? content.textValue() : null;
        JsonNode usage = result.path("usage");
        Long input = tokens(usage.path("prompt_tokens"));
        Long output = tokens(usage.path("completion_tokens"));
        // A nonempty prompt cannot cost zero tokens. Keep the reservation for ambiguous usage.
        if (input == null || input == 0 || output == null || output == 0
                || (usage.has("total_tokens") && !Long.valueOf(input + output).equals(tokens(usage.path("total_tokens"))))) {
            return new Result(text, null, null, failure);
        }
        return new Result(text, input, output, failure);
    }

    private static ProviderFailure rejection(JsonNode result, JsonNode content) {
        if (result.hasNonNull("error")) return ProviderFailure.AI_PROVIDER_ERROR;
        JsonNode choices = result.path("choices");
        if (!choices.isArray() || choices.isEmpty()) return ProviderFailure.AI_NO_CHOICE;
        if (choices.size() != 1) return ProviderFailure.AI_MULTIPLE_CHOICES;
        JsonNode choice = choices.get(0);
        String finish = choice.path("finish_reason").textValue();
        if ("content_filter".equals(finish) || choice.path("message").hasNonNull("refusal")) {
            return ProviderFailure.AI_OUTPUT_REFUSED;
        }
        if ("length".equals(finish)) return ProviderFailure.AI_OUTPUT_TRUNCATED;
        if (finish == null || finish.isBlank()) return ProviderFailure.AI_FINISH_MISSING;
        if (!"stop".equals(finish)) return ProviderFailure.AI_FINISH_UNEXPECTED;
        if (content.isMissingNode() || content.isNull()) return ProviderFailure.AI_OUTPUT_EMPTY;
        if (!content.isTextual()) return ProviderFailure.AI_CONTENT_FORMAT;
        return content.textValue().isBlank() ? ProviderFailure.AI_OUTPUT_EMPTY : null;
    }

    private static final class ResponseTooLarge extends IOException {}

    private static Long tokens(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.longValue() >= 0 ? node.longValue() : null;
    }

    // Enforce the bound while reading, even with a chunked response and no Content-Length.
    static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long remaining = MAX_BYTES;

        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }
        public void onSubscribe(Flow.Subscription s) { subscription = s; delegate.onSubscribe(s); }
        public void onError(Throwable t) { delegate.onError(t); }
        public void onComplete() { delegate.onComplete(); }
        public void onNext(List<ByteBuffer> chunks) {
            for (ByteBuffer chunk : chunks) {
                remaining -= chunk.remaining();
                if (remaining < 0) {
                    delegate.onError(new ResponseTooLarge());
                    subscription.cancel();
                    return;
                }
            }
            delegate.onNext(chunks);
        }
    }
}
