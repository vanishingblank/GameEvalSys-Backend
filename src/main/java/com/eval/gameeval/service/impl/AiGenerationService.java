package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.security.CurrentUserContext;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.LongFunction;

@Service
@RequiredArgsConstructor
public class AiGenerationService {
    private final AiRunLedger ledger;
    private final AiProviderClient provider;
    private final AiProperties settings;
    private final CurrentUserContext context;
    private final UserMapper users;

    // A JDBC pool checkout happens before @Transactional code can inspect its deadline.
    // Bound the synchronous caller as well. Never queue paid work for a later request.
    private final ThreadPoolExecutor calls = new ThreadPoolExecutor(0, 20, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), new CustomizableThreadFactory("ai-rubric-"));

    @PreDestroy
    void close() {
        calls.shutdownNow();
    }

    public record Generated<T>(String generationId, T value) {}
    public record Capabilities(boolean rubricDraft, boolean statisticsReport, boolean submissionReview,
                               Integer requestsPerMinute, Integer maxOutputTokens,
                               Integer rubricBriefMaxChars, boolean rubricAsync) {}

    public Capabilities capabilities() {
        boolean allow = (settings.available() || settings.reportAvailable() || settings.reviewAvailable()) && authorized(context.getCurrentUserId());
        return new Capabilities(allow && settings.available(), allow && settings.reportAvailable(),
                allow && settings.reviewAvailable(),
                allow ? settings.getRequestsPerMinute() : null,
                allow ? settings.getMaxOutputTokens() : null,
                allow && settings.available() ? settings.getRubricBriefMaxChars() : null,
                allow && settings.available());
    }

    private boolean authorized(Long id) {
        User user = id == null ? null : users.selectById(id);
        return user != null && Boolean.TRUE.equals(user.getIsEnabled())
                && ("admin".equals(user.getRole()) || "super_admin".equals(user.getRole()));
    }

    void checkAccess(Long id) {
        if (!authorized(id)) throw BusinessException.forbidden("无权生成评分标准");
        if (!settings.available()) throw AiException.unavailable();
    }

    long draftUser() {
        Long user = context.getCurrentUserId();
        // Only capture the authenticated principal here. execute() rechecks the role within the deadline.
        if (user == null) throw BusinessException.forbidden("无权生成评分标准");
        return user;
    }

    <T> Generated<T> generate(long user, String key, String operation, String input, String instructions,
                                     JsonNode schema, Function<String,T> validate) {
        return withinDeadline(settings.getTimeoutSeconds(), deadline -> execute(user, key, operation, input, instructions, schema, validate, deadline));
    }

    <T> T withinDeadline(int seconds, LongFunction<T> operation) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        // Keep 100 ms inside the request budget for transaction cleanup and returning the error.
        long workDeadline = deadline - TimeUnit.MILLISECONDS.toNanos(100);
        Future<T> task;
        try {
            task = calls.submit(() -> operation.apply(workDeadline));
        } catch (RejectedExecutionException busy) {
            throw AiException.unavailable();
        }
        try {
            return task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException exceeded) {
            task.cancel(true);
            throw AiException.timeout();
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw AiException.unavailable();
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof AiException ai) throw ai;
            if (cause instanceof BusinessException business) throw business;
            if (cause instanceof Error error) throw error;
            // Never expose provider bodies or database errors, and never advertise an automatic retry.
            throw ledgerFailure(workDeadline);
        }
    }

    private static AiException ledgerFailure(long deadline) {
        // A driver timeout can close the connection and mask the initial error during rollback.
        return deadline - System.nanoTime() <= 0 ? AiException.timeout() : AiException.unavailable();
    }

    // After a timeout allow only bounded bookkeeping, never another provider call.
    private static long cleanupDeadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
    }

    private <T> Generated<T> execute(Long user, String key, String operation, String input, String instructions,
                                    JsonNode schema, Function<String,T> validate, long deadline) {
        checkAccess(user);
        String hash = AiRunLedger.digest(AiRunLedger.PROMPT_VERSION + "\n" + AiRunLedger.SCHEMA_VERSION
                + "\n" + operation + "\n" + input);
        long id;
        try {
            id = ledger.start(user, key, hash, deadline);
        } catch (DuplicateKeyException ex) {
            boolean replay = hash.equals(ledger.fingerprint(user, key));
            throw new BusinessException(409, replay ? "该请求已受理，草稿不留存。如需重新生成请重新确认"
                    : "请求标识已用于其他内容，请重新发起", false);
        }

        String error = "AI_UNAVAILABLE";
        try {
            int hardLimit = settings.getMaxOutputTokens();
            for (int attempt = 1; attempt <= 2; attempt++) {
                checkAccess(user);
                hardLimit = Math.min(hardLimit, settings.getMaxOutputTokens());
                int outputLimit = AiProviderClient.outputLimit(hardLimit, attempt);
                byte[] body = provider.request(instructions, input, schema, attempt == 2, outputLimit);
                if (deadline - System.nanoTime() <= 0) throw AiException.timeout();
                // One input token per UTF-8 byte, plus framing overhead and the configured completion cap.
                long ceiling = body.length + 1024L + outputLimit;
                var call = ledger.reserve(id, attempt, user, ceiling, deadline);
                var result = provider.send(body, deadline, () -> ledger.cancelUnsent(call, cleanupDeadline()));
                if (result.inputTokens() != null && (result.inputTokens() > body.length + 1024L
                        || result.outputTokens() > outputLimit)) {
                    ledger.settle(call, null, null, deadline);
                    throw AiException.unavailable();
                }
                ledger.settle(call, result.inputTokens(), result.outputTokens(), deadline);
                if (result.truncated() && result.inputTokens() != null) {
                    if (attempt == 1 && hardLimit > outputLimit && settings.getMaxOutputTokens() > outputLimit) continue;
                    throw AiException.truncated();
                }
                String text = result.requireText();
                T draft;
                try {
                    draft = validate.apply(text);
                } catch (IllegalArgumentException invalid) {
                    if (result.inputTokens() == null) throw AiException.invalidOutput();
                    continue;
                }
                checkAccess(user);
                ledger.finish(id, null, deadline);
                error = null;
                return new Generated<>(Long.toString(id), draft);
            }
            throw AiException.invalidOutput();
        } catch (AiException ex) {
            error = ex.auditCode();
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            AiException failure = ledgerFailure(deadline);
            error = failure.getErrorCode();
            throw failure;
        } finally {
            // A pool checkout interrupted at the caller deadline must not start another checkout.
            // The existing lease expires any unresolved reservation without a second dispatch.
            if (error != null && !Thread.currentThread().isInterrupted()) {
                ledger.finish(id, error, cleanupDeadline());
            }
        }
    }
}
