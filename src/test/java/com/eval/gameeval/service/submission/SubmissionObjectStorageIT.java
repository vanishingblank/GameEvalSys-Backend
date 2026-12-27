package com.eval.gameeval.service.submission;

import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import com.eval.gameeval.mapper.SubmissionRecordMapper;
import jakarta.annotation.Resource;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 显式运行 -Dtest=SubmissionObjectStorageIT -Dsubmission.manifest=...，清单取自 BFF 的 S3 直传和分片测试。 */
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class SubmissionObjectStorageIT extends BaseAuthWebIntegrationTest {
    @Resource private SubmissionRecordMapper submissions;
    @Resource private JdbcTemplate db;
    @Resource private SqlSessionTemplate sqlSession;
    @Resource private SubmissionContentExtractor extractor;
    @Resource private SubmissionStorage storage;

    private record Entry(String filePath, String fileHash, long size, String fileReceipt) {
        @Override public String toString() { return filePath; }
    }

    @Test
    void authenticatedDownloadAndExtractionReadBothBffObjects() throws Exception {
        Entry[] entries = objectMapper.readValue(Path.of(System.getProperty("submission.manifest")).toFile(), Entry[].class);
        assertThat(entries).hasSize(2).extracting(Entry::filePath).doesNotHaveDuplicates();
        var before = temporaryFiles();
        String owner = login(NORMAL).token();
        String other = login(NORMAL2).token();
        var update = performPutJson("/projects/9002", login(ADMIN).token(), Map.of(
                "allowSubmission", true, "enableResubmit", true, "submissionPptMode", "OPTIONAL"));
        assertHttpStatusAndBodyCode(update, 200, 200);
        String id = null;
        int count = 0;
        for (Entry file : entries) {
            assertThat(file.filePath()).startsWith("/uploads/objects/v1/").endsWith(".zip");
            var result = performPostJson("/submissions", owner, Map.of("projectId", "9002",
                    "filePath", file.filePath(), "fileHash", file.fileHash(), "fileSize", file.size(),
                    "fileReceipt", file.fileReceipt(), "fileOriginalName", "game.zip"));
            assertHttpStatusAndBodyCode(result, 200, 200);
            var data = readJson(result).required("data");
            assertThat(data.required("submitCount").asInt()).isEqualTo(++count);
            assertThat(data.required("id").isTextual()).isTrue();
            if (id == null) id = data.required("id").asText();
            assertThat(data.required("id").asText()).isEqualTo(id);
            String url = "/submissions/" + id + "/files/project";
            assertHttpStatusAndBodyCode(performGet(url, other), 404, 404);
            var response = performGet(url, owner).getResponse();
            assertThat(response.getStatus()).isEqualTo(200);
            var bytes = response.getContentAsByteArray();
            assertThat(bytes.length).isEqualTo(file.size());
            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))).isEqualTo(file.fileHash());

            var record = submissions.selectByUserAndProjectId(4L, 9002L);
            assertThat(record.getFilePath()).isEqualTo(file.filePath());
            assertThat(record.getFileOriginalName()).isEqualTo("game.zip");
            assertThat(extractor.extract(record).text()).contains("GAMEEVAL_S3_SMOKE");
            assertThatThrownBy(() -> extractor.extract(record.setFileHash("0".repeat(64))))
                    .isInstanceOf(SubmissionSourceException.class).hasMessageContaining("内容与提交记录不一致");
            assertThatThrownBy(() -> storage.openVerified(file.filePath(), file.fileHash(), file.size() - 1))
                    .isInstanceOf(SubmissionSourceException.class).hasNoCause();
            assertThat(db.update("UPDATE submission_record SET file_hash=? WHERE id=?", "0".repeat(64), id)).isOne();
            sqlSession.clearCache();
            assertHttpStatusAndBodyCode(performGet(url, owner), 404, 404);
            assertThat(temporaryFiles()).isEqualTo(before);
        }
    }

    private Set<Path> temporaryFiles() throws Exception {
        try (var entries = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return entries.filter(path -> path.getFileName().toString().startsWith("gameeval-submission-"))
                    .collect(Collectors.toSet());
        }
    }
}
