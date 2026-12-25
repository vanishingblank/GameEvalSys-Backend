package com.eval.gameeval.service.impl;

import com.eval.gameeval.models.DTO.Submission.AiSubmissionResult;
import com.eval.gameeval.service.submission.SubmissionRubric;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiSubmissionGraderTest {
    private static final String ID = "9007199254740993";
    private final ObjectMapper json = new ObjectMapper();
    private final AiSubmissionGrader grader = new AiSubmissionGrader(null, null, json);
    private final SubmissionRubric rubric = new SubmissionRubric(List.of(
            new SubmissionRubric.Item(9007199254740993L, "功能", "完整性", "核心功能是否完整",
                    BigDecimal.ZERO, BigDecimal.valueOf(60), List.of()),
            new SubmissionRubric.Item(9002L, "创新", "创新性", "交互与玩法创新",
                    BigDecimal.ZERO, BigDecimal.valueOf(40), List.of())
    ), BigDecimal.valueOf(100));

    private String valid(String firstScore, String secondScore) {
        return """
                {"dimensionScores":[
                  {"indicatorId":"%s","score":%s,"comment":"功能完整","evidence":"实现了核心流程"},
                  {"indicatorId":"9002","score":%s,"comment":"有创意","evidence":"加入了新机制"}
                ],"comment":"整体完成度较好","reasoning":"功能与创新均有体现","confidence":0.86}
                """.formatted(ID, firstScore, secondScore);
    }

    @Test
    void validatesCompleteResultAndComputesTotalServerSide() {
        AiSubmissionResult result = grader.validate(valid("45.5", "30"), rubric);

        assertThat(result.totalScore()).isEqualByComparingTo("75.5");
        assertThat(result.maxScore()).isEqualByComparingTo("100");
        assertThat(result.aiConfidence()).isEqualByComparingTo("0.86");
        assertThat(result.dimensionScores()).hasSize(2);
        assertThat(result.dimensionScores().get(0).indicatorId()).isEqualTo(ID);
        assertThat(result.dimensionScores().get(0).maxScore()).isEqualByComparingTo("60");
    }

    @Test
    void rejectsOutOfRangeScores() {
        assertThatThrownBy(() -> grader.validate(valid("60.01", "30"), rubric))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(valid("-1", "30"), rubric))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsMissingDuplicateAndUnknownIndicators() {
        String missing = """
                {"dimensionScores":[{"indicatorId":"%s","score":50,"comment":"","evidence":""}],
                 "comment":"ok","reasoning":"ok","confidence":0.5}
                """.formatted(ID);
        String duplicate = valid("20", "20").replace("\"9002\"", "\"" + ID + "\"");
        String unknown = valid("20", "20").replace("\"9002\"", "\"9999\"");
        assertThatThrownBy(() -> grader.validate(missing, rubric)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(duplicate, rubric)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(unknown, rubric)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsExtraFieldsWrongTypesAndExcessPrecision() {
        String modelTotal = valid("20", "20").replace("\"confidence\":0.86",
                "\"confidence\":0.86,\"totalScore\":100");
        String stringScore = valid("20", "20").replace("\"score\":20", "\"score\":\"20\"");
        String precise = valid("20.123", "20");
        String conf = valid("20", "20").replace("0.86", "1.01");
        String fenced = "```json\n" + valid("20", "20") + "\n```";

        assertThatThrownBy(() -> grader.validate(modelTotal, rubric)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(stringScore, rubric)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(precise, rubric)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(conf, rubric)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> grader.validate(fenced, rubric)).isInstanceOf(IllegalArgumentException.class);
    }
}
