package com.eval.gameeval.integration.service;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.integration.auth.BaseAuthWebIntegrationTest;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.http.ContentDisposition;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class SubmissionDownloadIntegrationTest extends BaseAuthWebIntegrationTest {
    @Resource private JdbcTemplate db;
    @Resource private SqlSessionTemplate sqlSession;
    @Resource private AiProperties settings;
    @TempDir Path root;
    private String previous;
    private static final String URL = "/submissions/9001/files/";
    private static final byte[] ZIP = {80, 75, 3, 4, 27, 9};
    private static final byte[] PDF = {37, 80, 68, 70, 45};

    @BeforeEach
    void seedFiles() throws Exception {
        previous = settings.getSubmissionUploadDir();
        settings.setSubmissionUploadDir(root.toString());
        Path date = Files.createDirectories(root.resolve("2026/12/07"));
        Files.write(date.resolve("work.zip"), ZIP);
        Files.write(date.resolve("slides.pdf"), PDF);
        changeRecord("""
                UPDATE submission_record SET file_path='/uploads/2026/12/07/work.zip',
                file_original_name='实训 源码.zip',file_hash=?,file_size=?,
                ppt_path='/uploads/2026/12/07/slides.pdf',ppt_original_name='slides.pdf',ppt_hash=?,ppt_size=?
                WHERE id=9001
                """, hash(ZIP), ZIP.length, hash(PDF), PDF.length);
    }

    private void changeRecord(String sql, Object... args) {
        assertThat(db.update(sql, args)).isOne();
        // 测试事务内多个 MockMvc 请求复用同一 SqlSession，直接 JDBC 写入不会清除 MyBatis 一级缓存。
        sqlSession.clearCache();
    }

    @AfterEach
    void restoreDirectory() {
        settings.setSubmissionUploadDir(previous);
    }

    private String hash(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    @Test
    void ownerAssignedReviewerAndManagersDownloadVerifiedBytes() throws Exception {
        for (String user : new String[]{NORMAL, SCORER, ADMIN, SUPER_ADMIN}) {
            String token = login(user).token();
            var response = performGet(URL + "project", token).getResponse();
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getContentType()).isEqualTo("application/octet-stream");
            assertThat(response.getContentAsByteArray()).containsExactly(ZIP);
            assertThat(response.getContentLengthLong()).isEqualTo(ZIP.length);
            assertThat(response.getHeader("Cache-Control")).contains("no-store");
            var disposition = ContentDisposition.parse(response.getHeader("Content-Disposition"));
            assertThat(disposition.isAttachment()).isTrue();
            assertThat(disposition.getFilename()).isEqualTo("实训 源码.zip");
            var slides = performGet(URL + "ppt", token).getResponse();
            assertThat(slides.getContentAsByteArray()).containsExactly(PDF);
            assertThat(ContentDisposition.parse(slides.getHeader("Content-Disposition")).getFilename()).isEqualTo("slides.pdf");
        }
    }

    @Test
    void checksRoleAndProjectAndIgnoresUntrustedParameters() throws Exception {
        assertHttpStatusAndBodyCode(performGet(URL + "project", null), 401, 401);
        for (String user : new String[]{NORMAL2, SCORER2}) {
            var result = performGet(URL + "project?userId=4&projectId=9002", login(user).token());
            assertHttpStatusAndBodyCode(result, 404, 404);
        }
        String token = login(ADMIN).token();
        assertHttpStatusAndBodyCode(performGet(URL + "file", token), 400, 400);
        assertHttpStatusAndBodyCode(performGet("/submissions/9919/files/ppt", token), 404, 404);
        changeRecord("UPDATE submission_record SET submit_count=0 WHERE id=9001");
        assertHttpStatusAndBodyCode(performGet(URL + "project", token), 404, 404);
    }

    @Test
    void rejectsMissingIncompleteTamperedAndRedirectedFiles() throws Exception {
        String token = login(ADMIN).token();
        changeRecord("UPDATE submission_record SET ppt_original_name=NULL WHERE id=9001");
        assertHttpStatusAndBodyCode(performGet(URL + "ppt", token), 404, 404);
        changeRecord("UPDATE submission_record SET ppt_size=NULL,ppt_hash=NULL,ppt_path=NULL WHERE id=9001");
        assertHttpStatusAndBodyCode(performGet(URL + "ppt", token), 404, 404);
        changeRecord("UPDATE submission_record SET file_size=file_size+1 WHERE id=9001");
        assertHttpStatusAndBodyCode(performGet(URL + "project", token), 404, 404);
        changeRecord("UPDATE submission_record SET file_size=file_size-1 WHERE id=9001");

        Path actual = root.resolve("2026/12/07/work.zip");
        Files.createSymbolicLink(root.resolve("shortcut.zip"), actual);
        Files.createSymbolicLink(root.resolve("alias"), actual.getParent());
        for (String path : new String[]{"/uploads/shortcut.zip", "/uploads/alias/work.zip",
                "/uploads/2026/../2026/12/07/work.zip", "/uploads/no.zip", actual.toString()}) {
            changeRecord("UPDATE submission_record SET file_path=? WHERE id=9001", path);
            var result = performGet(URL + "project", token);
            assertHttpStatusAndBodyCode(result, 404, 404);
            assertThat(result.getResponse().getContentAsString()).doesNotContain(path, root.toString());
            assertThat(result.getResponse().getHeader("Content-Disposition")).isNull();
        }
        changeRecord("UPDATE submission_record SET file_path='/uploads/2026/12/07/work.zip' WHERE id=9001");
        Files.write(actual, new byte[ZIP.length]);
        assertHttpStatusAndBodyCode(performGet(URL + "project", token), 404, 404);
    }
}
