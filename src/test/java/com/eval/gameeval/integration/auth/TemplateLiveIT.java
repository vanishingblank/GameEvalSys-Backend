package com.eval.gameeval.integration.auth;

import com.eval.gameeval.mapper.SubmissionRecordMapper;
import com.eval.gameeval.service.submission.SubmissionContentExtractor;
import com.eval.gameeval.service.submission.SubmissionRubricLoader;
import jakarta.annotation.Resource;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** 仅供 smoke.sh --release 使用。HTTP 线程需读取已提交的夹具，必须使用一次性数据库。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "app.ai.enabled=false", "app.ai.submission-enabled=false"})
@ActiveProfiles("test")
@Sql(scripts = {"/db/test-fixtures.sql", "/db/auth-fixtures.sql"})
class TemplateLiveIT {
    private static final Path EXCHANGE = Path.of("/it");
    @LocalServerPort private int port;
    @Resource private SubmissionRecordMapper submissions;
    @Resource private SubmissionContentExtractor extractor;
    @Resource private SubmissionRubricLoader rubrics;

    @BeforeAll
    static void isolatedStackOnly() {
        assertThat(System.getenv("SPRING_DATASOURCE_URL")).matches(
                "jdbc:mariadb://127[.]0[.]0[.]1:[0-9]+/gameeval_test[?]serverTimezone=Asia/Shanghai");
        assertThat(System.getenv("SPRING_DATA_REDIS_HOST")).isEqualTo("127.0.0.1");
        assertThat(System.getenv("SUBMISSION_S3_ENDPOINT")).matches("http://127[.]0[.]0[.]1:[0-9]+");
        assertThat(EXCHANGE.resolve("disposable")).isRegularFile();
    }

    @Test
    void validateSubmissionAfterLiveHttpFlow() throws Exception {
        try (var document = new PDDocument()) {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14);
                stream.newLineAtOffset(50, 700);
                stream.showText("GameEval synthetic defense");
                stream.endText();
            }
            document.save(EXCHANGE.resolve("defense.pdf").toFile());
        }
        Files.writeString(EXCHANGE.resolve("password"), BaseAuthWebIntegrationTest.PASSWORD);
        Files.writeString(EXCHANGE.resolve("port.tmp"), Integer.toString(port));
        Files.move(EXCHANGE.resolve("port.tmp"), EXCHANGE.resolve("port"), StandardCopyOption.ATOMIC_MOVE);
        long start = System.nanoTime();
        while (!Files.exists(EXCHANGE.resolve("done"))) {
            assertThat(System.nanoTime() - start).isLessThan(Duration.ofMinutes(4).toNanos());
            Thread.sleep(200);
        }
        var record = submissions.selectByUserAndProjectId(4L, 9002L);
        assertThat(record.getSubmitCount()).isEqualTo(2);
        assertThat(record.getStatus()).isEqualTo("scored");
        var result = extractor.extract(record, rubrics.load(9001L).orElseThrow());
        assertThat(result.text().length()).isGreaterThan(1000);
        assertThat(result.evidenceIds()).anyMatch(id -> id.startsWith("P"));
        assertThat(result.text().contains("GameEval synthetic defense")).isTrue();
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            assertThat(files.noneMatch(p -> p.getFileName().toString().startsWith("gameeval-submission-"))).isTrue();
        }
        System.out.printf("Template extraction PASS evidence=%d chars=%d%n",
                result.evidenceIds().size(), result.text().length());
    }
}
