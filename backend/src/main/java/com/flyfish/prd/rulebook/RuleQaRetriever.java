package com.flyfish.prd.rulebook;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 规则问答本地检索的纯函数实现（不依赖 Spring / 数据库 / JSON 库，便于直接单测）。
 *
 * <p>口径来源：{@code flyfish_ttg_aicenter/docs/规则问答协议.md} §8。
 * <ul>
 *   <li>输入是现行章节点（{@link SourceChapter}，已按目录顺序排列）；切片不跨章、不改写正文，可前置「卷名 / 章名 / 小标题」上下文。</li>
 *   <li>按 Markdown 标题与段落切分，超长段落按句读边界继续切分；每条切片（含上下文前缀）不超过 480 字符。</li>
 *   <li>中文取连续二元组，英文与数字取连续词元，统一小写；BM25 打分叠加章标题 / 卷标题 / 小标题命中权重。</li>
 *   <li>返回至多 8 条、同一章至多 2 条、得分 &gt; 0，按得分降序、同分目录顺序稳定；候选章节按最佳得分降序去重。</li>
 * </ul>
 */
public final class RuleQaRetriever {

    public static final int MAX_CHUNK_LENGTH = 480;
    public static final int TOP_K = 8;
    public static final int MAX_PER_CHAPTER = 2;

    private static final double K1 = 1.5;
    private static final double B = 0.75;
    private static final double CHAPTER_TITLE_WEIGHT = 2.5;
    private static final double VOLUME_TITLE_WEIGHT = 0.75;
    private static final double SUBHEADING_WEIGHT = 1.5;
    private static final int MAX_CONTEXT_LENGTH = 200;

    private static final Pattern HEADING_PATTERN = Pattern.compile("^#{1,6}[ \\t]+(.+?)[ \\t]*#*[ \\t]*$");
    private static final Pattern PARAGRAPH_PATTERN = Pattern.compile("\\n[ \\t]*\\n+");

    private final List<Chunk> chunks;
    private final List<Doc> docs;
    private final Map<String, Integer> documentFrequency;
    private final double averageLength;

    public RuleQaRetriever(List<SourceChapter> chapters) {
        List<SourceChapter> safeChapters = chapters == null ? List.of()
                : chapters.stream().filter(Objects::nonNull).toList();
        List<Chunk> built = new ArrayList<>();
        int chapterOrder = 0;
        for (SourceChapter chapter : safeChapters) {
            chapterOrder++;
            built.addAll(chunkChapter(chapter, chapterOrder));
        }
        this.chunks = List.copyOf(built);

        List<Doc> builtDocs = new ArrayList<>(chunks.size());
        Map<String, Integer> df = new HashMap<>();
        long totalLength = 0L;
        for (Chunk chunk : chunks) {
            List<String> bodyTokens = tokenize(chunk.body());
            Map<String, Integer> tf = new HashMap<>();
            for (String token : bodyTokens) {
                tf.merge(token, 1, Integer::sum);
            }
            for (String token : tf.keySet()) {
                df.merge(token, 1, Integer::sum);
            }
            Set<String> chapterTokens = new HashSet<>(tokenize(chunk.chapterTitle()));
            Set<String> volumeTokens = new HashSet<>(tokenize(chunk.volumeTitle()));
            Set<String> headingTokens = new HashSet<>(tokenize(chunk.heading()));
            builtDocs.add(new Doc(chunk, bodyTokens.size(), tf, chapterTokens, volumeTokens, headingTokens));
            totalLength += bodyTokens.size();
        }
        this.docs = List.copyOf(builtDocs);
        this.documentFrequency = Map.copyOf(df);
        this.averageLength = docs.isEmpty() ? 0.0 : (double) totalLength / docs.size();
    }

    /** 当前规则书构建出的全部切片（按目录顺序、章内按切片顺序）；测试与排查用。 */
    public List<Chunk> chunks() {
        return chunks;
    }

