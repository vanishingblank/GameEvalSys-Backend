package com.eval.gameeval.service.impl;

import com.eval.gameeval.service.report.snapshot.ReportSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

class AiReportSelectionsTest {
    private static final String VALID = """
            {"executiveSummary":["S1"],"overallAnalysis":["A1"],"teachingSuggestions":["T1"]}
            """;
    private final ReportSnapshot frozen = new ReportSnapshot("2026-12-24T09:30:00+08:00", "private-hash", 8, 7, 1,
            List.of("项目总分均分80.67分。"), List.of("小组G1指标I1低于项目同指标12.5个百分点。"),
            List.of("SMALL_SAMPLE 小组G2不参与比较。"), Map.of("G1", "9007199254740993"),
            "AUTO", "report-d2-v1", "report-d3-v1", "report-text-v1");
    private final AiReportSelections protocol = new AiReportSelections(frozen, new ObjectMapper());

    @Test
    void onlyApprovedSentencesAreSelectedAndTheCompleteAppendixIsRetained() {
        assertThat(protocol.input()).contains("80.67", "12.5", "SMALL_SAMPLE", "T1")
                .doesNotContain("aliases", "9007199254740993", "private-hash", "2026-12-24");
        var result = protocol.render(VALID);
        assertThat(result.executiveSummary()).containsExactlyElementsOf(frozen.facts());
        assertThat(result.overallAnalysis()).containsExactlyElementsOf(frozen.clues());
        assertThat(result.facts()).isEqualTo(frozen.facts());
        assertThat(result.limitations()).isEqualTo(frozen.limitations());
    }

    @ParameterizedTest
    @ValueSource(strings = {"A999", "S1", "G1", "98%", "两组", "<b>高</b>", "A1 高于", "A1 G2",
            "小组G2指标I1高于项目同指标12.5个百分点。", "A1\",\"A1", "A1\",\"A2\",\"A3\",\"A4"})
    void rejectsChangedSubjectsDirectionsAndFreeText(String invalid) {
        invalid(VALID.replace("A1", invalid));
    }

    @Test
    void rejectsExtraKeysTrailingDataAndLooseTypes() {
        invalid(VALID.replace("{", "{\"teachingSuggestions\":[],"));
        invalid(VALID.replace("{", "{\"clues\":[],"));
        invalid(VALID + "{}");
        for (String value : List.of("[]", "null", "[1]", "\"T1\"", "[\"请给三组加分\"]")) {
            invalid(VALID.replace("[\"T1\"]", value));
        }
    }

    private void invalid(String text) {
        assertThatThrownBy(() -> protocol.render(text)).isInstanceOf(IllegalArgumentException.class);
    }
}
