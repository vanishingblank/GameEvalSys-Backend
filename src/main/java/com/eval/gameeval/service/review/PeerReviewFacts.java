package com.eval.gameeval.service.review;

import com.eval.gameeval.exception.BusinessException;
import com.eval.gameeval.service.ScoringClock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

@Service
public class PeerReviewFacts {
    private final JdbcTemplate db;
    private final ScoringClock clock;

    public PeerReviewFacts(JdbcTemplate db, ScoringClock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Snapshot read(long userId, long projectId, long groupId) {
        List<String> roles = db.query("""
                SELECT role FROM sys_user WHERE id=? AND is_deleted=0 AND is_enabled=1
                """, (row, index) -> row.getString(1), userId);
        if (roles.stream().noneMatch(role -> "admin".equals(role) || "super_admin".equals(role))) {
            throw BusinessException.forbidden("没有权限读取互评复核依据");
        }

        var asOf = clock.now();
        var digest = sha256();
        hashFields(digest, "peer-review-facts-v1", Long.toString(projectId), Long.toString(groupId));
        var projects = db.query("""
                SELECT p.standard_id, p.end_date, p.start_date, p.status, pr.revision
                  FROM project p
                  JOIN project_peer_roster pr ON pr.project_id=p.id
                  JOIN project_group pg ON pg.project_id=p.id
                  JOIN project_group_info g ON g.id=pg.group_info_id
                 WHERE p.id=? AND g.id=? AND p.is_enabled=1 AND p.is_deleted=0 AND g.is_deleted=0
                """, (row, index) -> {
            hashRow(digest, row);
            return new Scope(row.getLong("standard_id"), row.getObject("end_date", LocalDateTime.class));
        }, projectId, groupId);
        if (projects.isEmpty()) {
            throw BusinessException.notFound("互评项目或小组不存在");
        }
        var project = projects.get(0);
        // A submission is still allowed at the exact cutoff by the scoring service.
        if (!ScoringClock.pastDeadline(asOf.toLocalDateTime(), project.endsAt())) {
            return new Snapshot(null, asOf, false, 0, List.of());
        }

        // Include the whole scoring roster so changes in assignment or eligibility invalidate the snapshot.
        hashRows(digest, "roster", """
                SELECT ps.user_id, u.is_enabled, u.is_deleted, pm.group_info_id, pm.review_only, g.is_deleted
                  FROM project_scorer ps
                  JOIN sys_user u ON u.id=ps.user_id
                  LEFT JOIN project_peer_member pm ON pm.project_id=ps.project_id AND pm.user_id=ps.user_id
                  LEFT JOIN project_group_info g ON g.id=pm.group_info_id
                 WHERE ps.project_id=?
                 ORDER BY ps.user_id
                """, projectId);

        hashRows(digest, "standard", """
                SELECT id, name, update_time FROM scoring_standard WHERE id=?
                """, project.standardId());
        hashRows(digest, "categories", """
                SELECT id, name, description, sort, update_time
                  FROM scoring_indicator_category WHERE standard_id=? ORDER BY id
                """, project.standardId());
        hashRows(digest, "indicators", """
                SELECT id, category_id, name, description, min_score, max_score, sort, rubric_levels
                  FROM scoring_indicator WHERE standard_id=? ORDER BY id
                """, project.standardId());

        Map<Long, BigDecimal> totalsByScorer = new LinkedHashMap<>();
        hashFields(digest, "scores");
        db.query("""
                SELECT r.user_id, r.id, r.total_score, r.create_time, r.update_time, d.indicator_id, d.score
                  FROM scoring_record r
                  JOIN project_peer_member pm ON pm.project_id=r.project_id AND pm.user_id=r.user_id
                  JOIN project_scorer ps ON ps.project_id=pm.project_id AND ps.user_id=pm.user_id
                  JOIN sys_user u ON u.id=r.user_id AND u.is_deleted=0 AND u.is_enabled=1
                  LEFT JOIN project_group_info own_group ON own_group.id=pm.group_info_id
                  LEFT JOIN scoring_record_detail d ON d.record_id=r.id
                 WHERE r.project_id=? AND r.group_info_id=?
                   AND (pm.review_only=1 OR (own_group.is_deleted=0 AND pm.group_info_id<>r.group_info_id))
                 ORDER BY r.user_id, d.indicator_id
                """, row -> {
            hashRow(digest, row);
            // The primary record is unique per project, target group and scorer. Details expand its rows.
            totalsByScorer.putIfAbsent(row.getLong("user_id"), row.getBigDecimal("total_score"));
        }, projectId, groupId);
        return new Snapshot(HexFormat.of().formatHex(digest.digest()), asOf, true,
                totalsByScorer.size(), summarize(totalsByScorer));
    }

    private static List<Fact> summarize(Map<Long, BigDecimal> totalsByScorer) {
        int count = totalsByScorer.size();
        if (count == 0) {
            return List.of();
        }
        var facts = new ArrayList<Fact>();
        facts.add(new Fact("sample-size", "本组收到 " + count + " 份独立评分。"));
        if (count > 1) {
            var distinctTotals = new TreeSet<>(totalsByScorer.values());
            var range = distinctTotals.last().subtract(distinctTotals.first()).stripTrailingZeros().toPlainString();
            facts.add(new Fact("total-score-range", "已交评分总分的极差（最高总分减最低总分）为 " + range + " 分。"));
            facts.add(new Fact("distinct-total-scores", "已交评分共有 " + distinctTotals.size() + " 个不同的总分值。"));
        }
        facts.add(new Fact("standard-limitation", "交分记录缺少对应的评分标准版本，无法确认各份评分的指标可比性。"));
        return facts;
    }

    private void hashRows(MessageDigest digest, String section, String sql, long id) {
        hashFields(digest, section);
        db.query(sql, row -> {
            hashRow(digest, row);
        }, id);
    }

    private static void hashRow(MessageDigest digest, ResultSet row) throws SQLException {
        int columns = row.getMetaData().getColumnCount();
        hashFields(digest, Integer.toString(columns));
        for (int column = 1; column <= columns; column++) {
            hashFields(digest, row.getString(column));
        }
    }

    private static void hashFields(MessageDigest digest, String... fields) {
        for (String field : fields) {
            byte[] bytes = field == null ? null : field.getBytes(StandardCharsets.UTF_8);
            String length = bytes == null ? "-1:" : bytes.length + ":";
            digest.update(length.getBytes(StandardCharsets.US_ASCII));
            if (bytes != null) {
                digest.update(bytes);
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private record Scope(long standardId, LocalDateTime endsAt) {}

    public record Snapshot(String version, OffsetDateTime asOf, boolean closed, int count, List<Fact> facts) {
        public Snapshot {
            facts = List.copyOf(facts);
        }
    }

    public record Fact(String key, String text) {}
}
