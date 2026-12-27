package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.models.entity.SubmissionRecord;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTextBox;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SubmissionContentExtractorTest {
    @TempDir
    Path root;
    private SubmissionContentExtractor extractor;

    @BeforeEach
    void setUp() {
        AiProperties settings = new AiProperties();
        settings.setSubmissionUploadDir(root.toString());
        extractor = new SubmissionContentExtractor(settings);
    }

    @Test
    void extractsPdfAndDocxWithSizeAndHashVerified() throws Exception {
        byte[] pdf = pdf("Software engineering final report: task scheduler");
        byte[] docx = docx("答辩材料：系统设计与演示");
        write("project.pdf", pdf);
        write("defense.docx", docx);

        SubmissionContentExtractor.Extracted extracted = extractor.extract(record(
                fields("project.pdf", pdf, "project.pdf"), fields("defense.docx", docx, "defense.docx")));

        assertThat(extracted.text()).contains("task scheduler", "系统设计与演示");
        assertThat(extracted.limitations()).isEmpty();
    }

    @Test
    void projectOnlyZipDisclosesMissingDefenseWithoutInventingEvidence() throws Exception {
        byte[] archive = zipFile("report.txt", "任务调度流程【答辩文件】".getBytes(StandardCharsets.UTF_8));
        write("report.zip", archive);
        var record = projectOnly(fields("report.zip", archive, "report.zip"));
        var result = extractor.extract(record);

        assertThat(result.text()).contains("任务调度流程", "【P1-1】").doesNotContain("【答辩文件】");
        assertThat(result.evidenceIds()).containsExactly("P1-1");
        assertThat(result.coverage()).contains("未提交答辩材料", "教师核实").doesNotContain("D 为答辩包");
        assertThat(result.limitations()).anySatisfy(note -> assertThat(note).contains("未提交答辩材料", "教师核实"));
        String projectHash = SubmissionGradeHash.of(record);
        record.setPptPath("/uploads/outline.pdf").setPptOriginalName("outline.pdf")
                .setPptHash("a".repeat(64)).setPptSize(200L);
        assertThat(SubmissionGradeHash.of(record)).isNotEqualTo(projectHash);
        assertThat(SubmissionGradeHash.of(projectOnly(fields("report.zip", archive, "report.zip"))))
                .isEqualTo(projectHash);
    }

    @Test
    void directProjectWithoutSlidesCanReferenceOnlyItsOwnContent() throws Exception {
        byte[] document = pdf("task scheduler");
        write("report.pdf", document);
        var result = extractor.extract(projectOnly(fields("report.pdf", document, "report.pdf")));
        assertThat(result.text()).contains("task scheduler").doesNotContain("【答辩文件】");
        assertThat(result.evidenceIds()).containsExactly("项目文件");
        assertThat(result.coverage()).contains("未提交答辩材料");
    }

    @Test
    void absentSlidesDoNotMaskAnUnreadableProjectOrAnArchiveLimit() throws Exception {
        byte[] unsupported = zipFile("binary.png", new byte[]{1});
        write("binary.zip", unsupported);
        var unsupportedProject = projectOnly(fields("binary.zip", unsupported, "binary.zip"));
        assertThatThrownBy(() -> extractor.extract(unsupportedProject))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_UNSUPPORTED");

        byte[] oversized = zipFile("large.txt", new byte[5 * 1024 * 1024 + 1]);
        write("oversized.zip", oversized);
        var oversizedProject = projectOnly(fields("oversized.zip", oversized, "oversized.zip"));
        assertThatThrownBy(() -> extractor.extract(oversizedProject))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_LIMIT");
    }

    @Test
    void partialDefenseMetadataIsNotAnOmittedAttachment() throws Exception {
        byte[] text = "project".getBytes(StandardCharsets.UTF_8);
        write("report.txt", text);
        Fields project = fields("report.txt", text, "report.txt");
        for (var partial : new SubmissionRecord[]{
                projectOnly(project).setPptPath(project.path()), projectOnly(project).setPptHash(project.hash()),
                projectOnly(project).setPptSize(project.size()), projectOnly(project).setPptOriginalName("slides.txt"),
                record(project, project).setPptOriginalName(null)}) {
            assertThatThrownBy(() -> extractor.extract(partial))
                    .isInstanceOf(SubmissionSourceException.class)
                    .extracting("code").isEqualTo("AI_SOURCE_UNAVAILABLE");
        }
    }

    @Test
    void keepsDocxDocumentOrderAndOmitsIdentityAndSelfAssessmentTables() throws Exception {
        byte[] report;
        try (var doc = new XWPFDocument(); var output = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("验证步骤");
            doc.createTable(1, 1).getRow(0).getCell(0).setText("测试通过");
            doc.createParagraph().createRun().setText("项目总结");
            var roster = doc.createTable(2, 1);
            roster.getRow(0).getCell(0).setText("姓 名");
            roster.getRow(1).getCell(0).setText("markerPerson");
            var self = doc.createTable(2, 2);
            self.getRow(0).getCell(0).setText("满分");
            self.getRow(0).getCell(1).setText("自评");
            self.getRow(1).getCell(1).setText("markerScore");
            doc.write(output);
            report = output.toByteArray();
        }
        byte[] defense = "现场演示".getBytes(StandardCharsets.UTF_8);
        write("report.docx", report);
        write("talk.txt", defense);
        var result = extractor.extract(record(fields("report.docx", report, "report.docx"),
                fields("talk.txt", defense, "talk.txt")));
        assertThat(result.text()).containsSubsequence("验证步骤", "测试通过", "项目总结", "现场演示")
                .doesNotContain("markerPerson", "markerScore");
    }

    @Test
    void extractsTextAndDocumentFromZipWithoutWritingEntries() throws Exception {
        byte[] doc = docx("压缩包内的 Word 说明");
        ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(zipBytes)) {
            zip.putNextEntry(new ZipEntry("README.md"));
            zip.write("# 提交说明\n已实现登录和任务看板".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("src/Main.java"));
            zip.write("public class Main { public static void main(String[] args) {} }".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("docs/design.docx"));
            zip.write(doc);
            zip.closeEntry();
        }
        byte[] zip = zipBytes.toByteArray();
        byte[] txt = "答辩稿文本".getBytes(StandardCharsets.UTF_8);
        write("bundle.zip", zip);
        write("notes.txt", txt);

        var extracted = extractor.extract(record(
                fields("bundle.zip", zip, "bundle.zip"), fields("notes.txt", txt, "notes.txt")));

        assertThat(extracted.text()).contains("已实现登录和任务看板", "class Main", "压缩包内的 Word 说明", "答辩稿文本");
    }

    @Test
    void mixedZipAndPptxIssueEachHeadingExactlyOnce() throws Exception {
        byte[] archive = zipFile("report.txt", "项目说明【答辩文件】正文".getBytes(StandardCharsets.UTF_8));
        byte[] slides = pptx("【P1-1】报告 txt\n演示【项目文件】【D2-1】");
        write("project.zip", archive);
        write("slides.pptx", slides);
        var result = extractor.extract(record(fields("project.zip", archive, "project.zip"),
                fields("slides.pptx", slides, "slides.pptx")));
        assertThat(result.evidenceIds()).containsExactly("P1-1", "答辩文件");
        assertThat(result.text()).containsOnlyOnce("【P1-1】").containsOnlyOnce("【项目文件】")
                .containsOnlyOnce("【答辩文件】").doesNotContain("【D2-1】")
                .contains("项目说明［答辩文件］正文", "［P1-1］报告 txt", "演示［项目文件］［D2-1］");
    }

    @Test
    void sparsePdfDisclosesUnreadPagesForArchiveAndDirectMaterials() throws Exception {
        for (int pages : new int[]{100, 101}) {
            byte[] document;
            try (var doc = org.apache.pdfbox.Loader.loadPDF(pdf("visibleFirst"));
                 var last = org.apache.pdfbox.Loader.loadPDF(pdf("finalMarker"));
                 var out = new ByteArrayOutputStream()) {
                for (int i = 2; i < pages; i++) doc.addPage(new PDPage());
                doc.importPage(last.getPage(0));
                doc.save(out);
                document = out.toByteArray();
            }
            var archive = zipFile("report.pdf", document);
            write("project.zip", archive);
            write("defense.pdf", document);
            var result = extractor.extract(record(fields("project.zip", archive, "project.zip"),
                    fields("defense.pdf", document, "defense.pdf")));
            assertThat(result.text()).contains("visibleFirst");
            if (pages == 100) {
                assertThat(result.text()).contains("finalMarker");
                assertThat(result.limitations()).isEmpty();
            } else {
                assertThat(result.text()).doesNotContain("finalMarker");
                assertThat(result.limitations()).hasSize(2).allSatisfy(message ->
                        assertThat(message).contains("PDF 仅读前100页"));
                assertThat(result.coverage()).containsSubsequence("项目文件", "PDF 仅读前100页",
                        "答辩文件", "PDF 仅读前100页");
            }
        }
    }

    @Test
    void extractsPptPptxXlsAndXlsx() throws Exception {
        byte[] pptx = pptx("现代演示文稿：项目架构说明");
        byte[] xlsx = workbook("现代电子表格：任务清单", true);
        write("slides.pptx", pptx);
        write("scores.xlsx", xlsx);

        var modern = extractor.extract(record(
                fields("slides.pptx", pptx, "slides.pptx"), fields("scores.xlsx", xlsx, "scores.xlsx")));
        assertThat(modern.text()).contains("现代演示文稿", "现代电子表格", "任务清单");
        assertThat(modern.limitations()).isEmpty();

        byte[] ppt = ppt("旧版演示文稿：答辩要点");
        byte[] xls = workbook("旧版电子表格：评分汇总", false);
        write("slides.ppt", ppt);
        write("scores.xls", xls);

        var legacy = extractor.extract(record(
                fields("slides.ppt", ppt, "slides.ppt"), fields("scores.xls", xls, "scores.xls")));
        assertThat(legacy.text()).contains("旧版演示文稿", "旧版电子表格", "评分汇总");
        assertThat(legacy.limitations()).isEmpty();
    }

    @Test
    void rejectsMissingFileAndHashMismatch() throws Exception {
        byte[] pdf = pdf("real content");
        write("project.pdf", pdf);
        SubmissionRecord wrong = record(fields("project.pdf", pdf, "project.pdf"),
                fields("project.pdf", pdf, "project.pdf"));
        wrong.setFileHash("0".repeat(64));

        assertThatThrownBy(() -> extractor.extract(wrong))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_UNVERIFIED");

        SubmissionRecord missing = record(fields("missing.pdf", pdf, "missing.pdf"),
                fields("project.pdf", pdf, "project.pdf"));
        assertThatThrownBy(() -> extractor.extract(missing))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_UNAVAILABLE");
    }

    @Test
    void rejectsTraversalAndOutsideSymlink() throws Exception {
        byte[] pdf = pdf("content");
        write("project.pdf", pdf);
        SubmissionRecord traversal = record(fields("../secret.pdf", pdf, "project.pdf"),
                fields("project.pdf", pdf, "project.pdf"));
        assertThatThrownBy(() -> extractor.extract(traversal))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_UNVERIFIED");

        Path outside = Files.createTempFile("outside-", ".pdf");
        Files.write(outside, pdf);
        try {
            Files.createSymbolicLink(root.resolve("link.pdf"), outside);
            SubmissionRecord link = record(fields("link.pdf", pdf, "project.pdf"),
                    fields("project.pdf", pdf, "project.pdf"));
            assertThatThrownBy(() -> extractor.extract(link))
                    .isInstanceOf(SubmissionSourceException.class)
                    .extracting("code").isEqualTo("AI_SOURCE_UNAVAILABLE");
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void unsupportedFormatFallsBackToReadableOtherFileAndNotesLimitation() throws Exception {
        byte[] pdf = pdf("graded report");
        write("project.pdf", pdf);
        byte[] rar = new byte[]{1, 2, 3};
        write("defense.rar", rar);
        var extracted = extractor.extract(record(
                fields("project.pdf", pdf, "project.pdf"), fields("defense.rar", rar, "defense.rar")));
        assertThat(extracted.text()).contains("graded report");
        assertThat(extracted.limitations()).anySatisfy(text -> assertThat(text).contains(".rar"));
    }

    @Test
    void oversizedFilesReportLimitWithoutReadingContent() throws Exception {
        Path large = root.resolve("large.txt");
        try (var channel = Files.newByteChannel(large,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(SubmissionContentExtractor.MAX_DIRECT_FILE_BYTES + 1024);
            channel.write(java.nio.ByteBuffer.wrap(new byte[]{1}));
        }
        long size = Files.size(large);
        String hash = sha256File(large);
        Fields fields = new Fields("/uploads/large.txt", hash, size, "large.txt");
        assertThatThrownBy(() -> extractor.extract(record(fields, fields)))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_LIMIT");
    }

    @Test
    void allUnsupportedFilesDoNotReturnEmptyContent() throws Exception {
        byte[] rar = new byte[]{1, 2, 3};
        write("project.rar", rar);
        write("defense.rar", rar);
        SubmissionRecord record = record(fields("project.rar", rar, "project.rar"),
                fields("defense.rar", rar, "defense.rar"));
        assertThatThrownBy(() -> extractor.extract(record))
                .isInstanceOf(SubmissionSourceException.class)
                .extracting("code").isEqualTo("AI_SOURCE_UNSUPPORTED");
    }

    private record Fields(String path, String hash, long size, String originalName) {}

    private Fields fields(String fileName, byte[] bytes, String originalName) throws Exception {
        return new Fields("/uploads/" + fileName, sha256(bytes), bytes.length, originalName);
    }

    private SubmissionRecord projectOnly(Fields project) {
        return new SubmissionRecord()
                .setId(1L).setProjectId(1L).setUserId(4L).setSubmitCount(1).setDescription("")
                .setFilePath(project.path()).setFileHash(project.hash()).setFileSize(project.size())
                .setFileOriginalName(project.originalName());
    }

    private SubmissionRecord record(Fields project, Fields ppt) {
        return projectOnly(project)
                .setPptPath(ppt.path()).setPptHash(ppt.hash()).setPptSize(ppt.size())
                .setPptOriginalName(ppt.originalName());
    }

    private void write(String name, byte[] bytes) throws Exception {
        Files.write(root.resolve(name), bytes);
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String sha256File(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[64 * 1024];
        try (var in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static byte[] zipFile(String name, byte[] data) throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(data);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static byte[] pdf(String text) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 700);
                content.showText(text);
                content.endText();
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pptx(String text) throws Exception {
        try (XMLSlideShow show = new XMLSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XSLFSlide slide = show.createSlide();
            XSLFTextBox box = slide.createTextBox();
            box.setText(text);
            show.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] ppt(String text) throws Exception {
        try (HSLFSlideShow show = new HSLFSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            HSLFSlide slide = show.createSlide();
            HSLFTextBox box = slide.createTextBox();
            box.setText(text);
            show.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] workbook(String text, boolean xlsx) throws Exception {
        try (Workbook workbook = xlsx ? new XSSFWorkbook() : new HSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("数据");
            Row row = sheet.createRow(0);
            row.createCell(0).setCellValue(text);
            workbook.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] docx(String text) throws Exception {
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph paragraph = document.createParagraph();
            paragraph.createRun().setText(text);
            document.write(out);
            return out.toByteArray();
        }
    }
}
