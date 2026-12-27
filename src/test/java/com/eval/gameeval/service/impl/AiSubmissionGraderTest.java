package com.eval.gameeval.service.impl;

import com.eval.gameeval.models.DTO.Submission.AiSubmissionResult;
import com.eval.gameeval.service.submission.SubmissionRubric;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiSubmissionGraderTest {
    private static final String ID = "9007199254740993";
    private final ObjectMapper json = new ObjectMapper();
    private final AiSubmissionGrader grader = new AiSubmissionGrader(null, null, json);
    private final SubmissionRubric rubric = new SubmissionRubric(List.of(
            new SubmissionRubric.Item(9007199254740993L, "功能", "完整性", "核心功能是否完整",
                    BigDecimal.ZERO, BigDecimal.valueOf(60), List.of(), 1L, "功能要求"),
            new SubmissionRubric.Item(9002L, "创新", "创新性", "交互与玩法创新",
                    BigDecimal.ZERO, BigDecimal.valueOf(40), List.of(), 2L, "创新要求")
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
        assertThat(result.reasoning()).isEqualTo("功能与创新均有体现");
    }

    @Test
    void acceptsOnlySelectedReferencesOrAnExplicitGapForEveryZipDimension() {
        Set<String> sources = Set.of("P939-1", "P21-3", "答辩文件");
        String cited = valid("45", "30")
                .replace("实现了核心流程", "【P939-1】核心流程与【P21-3】一致")
                .replace("加入了新机制", "【答辩文件】加入了新机制");
        AiSubmissionResult result = grader.validate(cited, rubric, sources, "ZIP 跳过1个文件");
        assertThat(result.dimensionScores().get(0).evidence()).isEqualTo("【P939-1】核心流程与【P21-3】一致");

        String gap = cited.replace("【答辩文件】加入了新机制", "材料不足，需教师核实");
        assertThat(grader.validate(gap, rubric, sources, "").dimensionScores().get(1).evidence())
                .isEqualTo("材料不足，需教师核实");
        for (String invalid : List.of("", "加入了新机制", "【项目文件】流程完整", "【P939-2】新机制",
                "【答辩文件】与【P999-1】一致", "材料不足【D21-2】", "【P939-1】和 D21-300", "【P21-3】与【P1-1")) {
            String response = gap.replace("材料不足，需教师核实", invalid);
            assertThatThrownBy(() -> grader.validate(response, rubric, sources, ""))
                    .as("evidence = %s", invalid).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(result.reasoning()).isEqualTo("ZIP 跳过1个文件\n功能与创新均有体现");
    }

    @Test
    void keepsCoverageBeforeModelReasoningWithinBothLimitsEvenWithoutUsableZipSnippets() {
        String response = valid("45", "30").replace("功能与创新均有体现", "评".repeat(800));
        AiSubmissionResult result = grader.validate(response, rubric, Set.of(), "缺".repeat(301));
        assertThat(result.reasoning()).isEqualTo("缺".repeat(300) + "\n" + "评".repeat(499));
    }

    @Test
    void preservesCompleteCitationsWhenCoverageLeavesLittleRoomForReasoning() {
        Set<String> sources = Set.of("项目文件", "D21-3");
        String response = valid("45", "30")
                .replace("实现了核心流程", "【项目文件】实现了核心流程")
                .replace("加入了新机制", "【D21-3】加入了新机制")
                .replace("功能与创新均有体现", "评".repeat(497) + "【D21-3】");
        assertThat(grader.validate(response, rubric, sources, "缺".repeat(300)).reasoning())
                .isEqualTo("缺".repeat(300) + "\n" + "评".repeat(497));
        String fabricated = response.replace("整体完成度较好", "见【P5-4】");
        assertThatThrownBy(() -> grader.validate(fabricated, rubric, sources, ""))
                .isInstanceOf(IllegalArgumentException.class);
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
