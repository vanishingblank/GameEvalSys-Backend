package com.eval.gameeval.service.report.export;

import com.eval.gameeval.service.report.ReportContent;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.opc.TargetMode;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ReportExportServiceTest {
    private static final String REPORT_ID = "9007199254740993";
    private static final String AS_OF = "2026-12-24T14:30:10+08:00";
    private static final String SYNTHETIC_URL = "https://example.invalid/test";
    private final ReportExportService service = new ReportExportService();

    @Test
    void exportsFrozenChineseContentWithTheSameStructureAndNoExternalResources() throws IOException, InvalidFormatException {
        var content = new ReportContent(
                List.of("本次统计共有9条评分，其中8条有效。"),
                List.of("有效样本均分为81.25分。", "资料标记为" + SYNTHETIC_URL),
                List.of("建议复核评分标准与样本。"),
                List.of("评委R1：异常占比11.1%", "甲组得分率：—"),
                List.of("甲组低于项目水平15.0个百分点。"),
                List.of("按当前标准核对，未核实历史版本。"));
        var fragments = List.of("AI 统计报告", "报告编号：" + REPORT_ID, "统计截至时间：" + AS_OF,
                "AI 辅助生成，仅供教学参考，请结合原始统计人工复核。",
                "报告摘要", "本次统计共有9条评分，其中8条有效。",
                "整体分析", "有效样本均分为81.25分。", "资料标记为" + SYNTHETIC_URL,
                "教学建议", "建议复核评分标准与样本。",
                "样本与统计事实", "评委R1：异常占比11.1%", "甲组得分率：—",
                "复核线索", "甲组低于项目水平15.0个百分点。",
                "统计限制", "按当前标准核对，未核实历史版本。");

        assertInOrder(readWord(content), fragments);
        try (PDDocument pdf = readPdf(content)) {
            assertInOrder(new PDFTextStripper().getText(pdf), fragments);
            assertThat(pdf.getDocumentCatalog().getOpenAction()).isNull();
            assertThat(pdf.getDocumentCatalog().getNames()).isNull();
            for (PDPage page : pdf.getPages()) {
                assertThat(page.getAnnotations()).isEmpty();
                var fontNames = page.getResources().getFontNames();
                assertThat(fontNames).isNotEmpty();
                for (var name : fontNames) {
                    assertThat(page.getResources().getFont(name).isEmbedded()).isTrue();
                }
            }
            Path preview = Path.of("target", "report-export-preview.png");
            Files.createDirectories(preview.getParent());
            assertThat(ImageIO.write(new PDFRenderer(pdf).renderImageWithDPI(0, 130), "png", preview.toFile()))
                    .isTrue();
        }
    }

    @Test
    void wrapsLongChineseParagraphAndPreservesEveryStatisticsRowAcrossPages() throws IOException, InvalidFormatException {
        String paragraph = "段落开头" + "中文统计内容".repeat(520) + "段落结尾";
        List<String> rows = IntStream.rangeClosed(1, 130)
                .mapToObj(index -> "记录" + index + "：评委R1，均分81.25分，得分率—。")
                .toList();
        var content = new ReportContent(List.of(paragraph), List.of(), List.of(), rows, List.of(),
                List.of("本页报告保留全部统计样本。"));

        String word = readWord(content);
        assertInOrder(word, rows);
        assertThat(word).contains(paragraph);
        try (PDDocument pdf = readPdf(content)) {
            assertThat(pdf.getNumberOfPages()).isGreaterThan(2);
            var stripper = new PDFTextStripper();
            stripper.setEndPage(1);
            assertThat(withoutWhitespace(stripper.getText(pdf))).contains("段落开头").doesNotContain("段落结尾");
            stripper.setEndPage(pdf.getNumberOfPages());
            String extracted = stripper.getText(pdf);
            assertInOrder(extracted, rows);
            assertThat(withoutWhitespace(extracted).replaceAll("第[0-9]+页", "")).contains(paragraph);
        }
    }

    @Test
    void keepsFoldedStatisticsRowsTogetherWithinEachPdfPage() throws IOException {
        List<String> rows = IntStream.rangeClosed(1, 50)
                .mapToObj(index -> "统计记录" + index + "：" + "合成统计内容".repeat(index % 2 == 0 ? 18 : 10)
                        + "处理后均分81.25分。")
                .toList();
        var content = new ReportContent(List.of(), List.of(), List.of(), rows, List.of(), List.of());

        try (PDDocument pdf = readPdf(content)) {
            List<String> pages = readPdfPages(pdf);
            assertThat(pages).hasSizeGreaterThan(2);
            for (int index = 0; index < rows.size(); index++) {
                String row = rows.get(index);
                assertThat(pages).as("完整统计行 %d", index + 1).anyMatch(page -> page.contains(row));
            }
            assertInOrder(String.join("\n", pages), rows);
        }
    }

    @Test
    void allowsStatisticsRowsTallerThanOnePdfPageToContinue() throws IOException {
        String row = "统计行开头" + "合成统计内容".repeat(520) + "统计行结尾";
        var content = new ReportContent(List.of(), List.of(), List.of(), List.of(row), List.of(), List.of());

        try (PDDocument pdf = readPdf(content)) {
            List<String> pages = readPdfPages(pdf);
            assertThat(pages.get(0)).contains("统计行开头").doesNotContain("统计行结尾");
            assertThat(pages.subList(1, pages.size())).anyMatch(page -> page.contains("统计行结尾"));
        }
    }

    @Test
    void unsupportedPdfGlyphKeepsTheRestOfTheReportReadable() throws IOException, InvalidFormatException {
        var content = new ReportContent(List.of("合成符号🧪以及81.25分"), List.of(), List.of(),
                List.of("得分率—"), List.of(), List.of());

        assertThat(readWord(content)).contains("合成符号🧪以及81.25分");
        try (PDDocument pdf = readPdf(content)) {
            assertThat(withoutWhitespace(new PDFTextStripper().getText(pdf)))
                    .contains("合成符号[U+1F9EA]以及81.25分", "得分率—");
        }
    }

    @Test
    void rejectsUnknownOrNonCanonicalFormats() {
        var content = new ReportContent(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        for (String format : List.of("xlsx", "PDF", "", "docx ")) {
            assertThatIllegalArgumentException().isThrownBy(() -> service.export(REPORT_ID, AS_OF, content, format));
        }
    }

    private String readWord(ReportContent content) throws IOException, InvalidFormatException {
        byte[] bytes = service.export(REPORT_ID, AS_OF, content, "docx");
        try (var document = new XWPFDocument(new ByteArrayInputStream(bytes));
             var extractor = new XWPFWordExtractor(document)) {
            assertThat(document.getPackage().getRelationships())
                    .noneMatch(rel -> rel.getTargetMode() == TargetMode.EXTERNAL);
            for (var part : document.getPackage().getParts()) {
                if (!part.isRelationshipPart()) {
                    assertThat(part.getRelationships()).noneMatch(rel -> rel.getTargetMode() == TargetMode.EXTERNAL);
                }
            }
            return extractor.getText();
        }
    }

    private PDDocument readPdf(ReportContent content) throws IOException {
        return Loader.loadPDF(service.export(REPORT_ID, AS_OF, content, "pdf"));
    }

    private List<String> readPdfPages(PDDocument pdf) throws IOException {
        var stripper = new PDFTextStripper();
        var pages = new ArrayList<String>();
        for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
            stripper.setStartPage(page);
            stripper.setEndPage(page);
            pages.add(withoutWhitespace(stripper.getText(pdf)));
        }
        return pages;
    }

    private static void assertInOrder(String extracted, List<String> fragments) {
        String text = withoutWhitespace(extracted);
        int next = 0;
        for (String fragment : fragments) {
            String expected = withoutWhitespace(fragment);
            int found = text.indexOf(expected, next);
            assertThat(found).as("next report fragment: %s", fragment).isGreaterThanOrEqualTo(next);
            next = found + expected.length();
        }
    }

    private static String withoutWhitespace(String text) {
        return text.replaceAll("\\s+", "");
    }
}
