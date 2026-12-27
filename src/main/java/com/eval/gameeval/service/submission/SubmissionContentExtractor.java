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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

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
    static final int MAX_ARCHIVE_ENTRIES = 250;
    static final long MAX_ARCHIVE_ENTRY_BYTES = 5L * 1024 * 1024;
    static final long MAX_ARCHIVE_TOTAL_BYTES = 25L * 1024 * 1024;
    static final int MAX_TEXT_FILE_BYTES = 2 * 1024 * 1024;
    static final int MAX_PER_FILE_CHARS = 12_000;
    static final int MAX_TOTAL_CHARS = 20_000;
    private static final int MAX_PDF_PAGES = 100;
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "md", "markdown", "json", "xml", "html", "htm", "csv", "log",
            "java", "kt", "js", "jsx", "ts", "tsx", "vue", "py", "c", "cc", "cpp", "h", "hpp",
            "cs", "go", "rs", "sql", "yml", "yaml", "properties", "sh", "bat", "cmd", "ini",
            "conf", "toml", "gradle", "gitignore");

    private final AiProperties settings;

    public record Extracted(String text, List<String> limitations) {}

    public Extracted extract(SubmissionRecord record) {
        List<String> limitations = new ArrayList<>();
        StringBuilder combined = new StringBuilder();
        boolean anyReadable = false;

        anyReadable |= appendFile(combined, limitations, "项目文件", record.getFilePath(),
                record.getFileHash(), record.getFileSize(), record.getFileOriginalName(), 0);
        anyReadable |= appendFile(combined, limitations, "答辩文件", record.getPptPath(),
                record.getPptHash(), record.getPptSize(), record.getPptOriginalName(), combined.length());

        if (combined.toString().isBlank()) {
            if (!anyReadable && !limitations.isEmpty()) {
                boolean onlyLimit = limitations.stream()
                        .allMatch(item -> item.contains("超过") || item.contains("限制"));
                throw new SubmissionSourceException(onlyLimit ? "AI_SOURCE_LIMIT" : "AI_SOURCE_UNSUPPORTED",
                        onlyLimit ? "上传的文件超出评分内容读取限制" : "上传的文件暂不支持提取评分内容");
            }
            throw new SubmissionSourceException("AI_SOURCE_EMPTY", "上传的文件没有可读取的评分内容");
        }
        String text = combined.length() > MAX_TOTAL_CHARS
                ? combined.substring(0, MAX_TOTAL_CHARS) + "\n…（内容过长，已截断）"
                : combined.toString();
        return new Extracted(text, List.copyOf(limitations));
    }

    private boolean appendFile(StringBuilder combined, List<String> limitations, String label,
                               String storedPath, String storedHash, Long storedSize,
                               String originalName, int alreadyChars) {
        if (storedPath == null || storedPath.isBlank() || storedHash == null || storedHash.isBlank()
                || storedSize == null || storedSize <= 0) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", label + "信息不完整，无法读取评分内容");
        }
        Path root = storageRoot();
        Path file = resolveInside(root, storedPath);
        verify(file, storedHash, storedSize, label);
        String ext = extension(originalName, storedPath);
        if (ext.isEmpty()) {
            limitations.add(label + "格式无法识别，未提取内容");
            return false;
        }
        if (!"zip".equals(ext) && !supported(ext)) {
            limitations.add(label + "格式 ." + ext + " 首期不支持读取，未提取内容");
            return false;
        }
        if (!"zip".equals(ext) && size(file) > MAX_DIRECT_FILE_BYTES) {
            limitations.add(label + "超过 100 MB，未提取内容");
            return false;
        }
        int room = Math.max(0, Math.min(MAX_PER_FILE_CHARS, MAX_TOTAL_CHARS - alreadyChars));
        if (room <= 0) {
            limitations.add(label + "内容超出总字数上限，未继续提取");
            return false;
        }
        String text;
        try {
            text = "zip".equals(ext) ? extractZip(file, room, limitations, label) : extractFile(file, ext, room);
        } catch (Exception ex) {
            log.warn("作业材料解析失败: label={}, ext={}, error={}", label, ext, ex.getClass().getSimpleName());
            limitations.add(label + "解析失败，未提取内容");
            return false;
        }
        if (text == null || text.isBlank()) {
            limitations.add(label + "未提取到文本内容");
            return false;
        }
        if (combined.length() > 0) {
            combined.append("\n\n");
        }
        combined.append("【").append(label).append("】\n").append(text.strip());
        return true;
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

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new SubmissionSourceException("AI_SOURCE_UNAVAILABLE", "作业文件不可读");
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

    private String extractFile(Path file, String ext, int maxChars) throws Exception {
        if ("pdf".equals(ext)) {
            try (InputStream in = Files.newInputStream(file)) {
                return extractPdf(in.readAllBytes(), maxChars);
            }
        }
        if (TEXT_EXTENSIONS.contains(ext)) {
            try (InputStream in = Files.newInputStream(file)) {
                return decodeText(in.readNBytes(MAX_TEXT_FILE_BYTES), maxChars);
            }
        }
        try (InputStream in = Files.newInputStream(file)) {
            return extractStream(in, ext, maxChars);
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

    private String extractBytes(byte[] bytes, String ext, int maxChars) throws Exception {
        if (bytes.length > MAX_ARCHIVE_ENTRY_BYTES) {
            throw new SubmissionSourceException("AI_SOURCE_LIMIT", "压缩包条目超过大小限制");
        }
        if ("pdf".equals(ext)) {
            return extractPdf(bytes, maxChars);
        }
        if (TEXT_EXTENSIONS.contains(ext)) {
            return decodeText(bytes, maxChars);
        }
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            return extractStream(in, ext, maxChars);
        }
    }

    private String extractPdf(byte[] bytes, int maxChars) throws IOException {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            int pages = Math.min(doc.getNumberOfPages(), MAX_PDF_PAGES);
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setStartPage(1);
            stripper.setEndPage(pages);
            return cap(stripper.getText(doc), maxChars);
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

    private String extractZip(Path file, int maxChars, List<String> limitations, String label) throws IOException {
        StringBuilder out = new StringBuilder();
        int entries = 0;
        long totalBytes = 0;
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(file))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                if (++entries > MAX_ARCHIVE_ENTRIES) {
                    limitations.add(label + "压缩包条目超过 " + MAX_ARCHIVE_ENTRIES + " 个，已停止解析");
                    break;
                }
                String name = entry.getName() == null ? "" : entry.getName();
                String baseName = basename(name);
                String ext = extension(baseName, "");
                if (ext.isEmpty() || "zip".equals(ext) || !supported(ext)) {
                    continue;
                }
                long declared = entry.getSize();
                if (declared > MAX_ARCHIVE_ENTRY_BYTES || totalBytes + Math.max(0, declared) > MAX_ARCHIVE_TOTAL_BYTES) {
                    limitations.add(label + "压缩包内文件超过大小限制，已停止解析");
                    break;
                }
                byte[] bytes = readEntry(zip, MAX_ARCHIVE_ENTRY_BYTES);
                if (bytes == null) {
                    limitations.add(label + "压缩包内文件超过大小限制，已停止解析");
                    break;
                }
                totalBytes += bytes.length;
                if (totalBytes > MAX_ARCHIVE_TOTAL_BYTES) {
                    limitations.add(label + "压缩包解压内容超过大小限制，已停止解析");
                    break;
                }
                int remaining = maxChars - out.length();
                if (remaining <= 0) break;
                try {
                    String text = extractBytes(bytes, ext, remaining);
                    if (text != null && !text.isBlank()) {
                        if (out.length() > 0) out.append("\n---\n");
                        appendLimited(out, "[" + baseName + "]\n" + text.strip(), maxChars);
                    }
                } catch (Exception ex) {
                    limitations.add(label + "压缩包内部分文件解析失败，已跳过");
                }
            }
        }
        return cap(out.toString(), maxChars);
    }

    private static byte[] readEntry(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        long total = 0;
        while ((read = in.read(buffer)) >= 0) {
            if (read == 0) continue;
            total += read;
            if (total > limit) return null;
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static boolean supported(String ext) {
        return "pdf".equals(ext) || "docx".equals(ext) || "doc".equals(ext) || "pptx".equals(ext)
                || "ppt".equals(ext) || "xlsx".equals(ext) || "xls".equals(ext)
                || TEXT_EXTENSIONS.contains(ext);
    }

    private static String extension(String originalName, String storedPath) {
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

    private static String basename(String name) {
        String cleaned = name.replace('\\', '/');
        int slash = cleaned.lastIndexOf('/');
        String base = slash >= 0 ? cleaned.substring(slash + 1) : cleaned;
        return base.length() > 120 ? base.substring(0, 120) : base;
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
