package com.eval.gameeval.service.submission;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 在本地按评分指标选取已脱敏的材料片段，编号指向原始文件序号和文件内的分块序号。 */
final class SubmissionEvidence {
    enum Kind {
        REPORT("报告"), GUIDE("说明"), CODE("源码");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    record Source(int file, Kind kind, String extension, String text) {}
    record Selection(String text, Set<String> ids, String summary, boolean partial) {}

    // 按块轮转，某类读完后其他类可直接借用剩余额度。
    private static final List<Kind> TURNS = List.of(Kind.REPORT, Kind.CODE, Kind.GUIDE, Kind.REPORT, Kind.CODE);
    private static final int BLOCK = 480;
    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[a-zA-Z][a-zA-Z0-9]+");
    private static final Pattern CAMEL = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final Pattern HEADING = Pattern.compile("【([PD][0-9]+-[0-9]+|项目文件|答辩文件)】");
    private static final Pattern UNPAIRED_SURROGATE = Pattern.compile("\\p{Cs}");

    static String escapeHeadings(String text) {
        return HEADING.matcher(text).replaceAll("［$1］");
    }

    static Selection select(List<Source> sources, SubmissionRubric rubric, int limit, String prefix) {
        var queries = rubric.items().stream().map(SubmissionEvidence::query).toList();
        var pools = new EnumMap<Kind, Pool>(Kind.class);
        for (Kind kind : Kind.values()) pools.put(kind, new Pool());
        Set<String> seen = new HashSet<>();
        int total = 0;
        for (Source source : sources) {
            total += pools.get(source.kind()).add(source, queries, seen);
        }
        for (Pool pool : pools.values()) pool.chunks.sort(Comparator.comparingInt(Chunk::priority));

        StringBuilder out = new StringBuilder();
        Set<String> ids = new LinkedHashSet<>();
        boolean truncated = false;
        select:
        for (int remaining = seen.size(); remaining > 0 && out.length() < limit;) {
            for (Kind kind : TURNS) {
                Pool pool = pools.get(kind);
                if (pool.chunks.isEmpty()) continue;
                Chunk chunk = pool.take(kind);
                remaining--;
                String id = prefix + chunk.file() + "-" + chunk.part();
                String header = (out.isEmpty() ? "" : "\n\n") + "【" + id + "】" + kind.label + " " + chunk.ext() + "\n";
                int room = limit - out.length() - header.length();
                if (room <= 0) break select;
                int end = safeEnd(chunk.text(), room);
                if (end == 0) break select;
                truncated |= end < chunk.text().length();
                out.append(header).append(chunk.text(), 0, end);
                ids.add(id);
                pool.selected.add(chunk.file());
            }
        }
        int files = pools.values().stream().mapToInt(pool -> pool.selected.size()).sum();
        int available = pools.values().stream().mapToInt(pool -> pool.files).sum();
        String summary = "选入" + files + "/" + available + "个文件（报告" + pools.get(Kind.REPORT).coverage()
                + "、说明" + pools.get(Kind.GUIDE).coverage() + "、源码" + pools.get(Kind.CODE).coverage() + "）";
        boolean partial = truncated || ids.size() < total;
        if (partial) summary += "，仅选取部分内容";
        return new Selection(out.toString(), Collections.unmodifiableSet(ids), summary, partial);
    }

    private record Chunk(int file, int part, String ext, String text, int priority, int[] scores) {}

    private static final class Pool {
        final List<Chunk> chunks = new ArrayList<>();
        final Set<Integer> selected = new HashSet<>();
        final Map<String, Integer> languages = new LinkedHashMap<>();
        int files;
        int indicator;
        int codeTurn;

        String coverage() {
            return selected.size() + "/" + files;
        }

        int add(Source source, List<Set<String>> queries, Set<String> seen) {
            String text = escapeHeadings(source.text().strip());
            text = UNPAIRED_SURROGATE.matcher(text).replaceAll("\uFFFD");
            if (text.isEmpty()) return 0;
            files++;
            int count = 0;
            int before = chunks.size();
            for (int start = 0, part = 1; start < text.length(); part++) {
                int end = safeEnd(text, start + BLOCK);
                boolean last = end == text.length();
                int line = last ? -1 : text.substring(start, end).lastIndexOf('\n');
                boolean hardCut = !last && line < BLOCK / 2;
                if (!last && !hardCut) end = start + line + 1;
                String body = text.substring(start, end).strip();
                // 无换行的长段保留少量上下文，避免词语刚好跨块。
                start = hardCut ? safeEnd(text, end - 32) : end;
                if (body.isEmpty()) continue;
                count++;
                if (!seen.add(body)) continue;
                Set<String> words = queries.isEmpty() ? Set.of() : terms(body);
                int[] scores = new int[queries.size()];
                for (int i = 0; i < queries.size(); i++) {
                    for (String word : queries.get(i)) if (words.contains(word)) scores[i]++;
                }
                int priority = part == 1 || last ? 0 : 1;
                chunks.add(new Chunk(source.file(), part, source.extension(), body, priority, scores));
            }
            if (source.kind() == Kind.CODE && chunks.size() > before) languages.merge(source.extension(), 1, Integer::sum);
            return count;
        }

        Chunk take(Kind kind) {
            List<Chunk> candidates = chunks;
            if (kind == Kind.CODE && codeTurn++ < 2 && !languages.isEmpty()) {
                String ext = Collections.max(languages.entrySet(), Map.Entry.comparingByValue()).getKey();
                languages.remove(ext);
                candidates = chunks.stream().filter(chunk -> chunk.ext().equals(ext)).toList();
            }
            // 每个指标轮流取一次最佳命中。无命中时按首段、尾段、其他段及来源优先级回退。
            Chunk best = candidates.get(0);
            int size = best.scores().length;
            for (int i = 0; i < size; i++) {
                int current = indicator;
                indicator = (indicator + 1) % size;
                for (Chunk candidate : candidates) {
                    if (candidate.scores()[current] > best.scores()[current]) best = candidate;
                }
                if (best.scores()[current] > 0) break;
            }
            chunks.remove(best);
            return best;
        }
    }

    private static int safeEnd(String text, int limit) {
        int end = Math.min(text.length(), limit);
        return Character.isHighSurrogate(text.charAt(end - 1)) ? end - 1 : end;
    }

    private static Set<String> query(SubmissionRubric.Item item) {
        Set<String> terms = terms(item.name() + " " + item.category() + " " + item.description());
        if (item.levels() != null) {
            for (var level : item.levels()) {
                if (level != null && level.getDescription() != null) terms.addAll(terms(level.getDescription()));
            }
        }
        return terms;
    }

    private static Set<String> terms(String text) {
        Set<String> terms = new HashSet<>();
        var matcher = WORD.matcher(text);
        while (matcher.find()) {
            String word = matcher.group();
            if (Character.isIdeographic(word.codePointAt(0))) {
                for (int i = 0; i + 1 < word.length(); i++) terms.add(word.substring(i, i + 2));
            } else {
                terms.add(word.toLowerCase(Locale.ROOT));
                for (String part : CAMEL.split(word)) if (part.length() > 1) terms.add(part.toLowerCase(Locale.ROOT));
            }
        }
        return terms;
    }
}
