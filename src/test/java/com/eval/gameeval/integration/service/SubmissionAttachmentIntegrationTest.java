package com.eval.gameeval.integration.service;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SubmissionAttachmentIntegrationTest extends BaseAuthWebIntegrationTest {
    @Value("${upload.file-receipt.secret}") String receiptSecret;
    @Value("${upload.file-receipt.issuer:upload-bff}") String issuer;
    @Value("${upload.file-receipt.audience:game-evaluate-backend}") String audience;

    private void configure(String mode) throws Exception {
        var update = performPutJson("/projects/9002", login(ADMIN).token(), Map.of(
                "allowSubmission", true, "enableResubmit", true, "submissionPptMode", mode));
        assertHttpStatusAndBodyCode(update, 200, 200);
    }

    private Map<String, Object> body(boolean withSlides) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("projectId", "9002");
        attach(data, "file", "project", "work.zip");
        if (withSlides) attach(data, "ppt", "ppt", "slides.pdf");
        return data;
    }

    private void attach(Map<String, Object> data, String prefix, String type, String name) {
        attach(data, prefix, type, name, "/uploads/" + name);
    }

    private void attach(Map<String, Object> data, String prefix, String type, String name, String path) {
        String hash = "a".repeat(64);
        Instant now = Instant.now();
        String receipt = Jwts.builder().setIssuer(issuer).setAudience(audience)
                .claim("uploadId", "upload_" + UUID.randomUUID().toString().replace("-", ""))
                .claim("userId", 4L).claim("projectId", 9002L).claim("fileType", type)
                .claim("filePath", path).claim("fileHash", hash).claim("size", 100L)
                .claim("originalFileName", name)
                .claim("issuedAt", now.toString()).claim("expiresAt", now.plusSeconds(600).toString())
                .signWith(Keys.hmacShaKeyFor(receiptSecret.getBytes(StandardCharsets.UTF_8)), SignatureAlgorithm.HS256)
                .compact();
        data.put(prefix + "Receipt", receipt);
        data.put(prefix + "OriginalName", name);
        data.put(prefix + "Path", path);
        data.put(prefix + "Hash", hash);
        data.put(prefix + "Size", 100);
    }

    private JsonNode submit(String token, boolean slides) throws Exception {
        var result = performPostJson("/submissions", token, body(slides));
        assertHttpStatusAndBodyCode(result, 200, 200);
        return readJson(result).path("data");
    }

    @Test
    void localStorageRejectsSignedObjectReceiptsWithoutOverwritingExistingSubmission() throws Exception {
        configure("OPTIONAL");
        String student = login(NORMAL).token();
        var original = submit(student, true);
        String key = "/uploads/objects/v1/2026/12/21/upload_20261221_0123456789abcdef0123456789abcdef";
        for (boolean slides : new boolean[]{false, true}) {
            var replacement = body(true);
            if (slides) attach(replacement, "ppt", "ppt", "slides.pdf", key + ".pdf");
            else attach(replacement, "file", "project", "work.zip", key + ".zip");
            var rejected = performPostJson("/submissions", student, replacement);
            assertHttpStatusAndBodyCode(rejected, 200, 400);
            assertThat(readJson(rejected).path("message").asText()).contains("文件存储位置不可用");
            var current = readJson(performGet("/submissions/my?projectId=9002", student)).path("data");
            assertThat(current.path("submitCount").asInt()).isOne();
            assertThat(current.path("filePath")).isEqualTo(original.required("filePath"));
            assertThat(current.path("pptPath")).isEqualTo(original.required("pptPath"));
        }
    }

    @Test
    void optionalSlidesCanBeAddedAndRemovedOnResubmission() throws Exception {
        configure("OPTIONAL");
        String student = login(NORMAL).token();
        assertThat(submit(student, false).path("submitCount").asInt()).isOne();
        assertThat(submit(student, true).path("pptOriginalName").asText()).isEqualTo("slides.pdf");
        var last = submit(student, false);
        assertThat(last.path("submitCount").asInt()).isEqualTo(3);
        var detail = readJson(performGet("/submissions/" + last.required("id").asText(), login(ADMIN).token())).path("data");
        assertThat(detail.path("fileOriginalName").asText()).isEqualTo("work.zip");
        for (String suffix : new String[]{"OriginalName", "Path", "Size", "Hash"}) {
            assertThat(detail.hasNonNull("ppt" + suffix)).isFalse();
        }
    }

    @Test
    void optionalStillRequiresCompleteMetadataAndValidReceipts() throws Exception {
        configure("OPTIONAL");
        String student = login(NORMAL).token();
        var metadataOnly = body(false);
        metadataOnly.put("pptPath", "/uploads/other.pdf");
        assertHttpStatusAndBodyCode(performPostJson("/submissions", student, metadataOnly), 200, 400);
        var incomplete = body(true);
        incomplete.remove("pptHash");
        assertThat(readJson(performPostJson("/submissions", student, incomplete)).path("code").asInt()).isEqualTo(400);
        var forged = body(true);
        forged.put("pptReceipt", forged.get("fileReceipt"));
        assertHttpStatusAndBodyCode(performPostJson("/submissions", student, forged), 200, 400);
        var missing = body(false);
        missing.remove("fileReceipt");
        assertHttpStatusAndBodyCode(performPostJson("/submissions", student, missing), 400, 400);
        assertThat(submit(student, false).path("submitCount").asInt()).isOne();
    }

    @Test
    void requiredAndDisabledAreEnforcedAgainstTheCurrentProject() throws Exception {
        configure("REQUIRED");
        String student = login(NORMAL).token();
        assertThat(readJson(performPostJson("/submissions", student, body(false))).path("code").asInt()).isEqualTo(400);
        var projectCallback = Map.of("projectId", "9002", "fileType", "project", "filePath", "/uploads/other.zip",
                "originalFileName", "other.zip", "size", 42, "fileHash", "b".repeat(64));
        assertHttpStatusAndBodyCode(performPostJson("/submissions/callback", student, projectCallback), 200, 400);
        var first = submit(student, true);
        configure("OPTIONAL");
        assertHttpStatusAndBodyCode(performPostJson("/submissions/callback", student, projectCallback), 200, 400);
        configure("DISABLED");
        assertHttpStatusAndBodyCode(performPostJson("/submissions", student, body(true)), 200, 400);
        var callback = Map.of("projectId", "9002", "fileType", "ppt", "filePath", "/uploads/other.pdf",
                "originalFileName", "other.pdf", "size", 42, "fileHash", "b".repeat(64));
        assertHttpStatusAndBodyCode(performPostJson("/submissions/callback", student, callback), 200, 400);
        var prev = readJson(performGet("/submissions/my?projectId=9002", student)).path("data");
        assertThat(prev.path("pptPath")).isEqualTo(first.path("pptPath"));
        var current = submit(student, false);
        assertThat(current.hasNonNull("pptPath")).isFalse();
        assertThat(current.path("submitCount").asInt()).isEqualTo(2);

        configure("REQUIRED");
        assertHttpStatusAndBodyCode(performPostJson("/submissions/callback", student, projectCallback), 200, 400);
        assertHttpStatusAndBodyCode(performPostJson("/submissions/callback", student, callback), 200, 400);
        var unchanged = readJson(performGet("/submissions/my?projectId=9002", student)).path("data");
        assertThat(unchanged.path("filePath")).isEqualTo(current.path("filePath"));
        assertThat(unchanged.hasNonNull("pptPath")).isFalse();
        assertThat(unchanged.path("submitCount").asInt()).isEqualTo(2);
        assertThat(submit(student, true).path("submitCount").asInt()).isEqualTo(3);
        assertHttpStatusAndBodyCode(performPostJson("/submissions/callback", student, projectCallback), 200, 400);
        var matching = Map.of("projectId", "9002", "fileType", "project", "filePath", "/uploads/work.zip",
                "originalFileName", "work.zip", "size", 100, "fileHash", "a".repeat(64));
        var notification = performPostJson("/submissions/callback", student, matching);
        assertHttpStatusAndBodyCode(notification, 200, 200);
        assertThat(readJson(notification).at("/data/filePath").asText()).isEqualTo("/uploads/work.zip");
        assertThat(readJson(notification).at("/data/submitCount").asInt()).isEqualTo(3);
    }
}
