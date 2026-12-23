package com.flyfish.prd.rulebook;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 规则书模块的传输对象（只读查询）。
 *
 * 目录视图不带正文（章节正文可能很长，目录只回编号与标题）；正文只在点开某一章时取。
 */
public final class RuleBookDtos {

    private RuleBookDtos() {
    }

    /** 目录里的一章（只有编号与标题）。 */
    public record ChapterToc(String ruleChapterId, String chapterNo, String title) {
    }

    /** 目录里的一卷：卷编号 + 卷名 + 该卷下的章。 */
    public record VolumeToc(String ruleChapterId, String chapterNo, String title, List<ChapterToc> chapters) {
    }

    /** 规则书目录（书名、版次、简介 + 卷章树）。 */
    public record RuleBookToc(
            String ruleBookId,
            String bookName,
            String bookDesc,
            String edition,
            LocalDateTime updatedAt,
            int chapterCount,
            List<VolumeToc> volumes) {
    }

    /** 某一章的正文（含所属卷的信息，阅读页用）。 */
    public record RuleBookChapter(
            String ruleChapterId,
            String ruleBookId,
            String volumeId,
            String volumeNo,
            String volumeTitle,
            String chapterNo,
            String title,
            String content,
            LocalDateTime updatedAt) {
    }

    /** 模糊查询的一条命中：哪一卷哪一章、是否标题命中、正文上下文片段。 */
    public record RuleBookSearchHit(
            String ruleChapterId,
            String chapterNo,
            String title,
            String volumeId,
            String volumeNo,
            String volumeTitle,
            boolean matchedInTitle,
            String snippet) {
    }

    /** 模糊查询结果。{@code terms} 是按空白切出的关键词（多词为 AND）。 */
    public record RuleBookSearchResult(String keyword, List<String> terms, int total, List<RuleBookSearchHit> hits) {
    }

    // ---------- 规则书语义问答（协议 v1.0 §7） ----------

    /** 语义问答请求体：仅一个问题；去首尾空白后 1..500 字符。 */
    public record RuleQaRequest(String question) {
    }

    /** 章节引用 / 候选章节对象（citations[] 与 candidateChapters[] 共用形状）。 */
    public record RuleQaCitation(String ruleChapterId, String chapterNo, String title,
                                 String volumeId, String volumeNo, String volumeTitle, String excerpt) {
    }

    /**
     * 语义问答响应 data。{@code mode} 为 ANSWERED / NO_EVIDENCE / DEGRADED；
     * 仅 DEGRADED 时带 {@code degradeReason}、{@code degradeMessage} 与既有搜索形状的 {@code search}。
     */
    public record RuleQaResponse(String question, String mode, String answer,
                                 List<RuleQaCitation> citations, List<RuleQaCitation> candidateChapters,
                                 String degradeReason, String degradeMessage,
                                 RuleBookSearchResult search) {
    }

    // ---------- 内置正文的种子形状（rulebook/rulebook.json） ----------

    public record SeedBook(
            String ruleBookId,
            String bookName,
            String bookDesc,
            String edition,
            List<SeedVolume> volumes) {
    }

    public record SeedVolume(
            String ruleChapterId,
            String chapterNo,
            String title,
            List<SeedChapter> chapters) {
    }

    public record SeedChapter(
            String ruleChapterId,
            String chapterNo,
            String title,
            String content) {
    }
}
