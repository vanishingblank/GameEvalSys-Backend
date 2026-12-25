package com.eval.gameeval.service.submission;

import com.eval.gameeval.models.entity.SubmissionRecord;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 覆盖提交的内容版本摘要：只包含会改变评分输入的字段，不包含教师评分状态。 */
public final class SubmissionGradeHash {
    private SubmissionGradeHash() {
    }

    public static String of(SubmissionRecord record) {
        StringBuilder value = new StringBuilder();
        field(value, record.getProjectId());
        field(value, record.getSubmitCount());
        field(value, record.getDescription());
        field(value, record.getFilePath());
        field(value, record.getFileHash());
        field(value, record.getFileSize());
        field(value, record.getFileOriginalName());
        field(value, record.getPptPath());
        field(value, record.getPptHash());
        field(value, record.getPptSize());
        field(value, record.getPptOriginalName());
        return sha256(value.toString());
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void field(StringBuilder out, Object value) {
        String text = value == null ? "" : String.valueOf(value);
        out.append(text.length()).append(':').append(text).append('\n');
    }
}
