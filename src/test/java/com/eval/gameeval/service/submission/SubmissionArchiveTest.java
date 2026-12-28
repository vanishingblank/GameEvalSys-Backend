package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.models.entity.SubmissionRecord;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubmissionArchiveTest {
    @TempDir Path root;

    @Test
    void lateReportAndBusinessCodeSurviveLargeRepositoryWithoutNamesOrNoise() throws Exception {
        try (var zip = archive()) {
            for (String tool : List.of("AGENTS", "CLAUDE", "GEMINI")) {
                entry(zip, tool + ".md", "irrelevant".repeat(2200));
            }
            for (int i = 0; i < 933; i++) entry(zip, "node_modules/lib" + i + ".js", "dependency");
            entry(zip, "src/internalName.java", "class TaskScheduler { void allocate() {} }");
            entry(zip, "README.md", "项目架构和实现说明");
            entry(zip, "privateName/实训报告.docx", report());
            entry(zip, "app.vue", "const refreshCourse = () => {}");
        }
        var extracted = extract();
        assertThat(extracted.text()).contains("业务调度说明", "任务验证结果", "TaskScheduler", "项目架构",
                        "refreshCourse", "答辩演示", "【P939-")
                .doesNotContain("irrelevant", "dependency", "internalName", "privateName", "markerPerson",
                        "markerTeacher", "markerScore", "markerMember")
                .hasSizeLessThanOrEqualTo(20000);
        assertThat(extracted.coverage()).contains("共940个文件", "提取4个", "筛除936个", "选入4/4");
        assertThat(extracted.limitations()).isNotEmpty();
    }

    @Test
    void relativeRootPrefixesPreserveOrdinaryFilesAndDoNotBypassFilters() throws Exception {
        try (var zip = archive()) {
            entry(zip, "././报告.txt", "项目分析结论");
            entry(zip, ".\\src\\Task.java", "class Task {}");
            entry(zip, "./.env.json", "privateMarker");
            entry(zip, "./../escape.txt", "privateMarker");
            entry(zip, "./readme.md", "privateMarker");
            entry(zip, "README.md", "privateMarker");
        }
        var extracted = extract();
        assertThat(extracted.text()).contains("项目分析结论", "class Task", "【P1-", "【P2-")
                .doesNotContain("privateMarker");
        assertThat(extracted.coverage()).contains("提取2个", "筛除4个");
    }

    @Test
    void skipsHostileOversizedAndMalformedEntriesWithoutDiscardingGoodFiles() throws Exception {
        try (var zip = archive()) {
            entry(zip, "../escape.txt", "unsafe");
            entry(zip, "C:\\home\\unsafe.txt", "unsafe");
            entry(zip, "tmp/../x.java", "unsafe");
            entry(zip, "/outside.txt", "unsafe");
            entry(zip, "conf/.env.json", "unsafe");
            entry(zip, "package-lock.json", "unsafe");
            entry(zip, "src/application.yml", "unsafe");
            entry(zip, "docs/报告.docx", "invalid");
            entry(zip, "report.txt", new byte[5 * 1024 * 1024 + 1]);
            entry(zip, "src/dup.py", "unsafe");
            entry(zip, "src\\dup.py", "unsafe");
            entry(zip, "src/core.py", "def allocate():\n  return 8\napi_key = 'secretMarker'");
        }
        var extracted = extract();
        assertThat(extracted.text()).contains("def allocate", "答辩演示").doesNotContain("unsafe", "secretMarker");
        assertThat(extracted.limitations()).isNotEmpty();
        assertThat(root.resolve("src")).doesNotExist();
    }

    @Test
    void archiveTextAndDefenseRespectCombinedLimitIncludingHeaders() throws Exception {
        try (var zip = archive()) {
            for (int i = 0; i < 300; i++) entry(zip, "src/Task" + i + ".java", ("class Task" + i + " {}\n").repeat(100));
        }
        assertThat(extract(2000).text()).hasSizeLessThanOrEqualTo(2000).contains("答辩演示");
        assertThat(extract(32000).text()).hasSizeBetween(28000, 32000).contains("答辩演示");
        var extracted = extract();
        assertThat(extracted.text()).hasSizeLessThanOrEqualTo(20000).contains("答辩演示");
        assertThat(extracted.coverage()).contains("提取250个", "限制50个");
        assertThat(extracted.limitations()).isNotEmpty();
    }

    @Test
    void keepsOnlyVerifiedEvidenceIdsWhenTheZipContainsNoReadableFiles() throws Exception {
        try (var zip = archive()) {
            entry(zip, "nested.zip", "untrusted");
            entry(zip, "src/.env.development.json", "untrusted");
        }
        var extracted = extract();
        assertThat(extracted.text()).doesNotContain("untrusted");
        assertThat(extracted.evidenceIds()).containsExactly("答辩文件");
        assertThat(extracted.coverage()).contains("跳过2个", "提取0个");
    }

    @Test
    void doesNotTrustEntryCrcAndContinuesReadingLaterFiles() throws Exception {
        try (var zip = archive()) {
            entry(zip, "report.txt", "badCrcMarker");
            entry(zip, "src/code.py", "def run_test(): pass");
        }
        var path = root.resolve("work.zip");
        byte[] data = Files.readAllBytes(path);
        ByteBuffer directory = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int first = directory.getInt(data.length - ZipEntry.ENDHDR + ZipEntry.ENDOFF);
        data[first + ZipEntry.CENCRC] ^= 1;
        Files.write(path, data);
        var extracted = extract();
        assertThat(extracted.text()).contains("def run_test").doesNotContain("badCrcMarker");
        assertThat(extracted.coverage()).contains("解析失败1个");
    }

    @Test
    void dependenciesDoNotBlockProjectOnlyScoringOrRenumberEvidence() throws Exception {
        try (var zip = archive()) {
            for (int i = 0; i < 23_249; i++) entry(zip, "web/node_modules/lib" + i + "/index.js", "dependency");
            for (int i = 0; i < 121; i++) entry(zip, "server/target/classes/" + i + ".json", "compiled");
            entry(zip, "web/src/main.ts", "export const courseScheduler = true;");
        }
        var project = root.resolve("work.zip");
        String before = hash(project);
        var result = extractProjectOnly();
        assertThat(result.text()).contains("courseScheduler", "【P23371-").doesNotContain("dependency", "compiled");
        assertThat(result.coverage()).contains("共23371个文件", "筛除23370个", "提取1个", "读取限制0个");
        assertThat(hash(project)).isEqualTo(before);
    }

    @Test
    void ignoresNestedBuildCachesButKeepsBusinessCodeWithSimilarNames() throws Exception {
        try (var zip = archive()) {
            for (String directory : List.of("node_modules", "TARGET", "build", ".gradle", ".m2", "out",
                    "generated-sources", "generated-test-sources", "site-packages", "__pypackages__",
                    "dist-packages", "CMakeFiles", "cmake-build-debug", "__pycache__", "obj", "vendor")) {
                entry(zip, "project\\server\\" + directory + "\\generated.js", "cacheMarker");
            }
            entry(zip, "server/src/cache/Cache.java", "class BusinessCache {}");
            entry(zip, "web/src/builder/Target.ts", "export const buildTarget = true;");
        }
        var result = extractProjectOnly();
        assertThat(result.text()).contains("BusinessCache", "buildTarget").doesNotContain("cacheMarker");
        assertThat(result.coverage()).contains("提取2个", "筛除16个");
    }

    @Test
    void countsOnlyEligibleFilesAtTheCandidateBoundary() throws Exception {
        try (var zip = archive()) {
            for (int i = 0; i < 10_000; i++) entry(zip, "d" + i + "/", "");
            for (int i = 0; i < 9_999; i++) entry(zip, "src/T" + i + ".java", "class T {}");
            entry(zip, "image.png", "image");
            entry(zip, "empty.py", "");
            entry(zip, "oversized.txt", new byte[5 * 1024 * 1024 + 1]);
            entry(zip, "dup.txt", "ambiguous");
            entry(zip, "./dup.txt", "ambiguous");
            entry(zip, "report.txt", "acceptedReport");
        }
        var result = extractProjectOnly();
        assertThat(result.text()).contains("acceptedReport").doesNotContain("ambiguous");
        assertThat(result.coverage()).contains("提取250个", "读取限制9751个", "无可用文本1个");
    }

    @Test
    void rejectsMoreThanTenThousandEligibleFilesBeforeReadingContent() throws Exception {
        try (var zip = archive()) {
            entry(zip, "report.txt", "untrusted");
            for (int i = 0; i < 10_000; i++) entry(zip, "src/T" + i + ".java", "class T {}");
        }
        assertThatThrownBy(this::extractProjectOnly)
                .isInstanceOf(SubmissionSourceException.class).extracting("code").isEqualTo("AI_SOURCE_LIMIT");
    }

    @Test
    void stillRejectsZip64EvenWhenTheOnlyCandidateIsSmall() throws Exception {
        try (var zip = archive()) {
            entry(zip, "report.txt", "untrusted");
            for (int i = 0; i < 65_534; i++) {
                var directory = new ZipEntry("node_modules/" + i + "/");
                directory.setMethod(ZipEntry.STORED);
                directory.setSize(0);
                directory.setCrc(0);
                zip.putNextEntry(directory);
                zip.closeEntry();
            }
        }
        assertThatThrownBy(this::extractProjectOnly)
                .isInstanceOf(SubmissionSourceException.class).extracting("code").isEqualTo("AI_SOURCE_LIMIT");
    }

    @Test
    void skipsOversizedCentralDirectoryEvenWhenMostEntriesAreIgnored() throws Exception {
        try (var zip = archive()) {
            entry(zip, "report.txt", "untrusted");
            String prefix = "node_modules/" + "x".repeat(950);
            for (int i = 0; i < 8_500; i++) entry(zip, prefix + i + "/", "");
        }
        var result = extract();
        assertThat(result.text()).contains("答辩演示").doesNotContain("untrusted");
        assertThat(result.coverage()).contains("项目文件超过读取限制");
    }

    @Test
    void emptyFilesAreCountedSeparatelyFromReadLimits() throws Exception {
        try (var zip = archive()) {
            entry(zip, "__init__.py", "");
            entry(zip, "main.py", "print('hello')");
        }
        var result = extract();
        assertThat(result.coverage()).contains("提取1个", "读取限制0个", "无可用文本1个");
        assertThat(result.limitations()).anySatisfy(message -> assertThat(message).contains("无可用文本1个"));
    }

    @Test
    void opensAtMostTwelveOfficeOrPdfFilesButStillReadsSourceCode() throws Exception {
        byte[] doc = report();
        try (var zip = archive()) {
            for (int i = 1; i <= 13; i++) entry(zip, "report" + i + ".docx", doc);
            entry(zip, "main.py", "print('hello')");
        }
        var result = extract();
        assertThat(result.coverage()).contains("提取13个", "读取限制1个", "报告1/12", "源码1/1");
        assertThat(result.text()).contains("业务调度说明", "print('hello')");
    }

    @Test
    void chargesTheFullReadBudgetEvenForBinaryTextFiles() throws Exception {
        try (var zip = archive()) {
            byte[] binary = new byte[5 * 1024 * 1024];
            for (int i = 0; i < 5; i++) entry(zip, i + ".txt", binary);
            entry(zip, "z.txt", "pastLimit");
        }
        var result = extract();
        assertThat(result.text()).doesNotContain("pastLimit");
        assertThat(result.coverage()).contains("解析失败5个", "限制1个");
    }

    @Test
    void unsupportedOnlyZipDoesNotBecomeASizeErrorBecauseOfItsCoverageLabel() throws Exception {
        try (var zip = archive()) {
            entry(zip, "image.png", "unreadable");
        }
        var file = root.resolve("work.zip");
        AiProperties settings = new AiProperties();
        settings.setSubmissionUploadDir(root.toString());
        var record = new SubmissionRecord().setFilePath("/uploads/work.zip").setFileOriginalName("project.zip")
                .setFileSize(Files.size(file)).setFileHash(hash(file))
                .setPptPath("/uploads/work.zip").setPptOriginalName("defense.zip")
                .setPptSize(Files.size(file)).setPptHash(hash(file));
        assertThatThrownBy(() -> new SubmissionContentExtractor(settings).extract(record))
                .isInstanceOf(SubmissionSourceException.class).extracting("code").isEqualTo("AI_SOURCE_UNSUPPORTED");
    }

    private ZipOutputStream archive() throws IOException {
        return new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(root.resolve("work.zip"))));
    }

    private SubmissionContentExtractor.Extracted extractProjectOnly() throws Exception {
        var settings = new AiProperties();
        settings.setSubmissionUploadDir(root.toString());
        var project = root.resolve("work.zip");
        return new SubmissionContentExtractor(settings).extract(new SubmissionRecord()
                .setFilePath("/uploads/work.zip").setFileOriginalName("work.zip")
                .setFileSize(Files.size(project)).setFileHash(hash(project)));
    }

    private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
        entry(zip, name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    private byte[] report() throws IOException {
        try (var doc = new XWPFDocument(); var out = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("指导教师：markerTeacher");
            doc.createParagraph().createRun().setText("小组成员：markerMember 123456789012");
            doc.createParagraph().createRun().setText("业务调度说明");
            doc.createTable(1, 1).getRow(0).getCell(0).setText("任务验证结果");
            doc.createTable(1, 1).getRow(0).getCell(0).setText("学号 姓名 markerPerson");
            doc.createTable(1, 1).getRow(0).getCell(0).setText("满分 学生自评 markerScore");
            doc.write(out);
            return out.toByteArray();
        }
    }

    private SubmissionContentExtractor.Extracted extract() throws Exception {
        return extract(20000);
    }

    private SubmissionContentExtractor.Extracted extract(int limit) throws Exception {
        AiProperties settings = new AiProperties();
        settings.setSubmissionUploadDir(root.toString());
        settings.setSubmissionMaterialMaxChars(limit);
        var project = root.resolve("work.zip");
        var defense = Files.writeString(root.resolve("talk.txt"), "答辩演示".repeat(3500));
        return new SubmissionContentExtractor(settings).extract(new SubmissionRecord()
                .setFilePath("/uploads/work.zip").setFileOriginalName("work.zip")
                .setFileSize(Files.size(project)).setFileHash(hash(project))
                .setPptPath("/uploads/talk.txt").setPptOriginalName("talk.txt")
                .setPptSize(Files.size(defense)).setPptHash(hash(defense)));
    }

    private static String hash(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
}
