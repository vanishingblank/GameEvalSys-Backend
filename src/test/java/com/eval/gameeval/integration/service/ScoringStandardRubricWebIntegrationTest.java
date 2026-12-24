package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import jakarta.annotation.Resource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ScoringStandardRubricWebIntegrationTest extends BaseAuthWebIntegrationTest {

    @Resource
    private JdbcTemplate jdbcTemplate;

    @ParameterizedTest(name = "创建拒绝分档下界 {0} / 上界 {1}")
    @MethodSource("nonIntegerRubricBounds")
    void createRejectsNonIntegerRubricBoundsWithoutWrites(String minScore, String maxScore) throws Exception {
        String token = login(ADMIN).token();
        String name = "接口分档-" + UUID.randomUUID();
        var countsBefore = scoringRowCounts();

        assertJsonRejected(post("/scoring-standards"), token, saveBody(name, "", "", minScore, maxScore));

        assertThat(scoringRowCounts()).isEqualTo(countsBefore);
        assertThat(jdbcTemplate.queryForList("SELECT id FROM scoring_standard WHERE name = ?", Long.class, name))
                .isEmpty();
    }

    @ParameterizedTest(name = "编辑拒绝分档下界 {0} / 上界 {1}")
    @MethodSource("nonIntegerRubricBounds")
    void updateRejectsNonIntegerRubricBoundsWithoutWrites(String minScore, String maxScore) throws Exception {
        String token = login(ADMIN).token();
        var countsBefore = scoringRowCounts();
        String selectStandard = "SELECT * FROM scoring_standard WHERE id = ?";
        String selectCategories = "SELECT * FROM scoring_indicator_category WHERE standard_id = ? ORDER BY id";
        String selectIndicators = "SELECT * FROM scoring_indicator WHERE standard_id = ? ORDER BY id";
        var standardBefore = jdbcTemplate.queryForMap(selectStandard, STANDARD_ID);
        var categoriesBefore = jdbcTemplate.queryForList(selectCategories, STANDARD_ID);
        var indicatorsBefore = jdbcTemplate.queryForList(selectIndicators, STANDARD_ID);
        String categoryId = "\"id\":\"9001\",";
        String indicatorId = "\"id\":\"9001\",";

        assertJsonRejected(put("/scoring-standards/{id}", STANDARD_ID), token,
                saveBody("尝试修改标准名称", categoryId, indicatorId, minScore, maxScore));

        assertThat(scoringRowCounts()).isEqualTo(countsBefore);
        assertThat(jdbcTemplate.queryForMap(selectStandard, STANDARD_ID)).isEqualTo(standardBefore);
        assertThat(jdbcTemplate.queryForList(selectCategories, STANDARD_ID)).isEqualTo(categoriesBefore);
        assertThat(jdbcTemplate.queryForList(selectIndicators, STANDARD_ID)).isEqualTo(indicatorsBefore);
    }

    private void assertJsonRejected(MockHttpServletRequestBuilder request, String token, String body) throws Exception {
        mockMvc.perform(request.header("Authorization", bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.data.errorCode").value("JSON_PARSE_ERROR"));
    }

    private List<Long> scoringRowCounts() {
        return List.of(
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM scoring_standard", Long.class),
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM scoring_indicator_category", Long.class),
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM scoring_indicator", Long.class));
    }

    private static Stream<Arguments> nonIntegerRubricBounds() {
        return Stream.of(Arguments.of("0.5", "0"), Arguments.of("\"0\"", "0"),
                Arguments.of("0", "0.5"), Arguments.of("0", "\"0\""));
    }

    private static String saveBody(String name, String categoryId, String indicatorId, String minScore, String maxScore) {
        return """
                {"name":"%s","categories":[{%s"name":"尝试修改分类","indicators":[
                  {%s"name":"尝试修改指标","minScore":0,"maxScore":1,"rubricLevels":[
                    {"label":"起步","minScore":%s,"maxScore":%s,"description":"尚未达到要求"},
                    {"label":"完成","minScore":1,"maxScore":1,"description":"已达到要求"}]}
                ]}]}
                """.formatted(name, categoryId, indicatorId, minScore, maxScore);
    }
}
