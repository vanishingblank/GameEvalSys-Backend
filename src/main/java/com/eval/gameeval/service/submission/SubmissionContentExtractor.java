package com.eval.gameeval.service.submission;

import com.eval.gameeval.config.AiProperties;
import com.eval.gameeval.models.entity.SubmissionRecord;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.extractor.PowerPointExtractor;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 从已上传的作业文件中提取可供评分的纯文本。
 *
 * <p>只读取上传目录内的普通文件，逐个校验大小与 SHA-256。ZIP 只读遍历，不落盘解压，
 * 对条目数、单条目与总解压字节数设上限。任何解析异常都降级为评分限制说明，不向调用方
 * 暴露文件内容或底层异常。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubmissionContentExtractor {
    static final long MAX_DIRECT_FILE_BYTES = 100L * 1024 * 1024;
    static final int MAX_TEXT_FILE_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PDF_PAGES = 100;
    static final String PDF_PAGE_WARNING = "PDF 仅读前" + MAX_PDF_PAGES + "页";
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "md", "markdown", "json", "xml", "html", "htm", "csv", "log",
            "java", "kt", "js", "jsx", "ts", "tsx", "vue", "py", "c", "cc", "cpp", "h", "hpp",
            "cs", "go", "rs", "sql", "yml", "yaml", "properties", "sh", "bat", "cmd", "ini",
            "conf", "toml", "gradle", "gitignore");

    private final AiProperties settings;

    public record Extracted(String text, List<String> limitations, Set<String> evidenceIds, String coverage) {}
    record Parsed(String text, boolean pageLimited) {}

    private static final class Materials {
        final int budget;

        Materials(int budget) {
            this.budget = budget;
        }

        final StringBuilder text = new StringBuilder();
        final List<String> limitations = new ArrayList<>();
        final Set<String> ids = new LinkedHashSet<>();
        final List<String> coverage = new ArrayList<>();
        boolean archivePresent;
        boolean onlyLimits = true;
    }

    public Extracted extract(SubmissionRecord record) {
        return extract(record, new SubmissionRubric(List.of(), BigDecimal.ZERO));
    }

    public Extracted extract(SubmissionRecord record, SubmissionRubric rubric) {
        Materials materials = new Materials(settings.getSubmissionMaterialMaxChars());
        appendFile(materials, rubric, "项目文件", "P", record.getFilePath(),
                record.getFileHash(), record.getFileSize(), record.getFileOriginalName());
        // 以已提交的文件为准，项目规则可能在后台任务运行前发生变化。
        boolean noDefense = record.getPptPath() == null && record.getPptHash() == null
                && record.getPptSize() == null && record.getPptOriginalName() == null;
        if (!noDefense) {
            if (record.getPptOriginalName() == null || record.getPptOriginalName().isBlank()) {
                throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "答辩文件信息不完整，无法读取评分内容");
            }
            appendFile(materials, rubric, "答辩文件", "D", record.getPptPath(),
                    record.getPptHash(), record.getPptSize(), record.getPptOriginalName());
        }
        if (materials.text.isEmpty()) {
            if (materials.limitations.isEmpty()) {
                throw new SubmissionSourceException("AI_SOURCE_EMPTY", "上传的文件没有可读取的评分内容");
            }
            throw new SubmissionSourceException(materials.onlyLimits ? "AI_SOURCE_LIMIT" : "AI_SOURCE_UNSUPPORTED",
                    materials.onlyLimits ? "上传的文件超出评分内容读取限制" : "上传的文件暂不支持提取评分内容");
        }
        if (noDefense) {
            String note = "未提交答辩材料，现场表现需由教师核实";
            materials.limitations.add(note);
            materials.coverage.add(0, note);
        }
        if (materials.archivePresent) {
            String labels = noDefense ? "编号 P 为项目包" : "编号 P 为项目包、D 为答辩包";
            materials.coverage.add(labels + "，数字依次表示包内文件序号（不计目录）和片段序号");
        }
        return new Extracted(materials.text.toString(), List.copyOf(materials.limitations),
                materials.archivePresent || noDefense ? Collections.unmodifiableSet(materials.ids) : Set.of(),
                String.join("；", materials.coverage));
    }

    private void appendFile(Materials materials, SubmissionRubric rubric, String label, String prefix,
                            String storedPath, String storedHash, Long storedSize, String originalName) {
        if (storedPath == null || storedPath.isBlank() || storedHash == null || storedHash.isBlank()
                || storedSize == null || storedSize <= 0) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", label + "信息不完整，无法读取评分内容");
        }
        Path file = resolveInside(storageRoot(), storedPath);
        verify(file, storedHash, storedSize, label);
        String ext = extension(originalName, storedPath);
        boolean archive = "zip".equals(ext);
        materials.archivePresent |= archive;
        String header = (materials.text.isEmpty() ? "" : "\n\n") + "【" + label + "】\n";
        int room = Math.min(materials.budget * 3 / 5, materials.budget - materials.text.length() - header.length());
        if (!archive && !supported(ext)) {
            missing(materials, label + (ext.isEmpty() ? "格式无法识别" : "格式 ." + ext + " 不支持读取"), false);
            return;
        }
        if (!archive && storedSize > MAX_DIRECT_FILE_BYTES) {
            missing(materials, label + "超过 100 MB", true);
            return;
        }
        try {
            String text;
            if (archive) {
                var result = SubmissionArchive.read(file, this, rubric, room, prefix);
                String coverage = label + " " + result.coverage();
                materials.coverage.add(coverage);
                if (result.partial() || result.selection().text().isBlank()) materials.limitations.add(coverage);
                materials.onlyLimits &= result.onlyLimits();
                materials.ids.addAll(result.selection().ids());
                text = result.selection().text();
            } else {
                Parsed parsed = extractFile(file, ext, room);
                text = SubmissionEvidence.escapeHeadings(parsed.text());
                if (!text.isBlank()) materials.ids.add(label);
                if (parsed.pageLimited()) {
                    String warning = label + " " + PDF_PAGE_WARNING;
                    materials.coverage.add(warning);
                    materials.limitations.add(warning);
                }
                if (text.length() == room || (TEXT_EXTENSIONS.contains(ext) && storedSize > MAX_TEXT_FILE_BYTES)) {
                    String warning = label + "达到读取限制，仅提供节选";
                    materials.coverage.add(warning);
                    materials.limitations.add(warning);
                }
            }
            if (text.isBlank()) {
                if (!archive) missing(materials, label + "内容为空", false);
                return;
            }
            materials.text.append(header).append(text.strip());
        } catch (SubmissionSourceException ex) {
            boolean limited = "AI_SOURCE_LIMIT".equals(ex.code());
            missing(materials, label + (limited ? "超过读取限制" : "无法解析"), limited);
        } catch (Exception ex) {
            log.warn("作业材料解析失败: label={}, ext={}, error={}", label, ext, ex.getClass().getSimpleName());
            missing(materials, label + "解析失败", false);
        }
    }

    private static void missing(Materials materials, String issue, boolean limited) {
        materials.onlyLimits &= limited;
        materials.limitations.add(issue + "，未提取内容");
        materials.coverage.add(issue + "，未提取内容");
    }

    private Path storageRoot() {
        String dir = settings.getSubmissionUploadDir();
        if (dir == null || dir.isBlank()) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "服务端未配置作业文件读取目录");
        }
        try {
            Path root = Paths.get(dir).toAbsolutePath().normalize();
            if (!Files.isDirectory(root)) {
                throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "作业文件目录不可用");
            }
            return root.toRealPath();
        } catch (SubmissionSourceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "作业文件目录不可用");
        }
    }

    private Path resolveInside(Path root, String storedPath) {
        String normalized = storedPath.replace('\\', '/');
        if (!normalized.startsWith("/uploads/")) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径不在上传目录内");
        }
        String relative = normalized.substring("/uploads/".length());
        if (relative.isBlank()) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
        }
        Path candidate;
        try {
            candidate = root.resolve(relative).normalize();
        } catch (InvalidPathException ex) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
        }
        if (!candidate.startsWith(root)) {
            throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", "文件路径无效");
        }
        try {
            if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)
                    || !candidate.toRealPath().startsWith(root)) {
                throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "作业文件不存在或不可读");
            }
            return candidate.toRealPath();
        } catch (SubmissionSourceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "作业文件不存在或不可读");
        }
    }

    private void verify(Path file, String storedHash, Long storedSize, String label) {
        try {
            if (Files.size(file) != storedSize) {
                throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", label + "大小与提交记录不一致");
            }
            String actual = sha256(file);
            if (!actual.equalsIgnoreCase(storedHash.strip())) {
                throw new SubmissionSourceException("AI_SOURCE_UNVERIFIED", label + "内容与提交记录不一致");
            }
        } catch (SubmissionSourceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", label + "不可读");
        }
    }

    private static String sha256(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Parsed extractFile(Path file, String ext, int maxChars) throws Exception {
        if ("pdf".equals(ext)) {
            try (InputStream in = Files.newInputStream(file)) {
                return extractPdf(in.readAllBytes(), maxChars);
            }
        }
        if (TEXT_EXTENSIONS.contains(ext)) {
            try (InputStream in = Files.newInputStream(file)) {
                return new Parsed(decodeText(in.readNBytes(MAX_TEXT_FILE_BYTES), maxChars), false);
            }
        }
        try (InputStream in = Files.newInputStream(file)) {
            return new Parsed(extractStream(in, ext, maxChars), false);
        }
    }

    private String extractStream(InputStream in, String ext, int maxChars) throws Exception {
        return switch (ext) {
            case "docx" -> extractDocx(in, maxChars);
            case "doc" -> {
                try (HWPFDocument doc = new HWPFDocument(in); WordExtractor extractor = new WordExtractor(doc)) {
                    yield cap(extractor.getText(), maxChars);
                }
            }
            case "pptx" -> extractPptx(in, maxChars);
            case "ppt" -> {
                try (HSLFSlideShow show = new HSLFSlideShow(in); PowerPointExtractor extractor = new PowerPointExtractor(show)) {
                    yield cap(extractor.getText(), maxChars);
                }
            }
            case "xlsx", "xls" -> extractWorkbook(in, maxChars);
            default -> throw new SubmissionSourceException("AI_SOURCE_UNSUPPORTED", "文件格式暂不支持读取");
        };
    }

    Parsed extractBytes(byte[] bytes, String ext, int maxChars) throws Exception {
        if ("pdf".equals(ext)) {
            return extractPdf(bytes, maxChars);
        }
        if (TEXT_EXTENSIONS.contains(ext)) {
            return new Parsed(decodeText(bytes, maxChars), false);
        }
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            return new Parsed(extractStream(in, ext, maxChars), false);
        }
    }

    private Parsed extractPdf(byte[] bytes, int maxChars) throws IOException {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            int pages = doc.getNumberOfPages();
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(Math.min(pages, MAX_PDF_PAGES));
            return new Parsed(cap(stripper.getText(doc), maxChars), pages > MAX_PDF_PAGES);
        }
    }

    private String extractDocx(InputStream in, int maxChars) throws IOException {
        StringBuilder out = new StringBuilder();
        try (XWPFDocument doc = new XWPFDocument(in)) {
            for (var element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    appendLimited(out, paragraph.getText(), maxChars);
                } else if (element instanceof XWPFTable table) {
                    // Exclude identity rosters and self-assessment tables as a unit, before splitting cells.
                    String heading = table.getText().replaceAll("\\s+", "");
                    if (heading.contains("姓名") || heading.contains("学号")
                            || (heading.contains("自评") && heading.contains("满分"))) continue;
                    for (XWPFTableRow row : table.getRows()) {
                        for (XWPFTableCell cell : row.getTableCells()) {
                            appendLimited(out, cell.getText(), maxChars);
                            if (out.length() >= maxChars) break;
                        }
                        if (out.length() >= maxChars) break;
                    }
                }
                if (out.length() >= maxChars) break;
            }
        }
        return cap(out.toString(), maxChars);
    }

    private String extractPptx(InputStream in, int maxChars) throws IOException {
        StringBuilder out = new StringBuilder();
        try (XMLSlideShow show = new XMLSlideShow(in)) {
            for (XSLFSlide slide : show.getSlides()) {
                for (XSLFShape shape : slide.getShapes()) {
                    collectShape(shape, out, maxChars);
                    if (out.length() >= maxChars) break;
                }
                if (out.length() >= maxChars) break;
            }
        }
        return cap(out.toString(), maxChars);
    }

    private void collectShape(XSLFShape shape, StringBuilder out, int maxChars) {
        if (shape instanceof XSLFTextShape text) {
            appendLimited(out, text.getText(), maxChars);
        } else if (shape instanceof XSLFTable table) {
            for (XSLFTableRow row : table.getRows()) {
                for (XSLFTableCell cell : row.getCells()) {
                    appendLimited(out, cell.getText(), maxChars);
                    if (out.length() >= maxChars) return;
                }
            }
        } else if (shape instanceof XSLFGroupShape group) {
            for (XSLFShape child : group.getShapes()) {
                collectShape(child, out, maxChars);
                if (out.length() >= maxChars) return;
            }
        }
    }

    private String extractWorkbook(InputStream in, int maxChars) throws IOException {
        StringBuilder out = new StringBuilder();
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (Workbook workbook = WorkbookFactory.create(in)) {
            for (int s = 0; s < workbook.getNumberOfSheets(); s++) {
                Sheet sheet = workbook.getSheetAt(s);
                appendLimited(out, sheet.getSheetName(), maxChars);
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        appendLimited(out, formatter.formatCellValue(cell), maxChars);
                        if (out.length() >= maxChars) break;
                    }
                    if (out.length() >= maxChars) break;
                }
                if (out.length() >= maxChars) break;
            }
        }
        return cap(out.toString(), maxChars);
    }

    static boolean supported(String ext) {
        return "pdf".equals(ext) || "docx".equals(ext) || "doc".equals(ext) || "pptx".equals(ext)
                || "ppt".equals(ext) || "xlsx".equals(ext) || "xls".equals(ext)
                || TEXT_EXTENSIONS.contains(ext);
    }

    static String extension(String originalName, String storedPath) {
        String name = originalName != null && !originalName.isBlank() ? originalName : storedPath;
        if (name == null) return "";
        String base = name;
        try {
            base = Paths.get(name).getFileName().toString();
        } catch (Exception ignored) {
            // 使用原始字符串兜底。
        }
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) return "";
        String ext = base.substring(dot + 1).toLowerCase(Locale.ROOT);
        return ext.matches("[a-z0-9]{1,8}") ? ext : "";
    }

    private static String decodeText(byte[] bytes, int maxChars) {
        if (containsNul(bytes)) {
            throw new SubmissionSourceException("AI_SOURCE_UNSUPPORTED", "文本文件包含二进制内容");
        }
        int offset = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb && (bytes[2] & 0xff) == 0xbf) {
            offset = 3;
        }
        String text = decodeStrict(bytes, offset, StandardCharsets.UTF_8);
        if (text == null) {
            Charset gb18030 = Charset.forName("GB18030");
            text = decodeStrict(bytes, offset, gb18030);
        }
        if (text == null) {
            throw new SubmissionSourceException("AI_SOURCE_UNSUPPORTED", "文本编码无法识别");
        }
        return cap(text, maxChars);
    }

    private static String decodeStrict(byte[] bytes, int offset, Charset charset) {
        try {
            return charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                    .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    private static boolean containsNul(byte[] bytes) {
        int limit = Math.min(bytes.length, 8192);
        for (int i = 0; i < limit; i++) {
            if (bytes[i] == 0) return true;
        }
        return false;
    }

    private static void appendLimited(StringBuilder out, String text, int maxChars) {
        if (text == null || text.isBlank() || out.length() >= maxChars) return;
        String cleaned = text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").strip();
        if (cleaned.isEmpty()) return;
        if (out.length() > 0) out.append('\n');
        int remaining = maxChars - out.length();
        if (cleaned.length() > remaining) {
            out.append(cleaned, 0, Math.max(0, remaining - 1)).append('…');
        } else {
            out.append(cleaned);
        }
    }

    private static String cap(String text, int maxChars) {
        if (text == null) return "";
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").strip();
        if (normalized.length() <= maxChars) return normalized;
        return normalized.substring(0, Math.max(0, maxChars - 1)) + "…";
    }
}