    /**
     * 检索一个自然语言问题。
     *
     * @return 命中切片（至多 8 条，已按同章上限过滤）与候选章节（按最佳得分降序去重）
     */
    public Result retrieve(String question) {
        List<String> queryTokens = tokenize(question);
        if (queryTokens.isEmpty() || docs.isEmpty()) {
            return new Result(List.of(), List.of());
        }
        Set<String> uniqueTerms = new LinkedHashSet<>(queryTokens);
        List<Entry> scored = new ArrayList<>();
        for (int index = 0; index < docs.size(); index++) {
            Doc doc = docs.get(index);
            double score = 0.0;
            for (String term : uniqueTerms) {
                double idf = idf(term);
                int tf = doc.tf().getOrDefault(term, 0);
                if (tf > 0) {
                    double normalizedLength = 1.0 - B + B * doc.dl() / averageLength;
                    score += idf * (tf * (K1 + 1.0)) / (tf + K1 * normalizedLength);
                }
                if (doc.chapterTitleTokens().contains(term)) {
                    score += idf * CHAPTER_TITLE_WEIGHT;
                }
                if (doc.volumeTitleTokens().contains(term)) {
                    score += idf * VOLUME_TITLE_WEIGHT;
                }
                if (doc.headingTokens().contains(term)) {
                    score += idf * SUBHEADING_WEIGHT;
                }
            }
            if (score > 0.0) {
                scored.add(new Entry(score, index));
            }
        }
        scored.sort((a, b) -> {
            int byScore = Double.compare(b.score(), a.score());
            if (byScore != 0) {
                return byScore;
            }
            return Integer.compare(a.index(), b.index());
        });

        List<ScoredChunk> hits = new ArrayList<>();
        Map<String, Integer> perChapter = new HashMap<>();
        for (Entry entry : scored) {
            if (hits.size() >= TOP_K) {
                break;
            }
            Chunk chunk = chunks.get(entry.index());
            int used = perChapter.getOrDefault(chunk.ruleChapterId(), 0);
            if (used >= MAX_PER_CHAPTER) {
                continue;
            }
            perChapter.put(chunk.ruleChapterId(), used + 1);
            hits.add(new ScoredChunk(chunk, entry.score()));
        }

        Map<String, ChapterCandidate> candidates = new LinkedHashMap<>();
        for (ScoredChunk hit : hits) {
            Chunk chunk = hit.chunk();
            candidates.putIfAbsent(chunk.ruleChapterId(), new ChapterCandidate(
                    chunk.ruleChapterId(), chunk.chapterNo(), chunk.chapterTitle(),
                    chunk.volumeId(), chunk.volumeNo(), chunk.volumeTitle(), chunk.text()));
        }
        return new Result(List.copyOf(hits), List.copyOf(candidates.values()));
    }

    /**
     * 小写归一后的词元序列：连续中文取二元组，连续 ASCII 英文 / 数字取一个词元；标点与空白丢弃。
     */
    public static List<String> tokenize(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        List<String> tokens = new ArrayList<>();
        int length = lower.length();
        int i = 0;
        while (i < length) {
            char c = lower.charAt(i);
            if (isHan(c)) {
                int j = i + 1;
                while (j < length && isHan(lower.charAt(j))) {
                    j++;
                }
                for (int k = i; k + 1 < j; k++) {
                    tokens.add(lower.substring(k, k + 2));
                }
                i = j;
            } else if (isAsciiAlnum(c)) {
                int j = i + 1;
                while (j < length && isAsciiAlnum(lower.charAt(j))) {
                    j++;
                }
                tokens.add(lower.substring(i, j));
                i = j;
            } else {
                i++;
            }
        }
        return tokens;
    }

    private double idf(String term) {
        int df = documentFrequency.getOrDefault(term, 0);
        int n = docs.size();
        return Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
    }

    private static boolean isHan(char c) {
        return (c >= '\u4e00' && c <= '\u9fff') || (c >= '\u3400' && c <= '\u4dbf');
    }

