package com.eval.gameeval.service.impl;

import com.eval.gameeval.models.DTO.Scoring.RubricLevel;

import java.util.List;
import java.util.regex.Pattern;

public final class RubricLevels {
    private static final Pattern HTML_TAG = Pattern.compile("<\\s*(?:/?[a-zA-Z]|[!?])[^>]*>");

    private RubricLevels() {
    }

    public static void validate(List<RubricLevel> levels, int minScore, int maxScore) {
        if (levels == null || levels.isEmpty()) {
            return;
        }
        if (levels.size() < 2 || levels.size() > 5) {
            throw new IllegalArgumentException("启用分档时每个指标需要 2–5 档");
        }
        long nextMin = minScore;
        for (RubricLevel level : levels) {
            if (level == null || level.getMinScore() == null || level.getMaxScore() == null) {
                throw new IllegalArgumentException("分档上下界必须为整数");
            }
            if (level.getMinScore() != nextMin || level.getMaxScore() < nextMin || level.getMaxScore() > maxScore) {
                throw new IllegalArgumentException("分档上下界必须升序连续，并覆盖指标分值范围");
            }
            validateText(level.getLabel(), 30, "分档名称");
            validateText(level.getDescription(), 200, "分档说明");
            nextMin = (long) level.getMaxScore() + 1;
        }
        if (nextMin != (long) maxScore + 1) {
            throw new IllegalArgumentException("最后一档必须覆盖满分");
        }
    }

    private static void validateText(String value, int maxLength, String field) {
        String trimmed = value == null ? "" : value.strip();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > maxLength
                || HTML_TAG.matcher(trimmed).find()) {
            throw new IllegalArgumentException(field + "须为 1–" + maxLength + " 字的纯文本");
        }
    }
}
