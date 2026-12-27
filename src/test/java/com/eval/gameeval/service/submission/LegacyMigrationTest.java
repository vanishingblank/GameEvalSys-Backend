package com.eval.gameeval.service.submission;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegacyMigrationTest {
    private static final String HASH = "ab".repeat(32);

    @Test
    void legacyPathsMapToOneLowercaseContentKeyWithoutChangingTheDatabasePath() {
        for (String path : new String[]{"/uploads/2026/12/21/代码.zip", "/uploads/old.pdf"}) {
            assertThat(SubmissionStorage.objectKey(path, "AB".repeat(32), 17L))
                    .isEqualTo("objects/v1/legacy/" + HASH);
        }
        String nativeKey = "objects/v1/2026/12/21/upload_20261221_0123456789abcdef0123456789abcdef.pdf";
        assertThat(SubmissionStorage.objectKey("/uploads/" + nativeKey, HASH, 17L)).isEqualTo(nativeKey);
    }

    @Test
    void legacyLookupRetainsPathBoundaryAndNeverAcceptsCustomObjectKeys() {
        for (String path : new String[]{"", "/", "/uploads/", "/uploads/.", "/uploads/a/../b",
                "/uploads/../other", "/uploads//etc/passwd", "/uploads/x\\y", "s3://bucket/key",
                "/uploads/objects/v1/legacy/" + HASH, "/uploads/objects/v2/name"}) {
            assertThatThrownBy(() -> SubmissionStorage.objectKey(path, HASH, 12L))
                    .isInstanceOf(SubmissionSourceException.class);
        }
        for (String hash : new String[]{"", "a", "x".repeat(64), HASH + "/../key"}) {
            assertThatThrownBy(() -> SubmissionStorage.objectKey("/uploads/old.zip", hash, 12L))
                    .isInstanceOf(SubmissionSourceException.class);
        }
        for (Long size : new Long[]{null, 0L, -1L, 5L * 1024 * 1024 * 1024 + 1}) {
            assertThatThrownBy(() -> SubmissionStorage.objectKey("/uploads/old.zip", HASH, size))
                    .isInstanceOf(SubmissionSourceException.class);
        }
    }

    @Test
    void missingUnknownAndAmbiguousCommandsDoNotInitializeStorageOrDatabase() {
        for (String[] args : new String[][]{{}, {"delete"}, {"copy", "verify"}}) {
            assertThat(LegacyMigration.run(args, null)).isEqualTo(2);
        }
    }

    @Test
    void emptyOrUnusableConfigurationFailsClosed() {
        for (String mode : new String[]{"inventory", "copy", "verify"}) {
            assertThat(LegacyMigration.run(new String[]{mode}, new MockEnvironment())).isEqualTo(2);
        }
        var env = new MockEnvironment().withProperty("MIGRATION_AFTER_ID", "12")
                .withProperty("MIGRATION_THROUGH_ID", "11");
        assertThat(LegacyMigration.run(new String[]{"copy"}, env)).isEqualTo(2);
    }
}
