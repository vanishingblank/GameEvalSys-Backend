package com.eval.gameeval.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AiRubricDraftServiceTest {
    private static final String LEVELS = """
            [{"label":" 基础 ","description":" 完成操作 ","minScore":0,"maxScore":0},
             {"label":"完整","description":"及时反馈","minScore":1,"maxScore":1}]
            """;
    private static final String INDICATOR = """
            {"name":"操作","description":"  ","minScore":0,"maxScore":1,"rubricLevels":%s}
            """.formatted(LEVELS);
    private static final String CATEGORY = """
            {"name":"体验","description":"","indicators":[%s]}
            """.formatted(INDICATOR);
    private static final String DRAFT = """
            {"name":"　课堂游戏 ","categories":[%s]}
            """.formatted(CATEGORY);

    @Test
    void trimsTextAndAcceptsSinglePointD1Bands() {
        var checked = AiRubricDraftService.validateOutput(DRAFT, 1, true);
        assertThat(checked.draft().name()).isEqualTo("课堂游戏");
        var indicator = checked.draft().categories().get(0).indicators().get(0);
        assertThat(indicator.description()).isEmpty();
        assertThat(indicator.rubricLevels().get(0).getLabel()).isEqualTo("基础");
        assertThat(indicator.rubricLevels().get(0).getDescription()).isEqualTo("完成操作");
        assertThat(checked.validation().totalMaxScore()).isEqualTo(1);
        assertThat(checked.validation().indicatorCount()).isEqualTo(1);
        assertThat(checked.validation().rubricLevelsValid()).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidOutputs")
    void rejectsInvalidModelOutput(String scenario, String output, int score, String message) {
        assertThatIllegalArgumentException().isThrownBy(() -> AiRubricDraftService.validateOutput(output, score, true))
                .withMessageContaining(message);
    }

    static Stream<Arguments> invalidOutputs() {
        String manyIndicators = String.join(",", Stream.generate(() -> INDICATOR).limit(16).toList());
        String manyCategory = CATEGORY.replace(INDICATOR, manyIndicators);
        String[] distinctIndicators = new String[16];
        for (int index = 0; index < distinctIndicators.length; index++) {
            distinctIndicators[index] = INDICATOR.replace("操作\"", "操作" + index + "\"");
        }
        String distinctCategory = CATEGORY.replace(INDICATOR, String.join(",", distinctIndicators));
        return Stream.of(
                Arguments.of("empty category", DRAFT.replace(INDICATOR, ""), 1, "分类指标"),
                Arguments.of("duplicate categories after trim", DRAFT.replace(CATEGORY, CATEGORY + "," + CATEGORY.replace("体验", " 体验 ")),
                        2, "分类名称不可重复"),
                Arguments.of("duplicate indicators after trim", DRAFT.replace(INDICATOR, INDICATOR + "," + INDICATOR.replace("操作\"", " 操作 \"")),
                        2, "指标名称不可重复"),
                Arguments.of("total indicator cap", DRAFT.replace(CATEGORY, distinctCategory + "," + manyCategory.replace("体验", "设计")),
                        32, "最多包含 30 项"),
                Arguments.of("wrong total", DRAFT, 80, "满分之和"),
                Arguments.of("negative score", DRAFT.replace("\"minScore\":0", "\"minScore\":-1"), 1, "指标最小分"),
                Arguments.of("fractional score", DRAFT.replace("\"maxScore\":1", "\"maxScore\":1.0"), 1, "指标满分"),
                Arguments.of("string score", DRAFT.replace("\"maxScore\":1", "\"maxScore\":\"1\""), 1, "指标满分"),
                Arguments.of("persisted ID", DRAFT.replace("\"categories\"", "\"id\":\"9007199254740993\",\"categories\""), 1, "未知字段"),
                Arguments.of("nested unknown key", DRAFT.replace("\"label\"", "\"extra\":true,\"label\""), 1, "分档包含未知字段"),
                Arguments.of("HTML", DRAFT.replace("课堂游戏", "<b>课堂游戏</b>"), 1, "标准名称"),
                Arguments.of("missing description", DRAFT.replace("\"description\":\"\",", ""), 1, "分类缺少必需字段"),
                Arguments.of("wrong number of bands", DRAFT.replace(LEVELS, "[]"), 1, "指标分档"),
                Arguments.of("missing integer band endpoint", DRAFT.replace("\"minScore\":1,\"maxScore\":1", "\"minScore\":2,\"maxScore\":2")
                        .replaceFirst("\"maxScore\":1", "\"maxScore\":2"), 2, "升序连续"),
                Arguments.of("duplicate JSON keys", DRAFT.replace("\"categories\"", "\"name\":\"重复键\",\"categories\""), 1, "单一 JSON 对象"),
                Arguments.of("trailing JSON value", DRAFT + "{}", 1, "单一 JSON 对象")
        );
    }

    @Test
    void disabledBandsRequireAnEmptyArrayAndProduceAnEmptyArray() {
        assertThatIllegalArgumentException().isThrownBy(() -> AiRubricDraftService.validateOutput(DRAFT, 1, false))
                .withMessageContaining("指标分档");
        var checked = AiRubricDraftService.validateOutput(DRAFT.replace(LEVELS, "[]"), 1, false);
        assertThat(checked.draft().categories().get(0).indicators().get(0).rubricLevels()).isEmpty();
        assertThat(checked.validation().rubricLevelsValid()).isTrue();
    }

    @Test
    void providerSchemaDeclaresClosedObjectsAndUsesRequestedLevelCount() {
        JsonNode schema = AiRubricDraftService.schema(true);
        JsonNode category = schema.at("/properties/categories/items");
        JsonNode indicator = category.at("/properties/indicators/items");
        JsonNode levels = indicator.at("/properties/rubricLevels");
        assertThat(schema.path("title").asText()).isEqualTo("rubric_draft_v1");
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(category.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(indicator.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(levels.at("/items/additionalProperties").asBoolean(true)).isFalse();
        assertThat(levels.path("minItems").asInt()).isEqualTo(2);
        assertThat(levels.path("maxItems").asInt()).isEqualTo(5);
        assertThat(AiRubricDraftService.schema(false)
                .at("/properties/categories/items/properties/indicators/items/properties/rubricLevels/maxItems")
                .asInt(-1)).isZero();
    }
}
