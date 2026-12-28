package com.eval.gameeval.service.submission;

import com.eval.gameeval.service.submission.SubmissionEvidence.Kind;
import com.eval.gameeval.service.submission.SubmissionEvidence.Source;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** 仅在本次评分中索引已校验的 ZIP。条目名只用于本地筛选，不进入提示词。 */
final class SubmissionArchive {
    // 普通 ZIP 的目录计数保留 0xffff 给 ZIP64。索引资源与实际评分材料分别限额。
    private static final int MAX_DIRECTORY_ENTRIES = 65_534;
    private static final int MAX_DIRECTORY_BYTES = 8 * 1024 * 1024;
    private static final int MAX_CANDIDATE_FILES = 10_000;
    private static final int MAX_FILES = 250;
    private static final int MAX_DOCUMENTS = 12;
    private static final int MAX_ENTRY_BYTES = 5 * 1024 * 1024;
    private static final int MAX_TOTAL_BYTES = 25 * 1024 * 1024;
    private static final int MAX_POOL_CHARS = 1_200_000;
    private static final Set<String> DOCUMENT = Set.of("pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx");
    private static final Set<String> CODE = Set.of("java", "kt", "js", "jsx", "ts", "tsx", "vue", "py", "c",
            "cc", "cpp", "h", "hpp", "cs", "go", "rs", "sql", "html", "htm", "sh", "bat", "cmd");
    private static final Set<String> IGNORED = Set.of("node_modules", "vendor", "target", "build", "dist",
            "coverage", "out", "__macosx", "__pycache__", "venv", "bin", "obj", "generated", "deploy",
            "generated-sources", "generated-test-sources", "cmakefiles", "site-packages", "dist-packages",
            "__pypackages__",
            "agents.md", "claude.md", "gemini.md", "package-lock.json", "pnpm-lock.yaml", "yarn.lock",
            "composer.lock", "openapi.json", "credentials.json", "appsettings.json");
    private static final Pattern CONFIG = Pattern.compile(
            "(?:application|bootstrap|config|settings|secrets?|credentials?)(?:[.-].*)?\\.(?:ya?ml|json|properties|xml|ini|toml)");
    private static final Pattern PRIVATE_LINE = Pattern.compile(
            "(?i)学\\s*号|姓\\s*名|小组成员[：:\\s]|指导教师|学生自评|教师确认|(?<!\\d)\\d{10,}(?!\\d)"
            + "|[\\w.+-]{1,64}@[\\w.-]{1,255}\\.\\w+|-----BEGIN [^\\r\\n]*PRIVATE KEY|bearer\\s+\\S+"
            + "|(?:password|passwd|secret|token|api[_-]?key|private[_-]?key|authorization)[\\s\"']*[:=]");
    private static final Pattern REPORT = Pattern.compile("报告|论文|report|thesis");
    private static final Pattern GUIDE = Pattern.compile("readme|architecture|说明|设计|架构|文档|design");

    record Result(SubmissionEvidence.Selection selection, String coverage, boolean partial, boolean onlyLimits) {}
    private record Candidate(ZipEntry entry, int number, String path, String ext, Kind kind, int priority) {}

    private SubmissionArchive() {}

