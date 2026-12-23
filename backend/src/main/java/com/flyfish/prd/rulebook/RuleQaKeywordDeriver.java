package com.flyfish.prd.rulebook;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 语义问答降级时的关键词派生（不调用任何模型）。
 *
 * <p>既有 {@link RuleBookService#search(String)} 是「空白分隔 + 全部命中（AND）的子串匹配」，
 * 直接拿自然语言整句几乎必然查不到。这里先从问题原文尝试（不超过 100 字符时），再尝试
 * 高信息量中文二元组 / 英文数字词元的两两组合，最后退到单个词元与截断后的原问题；
 * 每个候选都保证不超过 {@value RuleBookService#MAX_KEYWORD_LENGTH} 字符，并返回第一次
 * 命中数大于 0 的既有查询结果，形状与 {@code GET /api/rule-book/search} 完全一致。
 */
public final class RuleQaKeywordDeriver {

    private static final int MAX_TERMS = 5;

    /** 仅由这些虚词组成的二元组不参与派生（避免把「可以 / 什么 / 怎么」当关键词）。 */
    private static final Set<String> STOP_BIGRAMS = Set.of(
            "可以", "可能", "能否", "是否", "什么", "怎么", "如何", "哪些", "哪里", "去哪",
            "为什么", "多少", "几个", "这个", "那个", "我们", "他们", "它们", "请问", "一下",
            "之后", "以后", "时候", "身上", "应该", "需要", "不能", "不会", "不要", "的话",
            "是不是", "有没有", "能不能", "会不会", "要不要", "怎么办");

    private static final String STOP_CHARS = "的了呢吗吧啊呀嘛么哪什怎谁几这那";

    private RuleQaKeywordDeriver() {
    }

    /**
     * 用派生关键词调用既有 {@link RuleBookService#search(String)}。
     * 任何失败都不会抛出到这里之外：调用方仍负责在更外层兜底为合法的空结果形状。
     */
    public static RuleBookDtos.RuleBookSearchResult search(RuleBookService ruleBookService, String question) {
        String trimmed = question == null ? "" : question.strip();
        List<String> candidates = deriveCandidates(trimmed);
        RuleBookDtos.RuleBookSearchResult last = null;
        for (String candidate : candidates) {
            RuleBookDtos.RuleBookSearchResult result = ruleBookService.search(candidate);
            last = result;
            if (result != null && result.total() > 0) {
                return result;
            }
        }
        if (last != null) {
            return last;
        }
        return ruleBookService.search(truncate(trimmed, RuleBookService.MAX_KEYWORD_LENGTH));
    }

    /**
     * 为问题生成候选检索词（已去重，均不超过 100 字符，至少一个非空候选）。
     * 顺序：原问题（若长度允许）→ 高信息量词元两两组合 → 单词元 → 截断后的原问题。
     */
    public static List<String> deriveCandidates(String question) {
        String trimmed = question == null ? "" : question.strip();
        List<String> out = new ArrayList<>();
        addCandidate(out, trimmed);

        List<String> terms = significantTerms(trimmed);
        int pairLimit = Math.min(terms.size(), MAX_TERMS);
        for (int i = 0; i < pairLimit; i++) {
            for (int j = i + 1; j < pairLimit; j++) {
                addCandidate(out, terms.get(i) + " " + terms.get(j));
            }
        }
        for (String term : terms) {
            addCandidate(out, term);
        }
        addCandidate(out, truncate(trimmed, RuleBookService.MAX_KEYWORD_LENGTH));
        if (out.isEmpty()) {
            // 极端输入（例如全空白且原问题超过上限）：保证落入既有 search 时仍是合法非空关键词。
            out.add("规则");
        }
        return List.copyOf(out);
    }

    private static List<String> significantTerms(String question) {
        if (question.isEmpty()) {
            return List.of();
        }
        String lower = question.toLowerCase(Locale.ROOT);
        Map<String, Integer> firstPos = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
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
                    String bigram = lower.substring(k, k + 2);
                    if (STOP_CHARS.indexOf(bigram.charAt(0)) >= 0
                            && STOP_CHARS.indexOf(bigram.charAt(1)) >= 0) {
                        continue;
                    }
                    if (STOP_BIGRAMS.contains(bigram)) {
                        continue;
                    }
                    recordTerm(firstPos, counts, bigram, k);
                }
                i = j;
            } else if (isAsciiAlnum(c)) {
                int j = i + 1;
                while (j < length && isAsciiAlnum(lower.charAt(j))) {
                    j++;
                }
                if (j - i >= 2) {
                    recordTerm(firstPos, counts, lower.substring(i, j), i);
                }
                i = j;
            } else {
                i++;
            }
        }
        List<String> terms = new ArrayList<>(firstPos.keySet());
        terms.sort((a, b) -> {
            int byCount = Integer.compare(counts.getOrDefault(b, 0), counts.getOrDefault(a, 0));
            if (byCount != 0) {
                return byCount;
            }
            return Integer.compare(firstPos.getOrDefault(a, Integer.MAX_VALUE),
                    firstPos.getOrDefault(b, Integer.MAX_VALUE));
        });
        return terms;
    }

    private static void recordTerm(Map<String, Integer> firstPos, Map<String, Integer> counts,
                                   String term, int position) {
        if (term.isBlank() || term.length() > RuleBookService.MAX_KEYWORD_LENGTH) {
            return;
        }
        firstPos.putIfAbsent(term, position);
        counts.merge(term, 1, Integer::sum);
    }

    private static void addCandidate(List<String> out, String raw) {
        if (raw == null) {
            return;
        }
        String candidate = raw.strip();
        if (candidate.isEmpty() || candidate.length() > RuleBookService.MAX_KEYWORD_LENGTH) {
            return;
        }
        if (!out.contains(candidate)) {
            out.add(candidate);
        }
    }

    private static boolean isHan(char c) {
        return (c >= '\u4e00' && c <= '\u9fff') || (c >= '\u3400' && c <= '\u4dbf');
    }

    private static boolean isAsciiAlnum(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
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
}
