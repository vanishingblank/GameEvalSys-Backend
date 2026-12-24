package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.models.entity.User;
import com.eval.gameeval.security.CurrentUserContext;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionException;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class AiGenerationService {
    private final AiRunLedger ledger;
    private final AiProviderClient provider;
    private final AiProperties settings;
    private final CurrentUserContext context;
    private final UserMapper users;

    public record Generated<T>(String generationId, T value) {}
    public record Capabilities(boolean rubricDraft, boolean statisticsReport, boolean submissionReview,
                               Integer requestsPerMinute, Integer maxOutputTokens) {}

    public Capabilities capabilities() {
        boolean allow = settings.available() && authorized(context.getCurrentUserId());
        return new Capabilities(allow, false, false, allow ? settings.getRequestsPerMinute() : null,
                allow ? settings.getMaxOutputTokens() : null);
    }

    private boolean authorized(Long id) {
        User user = id == null ? null : users.selectById(id);
        return user != null && Boolean.TRUE.equals(user.getIsEnabled())
                && ("admin".equals(user.getRole()) || "super_admin".equals(user.getRole()));
    }

    private void checkAccess(Long id) {
        if (!authorized(id)) throw BusinessException.forbidden("无权生成评分标准");
        if (!settings.available()) throw AiException.unavailable();
    }

    public <T> Generated<T> generate(String key, String operation, String input, String instructions,
                                     JsonNode schema, Function<String,T> validate) {
        try {
            return execute(key, operation, input, instructions, schema, validate);
        } catch (DataAccessException | TransactionException failure) {
            // The model may have been billed. Never offer an automatic retry after a ledger failure.
            throw AiException.unavailable();
        }
    }

    private <T> Generated<T> execute(String key, String operation, String input, String instructions,
                                    JsonNode schema, Function<String,T> validate) {
        Long user = context.getCurrentUserId();
        checkAccess(user);
        String hash = AiRunLedger.digest(AiRunLedger.PROMPT_VERSION + "\n" + AiRunLedger.SCHEMA_VERSION
                + "\n" + operation + "\n" + input);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(settings.getTimeoutSeconds());
        long id;
        try {
            id = ledger.start(user, key, hash);
        } catch (DuplicateKeyException ex) {
            boolean replay = hash.equals(ledger.fingerprint(user, key));
            throw new BusinessException(409, replay ? "该请求已受理，草稿不留存。如需重新生成请重新确认"
                    : "请求标识已用于其他内容，请重新发起", false);
        }

        String error = "AI_UNAVAILABLE";
        try {
            for (int attempt = 1; attempt <= 2; attempt++) {
                checkAccess(user);
                byte[] body = provider.request(instructions, input, schema, attempt == 2);
                if (System.nanoTime() >= deadline) throw AiException.timeout();
                // One input token per UTF-8 byte, plus framing overhead and the configured completion cap.
                long ceiling = body.length + 1024L + settings.getMaxOutputTokens();
                var call = ledger.reserve(id, attempt, user, ceiling);
                AiProviderClient.Result result = null;
                try {
                    result = provider.send(body, deadline);
                } finally {
                    ledger.settle(call, result == null ? null : result.inputTokens(),
                            result == null ? null : result.outputTokens());
                }
                if (result.text() == null) continue;
                T draft;
                try {
                    draft = validate.apply(result.text());
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
                checkAccess(user);
                error = null;
                return new Generated<>(Long.toString(id), draft);
            }
            throw AiException.invalidOutput();
        } catch (AiException ex) {
            error = ex.getErrorCode();
            throw ex;
        } finally {
            ledger.finish(id, error);
        }
    }
}
