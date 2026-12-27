package com.eval.gameeval.service.impl;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.mapper.UserMapper;
import com.eval.gameeval.security.CurrentUserContext;
import com.eval.gameeval.service.review.PeerReviewFacts;
import com.eval.gameeval.service.review.PeerReviewFacts.Fact;
import com.eval.gameeval.service.review.PeerReviewFacts.Snapshot;
import com.eval.gameeval.util.RedisToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class PeerReviewService {
    private static final int MIN_SAMPLES = 3;
    private static final String LIMIT = "本次包含已标记的评分，份数可能与排名有效样本不同。交分时未保存标准版本，无法核实指标是否可比。分差不能用于认定违规。";
    private static final String SYSTEM = """
            你是互评结束后协助教师核对评分的助手。根据给出的匿名组级事实，选一至三个最值得核对的事实键。
            优先选择反映评分差异和分布的依据。只返回形如 {"keys":["total-score-range"]} 的 JSON。
            不评价个人，不建议改分，不输出其他内容。
            """;

    private final AiProperties settings;
    private final CurrentUserContext context;
    private final RedisToken tokens;
    private final UserMapper users;
    private final JdbcTemplate db;
    private final PeerReviewFacts facts;
    private final AiGenerationService generation;
    private final AiRunLedger ledger;
    private final AiProviderClient provider;
    private final ObjectMapper json;

    public record PeerReviewGroup(String groupId, String groupName) {}
    public record PeerReviewBasis(String projectId, String groupId, String version, OffsetDateTime asOf,
                        Integer count, boolean eligible, String limitation) {}
    public record PeerReviewResult(String projectId, String groupId, String version, OffsetDateTime asOf,
                         int count, String limitation, List<Fact> points) {}

    private long teacher() {
        if (!settings.reviewAvailable()) throw AiException.unavailable();
        Long id = context.getCurrentUserId();
        var user = id == null ? null : users.selectById(id);
        if (user == null || !Boolean.TRUE.equals(user.getIsEnabled()) || Boolean.TRUE.equals(user.getIsDeleted())
                || !("admin".equals(user.getRole()) || "super_admin".equals(user.getRole()))) {
            throw BusinessException.forbidden("无权复核评分");
        }
        return id;
    }

    public List<PeerReviewGroup> groups(long project) {
        teacher();
        return db.query("""
                SELECT g.id, g.name FROM project p
                JOIN project_peer_roster pr ON pr.project_id=p.id
                JOIN project_group pg ON pg.project_id=p.id
                JOIN project_group_info g ON g.id=pg.group_info_id
                WHERE p.id=? AND p.is_deleted=0 AND p.is_enabled=1 AND g.is_deleted=0 ORDER BY g.id
                """, (row, i) -> new PeerReviewGroup(row.getString(1), row.getString(2)), project);
    }

    public PeerReviewBasis basis(long project, long group) {
        var snapshot = facts.read(teacher(), project, group);
        if (!snapshot.closed()) {
            // Even a changing opaque hash would reveal ongoing submissions.
            return new PeerReviewBasis(Long.toString(project), Long.toString(group), null, null, null, false, "评分截止后可复核");
        }
        boolean eligible = snapshot.count() >= MIN_SAMPLES;
        return new PeerReviewBasis(Long.toString(project), Long.toString(group), snapshot.version(), snapshot.asOf(),
                snapshot.count(), eligible, eligible ? LIMIT : "独立评分不足 " + MIN_SAMPLES + " 份，暂不生成总结");
    }

    public PeerReviewResult generate(long project, long group, String version, String key, String authorization) {
        long user = teacher();
        if (version == null || !version.matches("[0-9a-f]{64}") || !key.matches("[A-Za-z0-9._:-]{1,96}")) {
            throw BusinessException.badRequest("请重新查询评分依据并使用有效的请求标识");
        }
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw BusinessException.unauthorized("会话已失效");
        }
        String token = authorization.substring(7);
        return generation.withinDeadline(settings.getReviewTimeoutSeconds(), deadline -> {
            var source = current(user, token, project, group, version);
            return execute(user, token, project, group, source, key, deadline);
        });
    }

    private Snapshot current(long user, String token, long project, long group, String version) {
        if (!settings.reviewAvailable()) throw AiException.unavailable();
        if (!Long.valueOf(user).equals(tokens.getUserIdByToken(token))) {
            throw BusinessException.unauthorized("会话已失效");
        }
        Snapshot snapshot = facts.read(user, project, group);
        if (!snapshot.closed() || snapshot.count() < MIN_SAMPLES || !version.equals(snapshot.version())) {
            throw new BusinessException(409, "评分尚未截止、样本不足或依据已变更，请重新查询", false);
        }
        return snapshot;
    }

    private PeerReviewResult execute(long user, String token, long project, long group, Snapshot source,
                           String key, long deadline) {
        List<Fact> candidates = source.facts().stream().filter(f -> !f.key().equals("standard-limitation")).toList();
        int maxOutput = settings.getReviewMaxOutputTokens();
        byte[] body = request(candidates, maxOutput);
        long run;
        try {
            run = ledger.startReview(user, key, source.version(), deadline);
        } catch (DuplicateKeyException duplicate) {
            boolean same = source.version().equals(ledger.reviewFingerprint(user, key));
            throw new BusinessException(409, same ? "该请求已受理，复核结果不留存" : "请求标识已用于其他内容", false);
        }
        String error = "AI_UNAVAILABLE";
        try {
            long maxInput = body.length + 1024L;
            var charge = ledger.reserveReview(run, 1, user, maxInput + maxOutput, deadline);
            AiProviderClient.Result response;
            try {
                current(user, token, project, group, source.version());
            } catch (RuntimeException changed) {
                ledger.cancelUnsent(charge, cleanupDeadline());
                throw changed;
            }
            response = provider.send(body, deadline, () -> ledger.cancelUnsent(charge, cleanupDeadline()));
            if (response.inputTokens() == null || response.outputTokens() == null
                    || response.inputTokens() > maxInput || response.outputTokens() > maxOutput) {
                ledger.settle(charge, null, null, deadline);
                throw AiException.unavailable();
            }
            ledger.settle(charge, response.inputTokens(), response.outputTokens(), deadline);
            if (response.truncated()) throw AiException.truncated();
            if (response.text() == null) throw AiException.unavailable();
            List<Fact> points = select(response.text(), candidates);
            current(user, token, project, group, source.version());
            ledger.finish(run, null, deadline);
            error = null;
            return new PeerReviewResult(Long.toString(project), Long.toString(group), source.version(),
                    source.asOf(), source.count(), LIMIT, points);
        } catch (AiException failure) {
            error = failure.getErrorCode();
            throw failure;
        } catch (BusinessException stale) {
            error = "REVIEW_INVALIDATED";
            throw stale;
        } finally {
            if (error != null && !Thread.currentThread().isInterrupted()) ledger.finish(run, error, cleanupDeadline());
        }
    }

    private byte[] request(List<Fact> candidates, int maxOutput) {
        var schema = json.createObjectNode().put("type", "object").put("additionalProperties", false);
        schema.putArray("required").add("keys");
        schema.putObject("properties").putObject("keys").put("type", "array").put("minItems", 1)
                .put("maxItems", 3).put("uniqueItems", true).putObject("items").put("type", "string")
                .set("enum", json.valueToTree(candidates.stream().map(Fact::key).toList()));
        return provider.encode(SYSTEM, json.valueToTree(Map.of("facts", candidates)).toString(), schema, "peer_score_review_v1", maxOutput);
    }

    // Do not render model prose, scores, or references from outside this frozen group.
    private List<Fact> select(String text, List<Fact> candidates) {
        try {
            JsonNode reply = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(text);
            JsonNode keys = reply.path("keys");
            if (!reply.isObject() || reply.size() != 1 || !keys.isArray() || keys.isEmpty() || keys.size() > 3) {
                throw AiException.invalidReview();
            }
            List<Fact> points = new ArrayList<>();
            for (JsonNode key : keys) {
                Fact point = candidates.stream().filter(f -> f.key().equals(key.textValue())).findFirst()
                        .orElseThrow(AiException::invalidReview);
                if (points.contains(point)) throw AiException.invalidReview();
                points.add(point);
            }
            return List.copyOf(points);
        } catch (IOException invalid) {
            throw AiException.invalidReview();
        }
    }

    private static long cleanupDeadline() {
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
    }
}
