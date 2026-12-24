package com.eval.gameeval.service.report.snapshot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Local immutable report input. Only the rendered sentences can enter a prompt or response.
 * In particular, aliases maps report-local codes to database IDs for local traceability only.
 */
public record ReportSnapshot(String asOf, String standardHash, int sampleSize, int validSampleSize,
                             int abnormalCount, List<String> facts, List<String> clues, List<String> limitations,
                             Map<String, String> aliases, String rule, String formulaVersion,
                             String thresholdVersion, String templateVersion) {
    public ReportSnapshot {
        facts = List.copyOf(facts);
        clues = List.copyOf(clues);
        limitations = List.copyOf(limitations);
        aliases = Map.copyOf(aliases);
    }

    static String digest(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
