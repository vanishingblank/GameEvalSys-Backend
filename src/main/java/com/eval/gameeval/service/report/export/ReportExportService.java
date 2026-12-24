package com.eval.gameeval.service.report.export;

import com.eval.gameeval.service.report.ReportContent;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class ReportExportService {
    private static final String PDF_FONT = "/fonts/GameEvalReportSC-Regular.ttf";
    private static final String WORD_FONT = "Microsoft YaHei";
    private static final String TITLE = "AI 统计报告";
    private static final String NOTICE = "AI 辅助生成，仅供教学参考，请结合原始统计人工复核。";

    public byte[] export(String reportId, String asOf, ReportContent content, String format) {
        if (!"docx".equals(format) && !"pdf".equals(format)) {
            throw new IllegalArgumentException("报告导出格式须为 docx 或 pdf");
        }
        var header = List.of(new Text(TITLE, Style.TITLE),
                new Text("报告编号：" + reportId, Style.META),
                new Text("统计截至时间：" + asOf, Style.META),
                new Text(NOTICE, Style.NOTICE));
        var sections = List.of(new Section("报告摘要", content.executiveSummary(), Style.BODY),
                new Section("整体分析", content.overallAnalysis(), Style.BODY),
                new Section("教学建议", content.teachingSuggestions(), Style.BODY),
                new Section("样本与统计事实", content.facts(), Style.FACT),
                new Section("复核线索", content.clues(), Style.BODY),
                new Section("统计限制", content.limitations(), Style.BODY));
        try {
            return "docx".equals(format) ? word(header, sections) : pdf(header, sections);
        } catch (IOException e) {
            throw new UncheckedIOException("无法生成报告文件", e);
        }
    }

    private byte[] word(List<Text> header, List<Section> sections) throws IOException {
        try (var document = new XWPFDocument(); var output = new ByteArrayOutputStream()) {
            for (Text text : header) {
                writeWord(document.createParagraph(), text.value(), text.style());
            }
            for (Section section : sections) {
                writeWord(document.createParagraph(), section.heading(), Style.HEADING);
                if (section.style() == Style.FACT && !section.lines().isEmpty()) {
                    writeWordFacts(document, section.lines());
                } else {
                    for (String line : section.lines()) {
                        writeWord(document.createParagraph(), line, section.style());
                    }
                }
            }
            var footer = document.createFooter(HeaderFooterType.DEFAULT).createParagraph();
            footer.setAlignment(ParagraphAlignment.CENTER);
            writeWord(footer, "第 ", Style.META);
            var pageField = footer.getCTP().addNewFldSimple();
            pageField.setInstr("PAGE");
            pageField.addNewR().addNewT().setStringValue("1");
            writeWord(footer, " 页", Style.META);

            document.write(output);
            return output.toByteArray();
        }
    }

    private void writeWordFacts(XWPFDocument document, List<String> facts) {
        XWPFTable table = document.createTable(facts.size(), 1);
        table.setWidth("100%");
        table.setCellMargins(60, 120, 60, 120);
        for (int index = 0; index < facts.size(); index++) {
            XWPFParagraph paragraph = table.getRow(index).getCell(0).getParagraphs().get(0);
            writeWord(paragraph, facts.get(index), Style.FACT);
        }
    }

    private void writeWord(XWPFParagraph paragraph, String text, Style style) {
        paragraph.setSpacingBefore(style.spaceBefore * 20);
        paragraph.setSpacingAfter(style.spaceAfter * 20);
        if (style == Style.TITLE || style == Style.HEADING) {
            paragraph.setKeepNext(true);
        }
        XWPFRun run = paragraph.createRun();
        run.setFontFamily(WORD_FONT);
        run.setFontFamily(WORD_FONT, XWPFRun.FontCharRange.eastAsia);
        run.setFontSize(style.size);
        run.setColor("%06X".formatted(style.color.getRGB() & 0xFFFFFF));
        run.setBold(style == Style.TITLE || style == Style.HEADING);
        String[] lines = plainText(text).split("\\R", -1);
        run.setText(lines[0]);
        for (int index = 1; index < lines.length; index++) {
            run.addBreak();
            run.setText(lines[index]);
        }
    }

    private byte[] pdf(List<Text> header, List<Section> sections) throws IOException {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream();
             InputStream input = ReportExportService.class.getResourceAsStream(PDF_FONT)) {
            if (input == null) {
                throw new IOException("报告中文字体资源缺失");
            }
            PDType0Font font = PDType0Font.load(document, input, true);
            try (var writer = new PdfWriter(document, font)) {
                for (Text text : header) {
                    writer.write(text.value(), text.style());
                }
                for (Section section : sections) {
                    writer.write(section.heading(), Style.HEADING);
                    for (String line : section.lines()) {
                        writer.write(line, section.style());
                    }
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static String plainText(String value) {
        StringBuilder text = new StringBuilder(value.length());
        value.codePoints().forEach(codePoint -> {
            if (codePoint == '\t') {
                text.append("    ");
            } else if (codePoint == '\n' || codePoint == '\r'
                    || codePoint >= 0x20 && codePoint <= 0xD7FF
                    || codePoint >= 0xE000 && codePoint <= 0xFFFD
                    || codePoint >= 0x10000) {
                text.appendCodePoint(codePoint);
            } else {
                text.append(glyphLabel(codePoint));
            }
        });
        return text.toString();
    }

    private static String glyphLabel(int codePoint) {
        return "[U+%04X]".formatted(codePoint);
    }

    private record Text(String value, Style style) {}

    private record Section(String heading, List<String> lines, Style style) {}

    private enum Style {
        TITLE(22, 0, 14, 0x162A42),
        META(10, 0, 3, 0x3A4B60),
        NOTICE(10, 4, 6, 0x3A4B60),
        HEADING(14, 12, 4, 0x174A70),
        BODY(11, 0, 4, 0x192436),
        FACT(11, 2, 4, 0x192436);

        private final int size;
        private final int spaceBefore;
        private final int spaceAfter;
        private final Color color;

        Style(int size, int spaceBefore, int spaceAfter, int color) {
            this.size = size;
            this.spaceBefore = spaceBefore;
            this.spaceAfter = spaceAfter;
            this.color = new Color(color);
        }
    }

    private static final class PdfWriter implements AutoCloseable {
        private static final float MARGIN = 52;
        private static final float BOTTOM = 58;
        private static final float PAGE_TOP = PDRectangle.A4.getHeight() - MARGIN;
        private static final float FACT_INSET = 7;
        private static final Color TABLE_RULE = new Color(0xCCD7E2);
        private final PDDocument document;
        private final PDType0Font font;
        private final Map<Integer, Glyph> glyphs = new HashMap<>();
        private PDPageContentStream stream;
        private float y;

        private PdfWriter(PDDocument document, PDType0Font font) {
            this.document = document;
            this.font = font;
        }

        private void write(String text, Style style) throws IOException {
            float leading = style.size * 1.5f;
            boolean factRow = style == Style.FACT;
            float inset = factRow ? FACT_INSET : 0;
            float maxWidth = (PDRectangle.A4.getWidth() - 2 * (MARGIN + inset)) * 1000 / style.size;
            var wrappedLines = new ArrayList<String>();
            for (String line : plainText(text).split("\\R", -1)) {
                wrapLine(line, maxWidth, wrappedLines);
            }
            float reserve = style.spaceBefore + leading;
            if (style == Style.HEADING) {
                reserve += Style.BODY.size * 1.5f;
            }
            if (factRow) {
                float rowHeight = style.spaceBefore + wrappedLines.size() * leading;
                if (rowHeight <= PAGE_TOP - BOTTOM) {
                    reserve = rowHeight;
                }
            }
            ensureRoom(reserve);
            y -= style.spaceBefore;
            for (String line : wrappedLines) {
                writeLine(line, style, inset, leading);
            }
            if (factRow) {
                stream.setStrokingColor(TABLE_RULE);
                stream.setLineWidth(0.5f);
                stream.moveTo(MARGIN, y + 4);
                stream.lineTo(PDRectangle.A4.getWidth() - MARGIN, y + 4);
                stream.stroke();
            }
            y -= style.spaceAfter;
        }

        private void wrapLine(String text, float maxWidth, List<String> lines) throws IOException {
            BreakIterator boundaries = BreakIterator.getLineInstance(Locale.SIMPLIFIED_CHINESE);
            boundaries.setText(text);
            StringBuilder line = new StringBuilder();
            float width = 0;
            int start = boundaries.first();
            for (int end = boundaries.next(); end != BreakIterator.DONE; end = boundaries.next()) {
                int[] codePoints = text.substring(start, end).codePoints().toArray();
                float wordWidth = 0;
                for (int codePoint : codePoints) {
                    wordWidth += glyph(codePoint).width();
                }
                if (!line.isEmpty() && width + wordWidth > maxWidth) {
                    lines.add(line.toString());
                    line.setLength(0);
                    width = 0;
                }
                for (int codePoint : codePoints) {
                    Glyph glyph = glyph(codePoint);
                    if (!line.isEmpty() && width + glyph.width() > maxWidth) {
                        lines.add(line.toString());
                        line.setLength(0);
                        width = 0;
                    }
                    line.append(glyph.text());
                    width += glyph.width();
                }
                start = end;
            }
            lines.add(line.toString());
        }

        private Glyph glyph(int codePoint) throws IOException {
            Glyph cached = glyphs.get(codePoint);
            if (cached != null) {
                return cached;
            }
            String text = Character.toString(codePoint);
            float width;
            try {
                width = font.getStringWidth(text);
            } catch (IllegalArgumentException unavailableGlyph) {
                text = glyphLabel(codePoint);
                width = font.getStringWidth(text);
            }
            Glyph glyph = new Glyph(text, width);
            glyphs.put(codePoint, glyph);
            return glyph;
        }

        private void writeLine(String text, Style style, float inset, float leading) throws IOException {
            ensureRoom(leading);
            if (!text.isEmpty()) {
                draw(text, style, MARGIN + inset, y);
            }
            y -= leading;
        }

        private void draw(String text, Style style, float x, float baseline) throws IOException {
            stream.beginText();
            stream.setFont(font, style.size);
            stream.setNonStrokingColor(style.color);
            stream.newLineAtOffset(x, baseline);
            stream.showText(text);
            stream.endText();
        }

        private void ensureRoom(float height) throws IOException {
            if (stream == null || y - height < BOTTOM) {
                close();
                var page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                stream = new PDPageContentStream(document, page);
                y = PAGE_TOP;
            }
        }

        @Override
        public void close() throws IOException {
            if (stream != null) {
                try (PDPageContentStream currentPage = stream) {
                    String page = "第 " + document.getNumberOfPages() + " 页";
                    float width = font.getStringWidth(page) * Style.META.size / 1000;
                    draw(page, Style.META, (PDRectangle.A4.getWidth() - width) / 2, 32);
                } finally {
                    stream = null;
                }
            }
        }

        private record Glyph(String text, float width) {}
    }
}
