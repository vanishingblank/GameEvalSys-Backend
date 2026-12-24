package com.eval.gameeval.service.impl;

import com.eval.gameeval.exception.AiException;
import com.eval.gameeval.service.report.ReportContent;
import com.eval.gameeval.service.report.snapshot.ReportSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Choices identify entire server-rendered sentences, never individual numbers or names. */
final class AiReportSelections {
    private static final List<String> ADVICE = List.of(
            "请结合原始评分和课堂观察核对结果，再向小组反馈。",
            "建议与评委共同复核评分标准，选取示例讨论评分依据。",
            "建议请各组对照评分指标自评，并说明下一轮的改进计划。",
            "建议先核对样本范围和评分明细，再安排针对性辅导。");
    private final ReportSnapshot snapshot;
    private final ObjectMapper json;
    private final Map<String, Map<String, String>> sections = new LinkedHashMap<>();

    AiReportSelections(ReportSnapshot snapshot, ObjectMapper json) {
        this.snapshot = snapshot;
        this.json = json;
        sections.put("executiveSummary", choices("S", snapshot.facts()));
        sections.put("overallAnalysis", choices("A", snapshot.clues()));
        sections.put("teachingSuggestions", choices("T", ADVICE));
    }

    // Bound the model context. The full appendix stays local regardless of selection.
    private static Map<String, String> choices(String prefix, List<String> sentences) {
        var selected = new LinkedHashMap<String, String>();
        for (int i = 0; i < Math.min(24, sentences.size()); i++) {
            selected.put(prefix + (i + 1), sentences.get(i));
        }
        return selected;
    }

    String input() {
        try {
            return json.writeValueAsString(Map.of("sections", sections,
                    "limitations", snapshot.limitations().stream().limit(24).toList()));
        } catch (JsonProcessingException ex) {
            throw AiException.unavailable();
        }
    }

    JsonNode schema() {
        var properties = json.createObjectNode();
        sections.forEach((name, keys) -> properties.putObject(name).put("type", "array")
                .put("minItems", 1).put("maxItems", Math.min(3, keys.size()))
                .putObject("items").put("type", "string").set("enum", json.valueToTree(keys.keySet())));
        return json.valueToTree(Map.of("type", "object", "additionalProperties", false,
                "properties", properties, "required", sections.keySet()));
    }

    ReportContent render(String raw) {
        JsonNode value;
        try {
            value = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(raw);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException();
        }
        if (!value.isObject() || value.size() != sections.size()) throw new IllegalArgumentException();
        return new ReportContent(select(value, "executiveSummary"), select(value, "overallAnalysis"),
                select(value, "teachingSuggestions"), snapshot.facts(), snapshot.clues(), snapshot.limitations());
    }

    private List<String> select(JsonNode root, String section) {
        JsonNode keys = root.path(section);
        if (!keys.isArray() || keys.isEmpty() || keys.size() > 3) throw new IllegalArgumentException();
        var lines = new ArrayList<String>();
        for (JsonNode key : keys) {
            String line = sections.get(section).get(key.textValue());
            if (line == null || lines.contains(line)) throw new IllegalArgumentException();
            lines.add(line);
        }
        return List.copyOf(lines);
    }
}