    private static boolean isAsciiAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    // ---------- 切片 ----------

    private static List<Chunk> chunkChapter(SourceChapter chapter, int chapterOrder) {
        String content = chapter.content() == null ? ""
                : chapter.content().replace("\r\n", "\n").replace('\r', '\n');
        if (content.isBlank()) {
            return List.of();
        }
        String chapterId = nullToEmpty(chapter.ruleChapterId());
        String chapterNo = nullToEmpty(chapter.chapterNo());
        String chapterTitle = nullToEmpty(chapter.title());
        String volumeId = nullToEmpty(chapter.volumeId());
        String volumeNo = nullToEmpty(chapter.volumeNo());
        String volumeTitle = nullToEmpty(chapter.volumeTitle());

        List<Section> sections = new ArrayList<>();
        String heading = "";
        StringBuilder body = new StringBuilder();
        for (String line : content.split("\n", -1)) {
            Matcher matcher = HEADING_PATTERN.matcher(line);
            if (matcher.matches()) {
                addSection(sections, heading, body.toString());
                heading = matcher.group(1).strip();
                body.setLength(0);
            } else {
                if (body.length() > 0) {
                    body.append('\n');
                }
                body.append(line);
            }
        }
        addSection(sections, heading, body.toString());

        List<Chunk> result = new ArrayList<>();
        int chunkOrder = 0;
        for (Section section : sections) {
            String prefix = contextPrefix(volumeTitle, chapterTitle, section.heading());
            int budget = MAX_CHUNK_LENGTH - prefix.length();
            if (budget <= 0) {
                continue;
            }
            for (String piece : splitBodies(section.body(), budget)) {
                if (piece.isBlank()) {
                    continue;
                }
                chunkOrder++;
                String chunkId = chapterId + "#" + chunkOrder;
                String text = prefix + piece;
                result.add(new Chunk(chunkId, chapterId, chapterNo, chapterTitle,
                        volumeId, volumeNo, volumeTitle, text, section.heading(), piece,
                        chapterOrder, chunkOrder));
            }
        }
        return result;
    }

    private static void addSection(List<Section> sections, String heading, String rawBody) {
        if (rawBody != null && !rawBody.isBlank()) {
            sections.add(new Section(heading == null ? "" : heading, rawBody));
        }
    }

    private static String contextPrefix(String volumeTitle, String chapterTitle, String heading) {
        List<String> parts = new ArrayList<>();
        addContextPart(parts, volumeTitle);
        addContextPart(parts, chapterTitle);
        addContextPart(parts, heading);
        String joined = String.join(" / ", parts);
        if (joined.length() > MAX_CONTEXT_LENGTH) {
            joined = truncate(joined, MAX_CONTEXT_LENGTH - 1) + "…";
        }
        return "【" + joined + "】\n";
    }

    private static void addContextPart(List<String> parts, String value) {
        if (value != null && !value.isBlank()) {
            parts.add(value.strip());
        }
    }

    /**
     * 把一个小节正文拆成若干条片段：优先按空行段落打包；超过预算的段落按句读边界继续切。
     * 片段正文都是原段落（去首尾空白后）的连续子串，不改写内容。
     */
    private static List<String> splitBodies(String rawBody, int budget) {
        List<String> pieces = new ArrayList<>();
        String normalized = rawBody.strip();
        if (normalized.isEmpty()) {
            return pieces;
        }
        String[] paragraphs = PARAGRAPH_PATTERN.split(normalized);
        StringBuilder current = new StringBuilder();
        for (String rawParagraph : paragraphs) {
            String paragraph = rawParagraph.strip();
            if (paragraph.isEmpty()) {
                continue;
            }
            if (paragraph.length() > budget) {
                if (current.length() > 0) {
                    pieces.add(current.toString());
                    current.setLength(0);
                }
                pieces.addAll(splitLongParagraph(paragraph, budget));
            } else if (current.length() == 0) {
                current.append(paragraph);
            } else if (current.length() + 2 + paragraph.length() <= budget) {
                current.append("\n\n").append(paragraph);
            } else {
                pieces.add(current.toString());
                current.setLength(0);
                current.append(paragraph);
            }
        }
        if (current.length() > 0) {
            pieces.add(current.toString());
        }
        return pieces;
    }