    static Result read(Path path, SubmissionContentExtractor parser, SubmissionRubric rubric,
                       int limit, String prefix) throws IOException {
        checkDirectory(path);
        try (ZipFile zip = open(path)) {
            if (zip.size() > MAX_DIRECTORY_ENTRIES) throw limitExceeded();
            var candidates = new ArrayList<Candidate>();
            Set<String> seen = new HashSet<>(), duplicates = new HashSet<>();
            int files = 0;
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                files++;
                String name = entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (name.length() > 1024 || name.indexOf(':') >= 0 || name.chars().anyMatch(Character::isISOControl)) continue;
                int start = 0;
                while (name.startsWith("./", start)) start += 2;
                name = name.substring(start);
                if (name.startsWith("ai/skills/") || name.contains("/ai/skills/")) continue;
                String[] parts = name.split("/", -1);
                if (ignored(parts)) continue;
                String base = parts[parts.length - 1];
                String ext = SubmissionContentExtractor.extension(base, "");
                if (!SubmissionContentExtractor.supported(ext)) continue;
                if (!seen.add(name)) duplicates.add(name);
                Kind kind = kind(base, ext);
                candidates.add(new Candidate(entry, files, name, ext, kind, priority(name, base, kind)));
            }
            candidates.removeIf(c -> duplicates.contains(c.path()));
            // 仅计算准备读取的文件。空文件和超大文件仍保留在覆盖统计中。
            long eligible = candidates.stream().mapToLong(c -> c.entry().getSize())
                    .filter(size -> size > 0 && size <= MAX_ENTRY_BYTES).count();
            if (eligible > MAX_CANDIDATE_FILES) {
                throw new SubmissionSourceException("AI_SOURCE_LIMIT", "ZIP 可评分文件数量超限");
            }
            candidates.sort(Comparator.comparingInt(Candidate::priority)
                    .thenComparingInt(c -> c.path().length()).thenComparing(Candidate::path));
            return select(zip, candidates, files, parser, rubric, limit, prefix);
        }
    }

    private static boolean ignored(String[] parts) {
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isBlank() || part.startsWith(".") || IGNORED.contains(part)) return true;
            if (i < parts.length - 1 && part.startsWith("cmake-build-")) return true;
        }
        String file = parts[parts.length - 1];
        return file.equals("template.md") || file.startsWith("~$") || file.endsWith(".min.js") || file.endsWith(".log")
                || file.contains(".env.") || CONFIG.matcher(file).matches();
    }

    private static Kind kind(String file, String ext) {
        if (CODE.contains(ext)) return Kind.CODE;
        if (DOCUMENT.contains(ext) || REPORT.matcher(file).find()) return Kind.REPORT;
        return Kind.GUIDE;
    }

    private static int priority(String path, String base, Kind kind) {
        if (kind == Kind.REPORT) return REPORT.matcher(base).find() ? 0 : 1;
        if (kind == Kind.GUIDE) return GUIDE.matcher(base).find() ? 0 : 3;
        if (path.contains("/test/") || path.startsWith("test/") || base.contains("test.")
                || base.contains(".spec.") || path.contains("/mock/")) return 4;
        if (path.contains("service/") || path.contains("controller/") || path.contains("pages/")
                || path.contains("domain/") || base.matches("(main|app|index)\\..+")) return 0;
        return 2;
    }

    private static Result select(ZipFile zip, List<Candidate> candidates, int files, SubmissionContentExtractor parser,
                                 SubmissionRubric rubric, int limit, String prefix) {
        // Round-robin kinds and code extensions before spending the byte/character budgets.
        var queues = new LinkedHashMap<String, ArrayDeque<Candidate>>();
        int empty = 0;
        for (Candidate item : candidates) {
            if (item.entry().getSize() == 0) {
                empty++;
                continue;
            }
            String group = item.kind() == Kind.CODE ? "code." + item.ext() : item.kind().name();
            queues.computeIfAbsent(group, key -> new ArrayDeque<>()).add(item);
        }
        var sources = new ArrayList<Source>();
        int remaining = MAX_TOTAL_BYTES, chars = MAX_POOL_CHARS;
        int attempted = 0, documents = 0, failed = 0;
        boolean truncated = false, pageLimited = false;
        while (!queues.isEmpty() && attempted < MAX_FILES && remaining > 0 && chars > 0) {
            for (var queue : queues.values()) {
                if (attempted >= MAX_FILES || remaining <= 0 || chars <= 0) break;
                Candidate item = queue.remove();
                ZipEntry entry = item.entry();
                long size = entry.getSize();
                if (size <= 0 || size > MAX_ENTRY_BYTES || size > remaining) continue;
                if (DOCUMENT.contains(item.ext()) && ++documents > MAX_DOCUMENTS) continue;
                attempted++;
                // Charge even malformed entries. Reserve one extra byte to detect false sizes where possible.
                int charge = Math.min((int) size + 1, Math.min(MAX_ENTRY_BYTES, remaining));
                remaining -= charge;
                try (InputStream stream = zip.getInputStream(entry)) {
                    byte[] data = stream.readNBytes(charge);
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    if (data.length != size || crc.getValue() != entry.getCrc()) {
                        failed++;
                        continue;
                    }
                    int cap = Math.min(chars, item.kind() == Kind.REPORT ? 64_000 : 16_000);
                    var parsed = parser.extractBytes(data, item.ext(), cap);
                    chars -= parsed.text().length();
                    truncated |= parsed.text().length() == cap;
                    pageLimited |= parsed.pageLimited();
                    String text = sanitize(parsed.text());
                    if (!text.isBlank()) sources.add(new Source(item.number(), item.kind(), item.ext(), text));
                } catch (Exception invalid) {
                    failed++;
                }
            }
            queues.values().removeIf(ArrayDeque::isEmpty);
        }
        var selected = SubmissionEvidence.select(sources, rubric, limit, prefix);
        int limited = candidates.size() - empty - attempted;
        int noText = empty + attempted - failed - sources.size();
        String summary = "ZIP 共" + files + "个文件，提取" + sources.size() + "个，跳过"
                + (files - sources.size()) + "个";
        if (files > sources.size()) {
            summary += "（筛除" + (files - candidates.size()) + "个，读取限制" + limited
                    + "个，解析失败" + failed + "个，无可用文本" + noText + "个）";
        }
        summary += "。" + selected.summary() + (truncated ? "，局部内容截断" : "");
        if (pageLimited) summary += "，超过页数上限的 " + SubmissionContentExtractor.PDF_PAGE_WARNING;
        return new Result(selected, summary, truncated || pageLimited || files != sources.size() || selected.partial(),
                limited > 0 && limited == candidates.size());
    }

    private static String sanitize(String text) {
        if (text.contains("PRIVATE KEY-----")) return "";
        StringBuilder out = new StringBuilder();
        text.lines().filter(line -> !PRIVATE_LINE.matcher(line).find()).forEach(line -> out.append(line).append('\n'));
        return out.toString().strip();
    }

    private static ZipFile open(Path path) throws IOException {
        try {
            return new ZipFile(path.toFile());
        } catch (ZipException invalid) {
            // Non-UTF8 legacy Windows archives may use a local code page in the central directory.
            return new ZipFile(path.toFile(), Charset.forName("GB18030"));
        }
    }

    // ZipFile allocates its directory index in the constructor. Bound ordinary ZIP metadata first.
    private static void checkDirectory(Path path) throws IOException {
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            byte[] tail = new byte[(int) Math.min(file.length(), ZipFile.ENDHDR + 65535L + 20)];
            file.seek(file.length() - tail.length);
            file.readFully(tail);
            ByteBuffer data = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = tail.length - ZipFile.ENDHDR; i >= 0; i--) {
                if (data.getInt(i) != ZipFile.ENDSIG
                        || i + ZipFile.ENDHDR + Short.toUnsignedInt(data.getShort(i + ZipFile.ENDCOM)) != tail.length) continue;
                if (Short.toUnsignedInt(data.getShort(i + ZipFile.ENDTOT)) > MAX_DIRECTORY_ENTRIES
                        || Integer.toUnsignedLong(data.getInt(i + ZipFile.ENDSIZ)) > MAX_DIRECTORY_BYTES
                        || (i >= 20 && data.getInt(i - 20) == 0x07064b50)) throw limitExceeded();
                return;
            }
            throw new ZipException("Missing ZIP directory");
        }
    }

    private static SubmissionSourceException limitExceeded() {
        return new SubmissionSourceException("AI_SOURCE_LIMIT", "ZIP 目录超限或使用 ZIP64");
    }
}
