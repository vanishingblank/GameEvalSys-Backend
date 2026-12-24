package com.eval.gameeval.service.report.snapshot;

import com.eval.gameeval.service.report.snapshot.ReportData.Detail;
import com.eval.gameeval.service.report.snapshot.ReportData.Indicator;
import com.eval.gameeval.service.report.snapshot.ReportData.Score;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.util.List;

@Mapper
interface ReportSnapshotMapper {
    record Project(String asOf, long standard, String nameHash, String rule, BigDecimal lower, BigDecimal upper) {
        boolean threshold() {
            return "THRESHOLD".equalsIgnoreCase(rule.trim()) && lower != null && upper != null
                    && lower.compareTo(upper) <= 0;
        }

        String effectiveRule() {
            return threshold() ? "THRESHOLD [" + lower.toPlainString() + "," + upper.toPlainString() + "]" : "AUTO";
        }
    }

    // The timestamp and the InnoDB read view originate in the same SELECT, independent of session time zone.
    @Select("""
        SELECT DATE_FORMAT(UTC_TIMESTAMP(6) + INTERVAL 8 HOUR, '%Y-%m-%dT%H:%i:%s.%f+08:00'),
               p.standard_id, SHA2(JSON_ARRAY(s.id,s.name),256),
               p.malicious_rule_type, p.malicious_score_lower, p.malicious_score_upper
        FROM project p JOIN scoring_standard s ON s.id=p.standard_id
        WHERE p.id=#{projectId} AND p.is_deleted=0 AND p.is_enabled=1
        """)
    Project project(long projectId);

    @Select("SELECT group_info_id FROM project_group WHERE project_id=#{projectId} ORDER BY group_info_id")
    List<Long> groups(long projectId);

    @Select("""
        SELECT id, min_score, max_score FROM scoring_indicator
        WHERE standard_id=#{standard} ORDER BY id
        """)
    List<Indicator> indicators(long standard);

    // Hash text in SQL so even verbose MyBatis row logging never sees the original text.
    @Select("""
        SELECT SHA2(JSON_ARRAY(id,name,description,sort),256) FROM scoring_indicator_category
        WHERE standard_id=#{standard} ORDER BY id
        """)
    List<String> categoryHashes(long standard);

    @Select("""
        SELECT SHA2(JSON_ARRAY(id,category_id,name,description,min_score,max_score,sort,rubric_levels),256)
        FROM scoring_indicator WHERE standard_id=#{standard} ORDER BY id
        """)
    List<String> indicatorHashes(long standard);

    @Select("""
        SELECT id, group_info_id, user_id, total_score, is_malicious
        FROM scoring_record WHERE project_id=#{projectId} ORDER BY group_info_id,user_id
        """)
    List<Score> totals(long projectId);

    @Select("""
        SELECT d.record_id,d.indicator_id,d.score
        FROM scoring_record_detail d JOIN scoring_record r ON r.id=d.record_id
        WHERE r.project_id=#{projectId}
        """)
    List<Detail> details(long projectId);
}
