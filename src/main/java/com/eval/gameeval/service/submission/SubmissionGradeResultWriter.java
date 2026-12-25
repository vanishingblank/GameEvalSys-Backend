package com.eval.gameeval.service.submission;

import com.eval.gameeval.mapper.SubmissionScoreMapper;
import com.eval.gameeval.models.DTO.Submission.AiSubmissionResult;
import com.eval.gameeval.models.entity.SubmissionScore;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** 将已验证的 AI 结果镜像到 submission_score（is_final 恒为 0），原始结果仍保存在任务表。 */
@Component
@RequiredArgsConstructor
class SubmissionGradeResultWriter {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final SubmissionScoreMapper scores;
    private final ObjectMapper json;

    void write(long submissionId, String resultJson) {
        AiSubmissionResult result;
        try {
            result = json.readValue(resultJson, AiSubmissionResult.class);
        } catch (Exception invalid) {
            throw new IllegalStateException("Stored AI submission result is invalid", invalid);
        }
        LocalDateTime now = LocalDateTime.now(ZONE);
        scores.deleteBySubmissionAndType(submissionId, "ai");
        SubmissionScore score = new SubmissionScore()
                .setSubmissionId(submissionId)
                .setScorerId(null)
                .setScorerType("ai")
                .setTotalScore(result.totalScore())
                .setMaxScore(result.maxScore())
                .setComment(result.comment())
                .setDimensionScores(jsonString(result))
                .setIsFinal(false)
                .setAiConfidence(result.aiConfidence())
                .setAiReasoning(result.reasoning())
                .setCreateTime(now)
                .setUpdateTime(now);
        scores.insert(score);
    }

    private String jsonString(AiSubmissionResult result) {
        try {
            return json.writeValueAsString(result.dimensionScores());
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
