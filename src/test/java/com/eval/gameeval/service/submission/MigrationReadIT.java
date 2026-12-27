package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 用恢复的只读目录和真实 RustFS 校验切换与回退，测试参数来自 smoke.sh --release。 */
class MigrationReadIT {
    @Test
    void verifyCutoverAndRollback() throws Exception {
        var settings = new AiProperties();
        var config = new SubmissionStorageConfig();
        for (String mode : List.of("local", "s3", "local")) {
            var env = new StandardEnvironment();
            env.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "cutover", java.util.Map.of("SUBMISSION_LEGACY_STORAGE", mode)));
            boolean local = mode.equals("local");
            settings.setSubmissionUploadDir(local ? "/restored" : "/no-original-volume");
            assertThat(Files.exists(Path.of(settings.getSubmissionUploadDir()))).isEqualTo(local);
            try (var storage = config.submissionStorage(settings, env)) {
                for (String row : Files.readAllLines(Path.of("/it/legacy.tsv"))) {
                    String[] file = row.split("\t");
                    long size = Long.parseLong(file[2]);
                    assertThat(storage.accepts(file[0], size)).isEqualTo(local);
                    try (var data = storage.openVerified(file[0], file[1], size)) {
                        assertThat(data.transferTo(OutputStream.nullOutputStream())).isEqualTo(size);
                    }
                }
            }
        }
    }
}
