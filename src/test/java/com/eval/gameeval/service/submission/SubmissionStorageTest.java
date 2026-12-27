package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.models.entity.SubmissionRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubmissionStorageTest {
    private static final String OBJECT =
            "objects/v1/2026/12/21/upload_20261221_0123456789abcdef0123456789abcdef.zip";

    @Test
    void disabledObjectStorageMustNeverReadLocalShadow(@TempDir Path root) throws Exception {
        AiProperties settings = new AiProperties();
        settings.setSubmissionUploadDir(root.toString());
        Path shadow = root.resolve(OBJECT);
        Files.createDirectories(shadow.getParent());
        byte[] contents = "material read from the wrong backend".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(shadow, contents);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(contents));
        var record = new SubmissionRecord().setFilePath("/uploads/" + OBJECT).setFileOriginalName("shadow.txt")
                .setFileHash(hash).setFileSize((long) contents.length);
        var extractor = new SubmissionContentExtractor(settings);
        assertThatThrownBy(() -> extractor.extract(record)).isInstanceOf(SubmissionSourceException.class);
    }

    @Test
    void rejectsUnknownModeMissingSettingsAndInvalidEndpointsWithoutLeakingValues() {
        var config = new SubmissionStorageConfig();
        var settings = new AiProperties();
        for (String mode : new String[]{"", "invalid", "s3"}) {
            assertThatThrownBy(() -> config.submissionStorage(settings,
                    new MockEnvironment().withProperty("SUBMISSION_STORAGE", mode)))
                    .isInstanceOf(IllegalStateException.class);
        }
        for (String endpoint : new String[]{"file:///tmp", "http://host/a/..", "https://host#x",
                "https://user:password@host", "https://host?query", "https://host:65536", "https://bad host"}) {
            assertThatThrownBy(() -> config.submissionStorage(settings,
                    properties().withProperty("SUBMISSION_S3_ENDPOINT", endpoint)))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Invalid SUBMISSION_S3_ENDPOINT").hasNoCause();
        }
        for (String bucket : new String[]{"UPPER", "one/other", "127.0.0.1", "a..b"}) {
            assertThatThrownBy(() -> config.submissionStorage(settings,
                    properties().withProperty("SUBMISSION_S3_BUCKET", bucket)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("SUBMISSION_S3_BUCKET");
        }
    }

    @Test
    void configuredObjectStorageAllowsOnlyBffKeysAndStillReadsLegacyFiles(@TempDir Path root) throws Exception {
        var settings = new AiProperties();
        settings.setSubmissionUploadDir(root.toString());
        var bytes = Files.writeString(root.resolve("legacy.txt"), "legacy").toFile();
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("legacy".getBytes()));
        try (var storage = new SubmissionStorageConfig().submissionStorage(settings, properties())) {
            String path = "/uploads/" + OBJECT;
            assertThat(storage.accepts(path, 100L)).isTrue();
            assertThat(storage.accepts(path, 5L * 1024 * 1024 * 1024 + 1)).isFalse();
            for (String invalid : new String[]{"v2/other.zip", "../legacy.txt", "v1/%2Fkey.zip",
                    "v1/2026/12/21/other.zip", "s3://bucket/key", "v1/2026/12/21/../../secret"}) {
                String candidate = "/uploads/objects/" + invalid;
                assertThat(storage.accepts(candidate, 6L)).isFalse();
                assertThatThrownBy(() -> storage.openVerified(candidate, hash, 6L))
                        .isInstanceOf(SubmissionSourceException.class);
            }
            try (var input = storage.openVerified("/uploads/legacy.txt", hash, bytes.length())) {
                assertThat(input.readAllBytes()).containsExactly("legacy".getBytes());
            }
            assertThat(bytes).exists();
        }
    }

    @Test
    void migratedLegacyStorageRequiresS3AndRejectsNewLocalReceipts() {
        var config = new SubmissionStorageConfig();
        var settings = new AiProperties();
        for (String mode : new String[]{"", "bad", "s3"}) {
            assertThatThrownBy(() -> config.submissionStorage(settings,
                    new MockEnvironment().withProperty("SUBMISSION_LEGACY_STORAGE", mode)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("SUBMISSION_LEGACY_STORAGE");
        }
        try (var storage = config.submissionStorage(settings,
                properties().withProperty("SUBMISSION_LEGACY_STORAGE", "s3"))) {
            assertThat(storage.accepts("/uploads/legacy.zip", 100L)).isFalse();
            assertThat(storage.accepts("/uploads/" + OBJECT, 100L)).isTrue();
        }
    }

    private MockEnvironment properties() {
        return new MockEnvironment().withProperty("SUBMISSION_STORAGE", "s3")
                .withProperty("SUBMISSION_S3_ENDPOINT", "http://127.0.0.1:1")
                .withProperty("SUBMISSION_S3_BUCKET", "test-bucket")
                .withProperty("SUBMISSION_S3_ACCESS_KEY", "unit-test")
                .withProperty("SUBMISSION_S3_SECRET_KEY", "unit-test");
    }
}