    private static List<String> splitLongParagraph(String paragraph, int budget) {
        List<String> pieces = new ArrayList<>();
        int length = paragraph.length();
        int start = 0;
        while (start < length) {
            while (start < length && Character.isWhitespace(paragraph.charAt(start))) {
                start++;
            }
            if (start >= length) {
                break;
            }
            int maxEnd = Math.min(length, start + budget);
            if (maxEnd == length) {
                String rest = paragraph.substring(start).strip();
                if (!rest.isEmpty()) {
                    pieces.add(rest);
                }
                break;
            }
            int cut = -1;
            for (int i = maxEnd - 1; i > start; i--) {
                if (isSentenceBoundary(paragraph.charAt(i))) {
                    cut = i + 1;
                    break;
                }
            }
            if (cut <= start) {
                for (int i = maxEnd - 1; i > start; i--) {
                    if (isSoftBoundary(paragraph.charAt(i))) {
                        cut = i + 1;
                        break;
                    }
                }
            }
            if (cut <= start) {
                cut = maxEnd;
            }
            if (cut < length && cut > start + 1 && Character.isHighSurrogate(paragraph.charAt(cut - 1))) {
                cut--;
            }
            String piece = paragraph.substring(start, cut).strip();
            if (!piece.isEmpty()) {
                pieces.add(piece);
            }
            start = cut;
        }
        return pieces;
    }

    private static boolean isSentenceBoundary(char c) {
        return c == '。' || c == '！' || c == '？' || c == '；'
                || c == '!' || c == '?' || c == ';';
    }

    private static boolean isSoftBoundary(char c) {
        return c == '，' || c == '、' || c == ',' || c == '：' || c == ':';
    }

    private static String truncate(String value, int maxCodeUnits) {
        if (value == null) {
            return "";
        }
        if (value.length() <= maxCodeUnits) {
            return value;
        }
        int end = Math.max(0, maxCodeUnits);
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record Section(String heading, String body) {
    }

    private record Doc(Chunk chunk, int dl, Map<String, Integer> tf, Set<String> chapterTitleTokens,
                       Set<String> volumeTitleTokens, Set<String> headingTokens) {
    }

    private record Entry(double score, int index) {
    }

    /** 供检索使用的现行章节（内容为库内正文，元数据随切片携带）。 */
    public record SourceChapter(String ruleChapterId, String chapterNo, String title,
                                String volumeId, String volumeNo, String volumeTitle, String content) {
    }

    /**
     * 一条切片。{@code text} 是「上下文前缀 + body」，总长不超过 480；
     * {@code body} 是原章正文的连续子串（不改写、不跨章）。
     */
    public record Chunk(String chunkId, String ruleChapterId, String chapterNo, String chapterTitle,
                        String volumeId, String volumeNo, String volumeTitle,
                        String text, String heading, String body, int chapterOrder, int chunkOrder) {
    }

    /** 带检索得分的命中切片。 */
    public record ScoredChunk(Chunk chunk, double score) {
    }

    /** 候选章节：章节元数据 + 该章最佳命中切片的片段。 */
    public record ChapterCandidate(String ruleChapterId, String chapterNo, String title,
                                   String volumeId, String volumeNo, String volumeTitle, String excerpt) {
    }

    /** 一次检索的结果。{@code hits} 已按同章上限过滤并排序；{@code candidates} 按最佳得分降序去重。 */
    public record Result(List<ScoredChunk> hits, List<ChapterCandidate> candidates) {
        public boolean isEmpty() {
            return hits.isEmpty();
        }

        public List<Chunk> hitChunks() {
            return hits.stream().map(ScoredChunk::chunk).toList();
        }
    }
}
