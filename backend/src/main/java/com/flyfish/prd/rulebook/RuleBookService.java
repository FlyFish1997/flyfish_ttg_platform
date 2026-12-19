package com.flyfish.prd.rulebook;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 规则书只读查询 + 内置正文入库。
 *
 * - 目录：卷（{@code parentId == null}）→ 章（{@code parentId == 卷ID}），同层按 {@code sortNo} 升序。
 * - 正文：只有章节点可读；不存在的 ID 与卷节点 ID 都回 {@code 40434}。
 * - 模糊查询：对章节标题与正文做大小写不敏感的子串匹配；空白分隔的多个关键词必须全部命中
 *   （AND）。命中结果按「标题命中优先，其余保持目录顺序」排序，每条带正文上下文片段。
 * - 入库：启动时把 {@code rulebook/rulebook.json} 同步进库（幂等 upsert，删除书中已不存在的旧行）。
 */
@Service
public class RuleBookService {

    /** 单个查询关键词的最大长度（字符）。 */
    public static final int MAX_KEYWORD_LENGTH = 100;
    private static final int SNIPPET_BEFORE = 40;
    private static final int SNIPPET_LENGTH = 110;

    private final RuleBookRepository ruleBookRepository;
    private final RuleChapterRepository ruleChapterRepository;

    public RuleBookService(RuleBookRepository ruleBookRepository, RuleChapterRepository ruleChapterRepository) {
        this.ruleBookRepository = ruleBookRepository;
        this.ruleChapterRepository = ruleChapterRepository;
    }

    // ---------- 查询 ----------

    @Transactional(readOnly = true)
    public RuleBookDtos.RuleBookToc toc() {
        RuleBookEntity book = requireBook();
        List<RuleChapterEntity> rows = orderedRows(book.getRuleBookId());
        Map<String, List<RuleChapterEntity>> byParent = new HashMap<>();
        for (RuleChapterEntity row : rows) {
            if (!row.isVolume()) {
                byParent.computeIfAbsent(row.getParentId(), k -> new ArrayList<>()).add(row);
            }
        }
        List<RuleBookDtos.VolumeToc> volumes = new ArrayList<>();
        int chapterCount = 0;
        for (RuleChapterEntity row : rows) {
            if (!row.isVolume()) {
                continue;
            }
            List<RuleBookDtos.ChapterToc> chapters = byParent.getOrDefault(row.getRuleChapterId(), List.of())
                    .stream()
                    .sorted(RuleBookService::compareOrder)
                    .map(c -> new RuleBookDtos.ChapterToc(c.getRuleChapterId(), c.getChapterNo(), c.getChapterTitle()))
                    .toList();
            chapterCount += chapters.size();
            volumes.add(new RuleBookDtos.VolumeToc(row.getRuleChapterId(), row.getChapterNo(),
                    row.getChapterTitle(), chapters));
        }
        return new RuleBookDtos.RuleBookToc(book.getRuleBookId(), book.getBookName(), book.getBookDesc(),
                book.getEdition(), book.getUpdatedAt(), chapterCount, volumes);
    }

    @Transactional(readOnly = true)
    public RuleBookDtos.RuleBookChapter chapter(String chapterId) {
        RuleBookEntity book = requireBook();
        RuleChapterEntity row = chapterId == null ? null : ruleChapterRepository.findById(chapterId).orElse(null);
        if (row == null || row.isVolume() || !book.getRuleBookId().equals(row.getRuleBookId())) {
            throw new BizException(ErrorCode.RULE_CHAPTER_NOT_FOUND);
        }
        RuleChapterEntity volume = ruleChapterRepository.findById(row.getParentId()).orElse(null);
        if (volume == null || !volume.isVolume() || !book.getRuleBookId().equals(volume.getRuleBookId())) {
            throw new BizException(ErrorCode.RULE_CHAPTER_NOT_FOUND);
        }
        return new RuleBookDtos.RuleBookChapter(row.getRuleChapterId(), row.getRuleBookId(),
                volume.getRuleChapterId(), volume.getChapterNo(), volume.getChapterTitle(),
                row.getChapterNo(), row.getChapterTitle(), row.getChapterContent(), row.getUpdatedAt());
    }

    @Transactional(readOnly = true)
    public RuleBookDtos.RuleBookSearchResult search(String q) {
        // 全角空格（U+3000）/ 不换行空格（U+00A0）按普通空格处理，再按空白切词（多词 AND）。
        String keyword = q == null ? "" : q.replace('\u3000', ' ').replace('\u00A0', ' ').strip();
        if (keyword.length() > MAX_KEYWORD_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID, "查询关键词不能超过 " + MAX_KEYWORD_LENGTH + " 个字符");
        }
        if (keyword.isEmpty()) {
            return new RuleBookDtos.RuleBookSearchResult("", List.of(), 0, List.of());
        }
        List<String> terms = List.of(keyword.split("\\s+"));
        List<String> lowered = terms.stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();

        RuleBookEntity book = requireBook();
        List<RuleChapterEntity> rows = orderedRows(book.getRuleBookId());
        Map<String, RuleChapterEntity> volumes = new LinkedHashMap<>();
        for (RuleChapterEntity row : rows) {
            if (row.isVolume()) {
                volumes.put(row.getRuleChapterId(), row);
            }
        }
        List<RuleBookDtos.RuleBookSearchHit> titleHits = new ArrayList<>();
        List<RuleBookDtos.RuleBookSearchHit> contentHits = new ArrayList<>();
        for (RuleChapterEntity row : rows) {
            if (row.isVolume()) {
                continue;
            }
            RuleChapterEntity volume = volumes.get(row.getParentId());
            if (volume == null) {
                continue;
            }
            String title = row.getChapterTitle() == null ? "" : row.getChapterTitle();
            String content = row.getChapterContent() == null ? "" : row.getChapterContent();
            String titleLower = title.toLowerCase(Locale.ROOT);
            String contentLower = content.toLowerCase(Locale.ROOT);
            boolean allMatched = true;
            for (String term : lowered) {
                if (!titleLower.contains(term) && !contentLower.contains(term)) {
                    allMatched = false;
                    break;
                }
            }
            if (!allMatched) {
                continue;
            }
            boolean titleMatched = lowered.stream().anyMatch(titleLower::contains);
            RuleBookDtos.RuleBookSearchHit hit = new RuleBookDtos.RuleBookSearchHit(
                    row.getRuleChapterId(), row.getChapterNo(), title,
                    volume.getRuleChapterId(), volume.getChapterNo(), volume.getChapterTitle(),
                    titleMatched, snippet(content, contentLower, lowered));
            (titleMatched ? titleHits : contentHits).add(hit);
        }
        List<RuleBookDtos.RuleBookSearchHit> hits = new ArrayList<>(titleHits);
        hits.addAll(contentHits);
        return new RuleBookDtos.RuleBookSearchResult(keyword, terms, hits.size(), hits);
    }

    /** 正文上下文片段：取第一个命中的关键词（按正文出现位置）前后各若干字，压平换行。 */
    private static String snippet(String content, String contentLower, List<String> loweredTerms) {
        if (content.isEmpty()) {
            return "";
        }
        int pos = -1;
        for (String term : loweredTerms) {
            int idx = contentLower.indexOf(term);
            if (idx >= 0 && (pos < 0 || idx < pos)) {
                pos = idx;
            }
        }
        int start = pos < 0 ? 0 : Math.max(0, pos - SNIPPET_BEFORE);
        int end = pos < 0 ? Math.min(content.length(), SNIPPET_LENGTH)
                : Math.min(content.length(), start + SNIPPET_LENGTH);
        String piece = content.substring(start, end).replaceAll("\\s+", " ").strip();
        StringBuilder sb = new StringBuilder();
        if (start > 0) {
            sb.append('…');
        }
        sb.append(piece);
        if (end < content.length()) {
            sb.append('…');
        }
        return sb.toString();
    }

    private RuleBookEntity requireBook() {
        return ruleBookRepository.findAll().stream()
                .min(Comparator.comparing(RuleBookEntity::getRuleBookId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "规则书尚未入库"));
    }

    private List<RuleChapterEntity> orderedRows(String ruleBookId) {
        List<RuleChapterEntity> rows = new ArrayList<>(ruleChapterRepository.findByRuleBookId(ruleBookId));
        rows.sort(RuleBookService::compareOrder);
        return rows;
    }

    private static int compareOrder(RuleChapterEntity a, RuleChapterEntity b) {
        int sa = a.getSortNo() == null ? Integer.MAX_VALUE : a.getSortNo();
        int sb = b.getSortNo() == null ? Integer.MAX_VALUE : b.getSortNo();
        if (sa != sb) {
            return Integer.compare(sa, sb);
        }
        return String.valueOf(a.getRuleChapterId()).compareTo(String.valueOf(b.getRuleChapterId()));
    }

    // ---------- 入库（内置正文同步） ----------

    /**
     * 把种子正文同步进库。全量在一个事务里完成；校验失败（缺字段、ID 重复、超列宽）直接抛异常，
     * 让启动失败，绝不带着半本规则书继续跑。只有内容真的变了才更新 {@code updatedAt}。
     */
    @Transactional
    public void syncFromSeed(RuleBookDtos.SeedBook seed) {
        if (seed == null) {
            throw new IllegalStateException("规则书种子为空");
        }
        String bookId = requireText(seed.ruleBookId(), "ruleBookId", 32);
        String bookName = requireText(seed.bookName(), "bookName", RuleBookEntity.MAX_NAME_LENGTH);
        String bookDesc = optionalText(seed.bookDesc(), "bookDesc", RuleBookEntity.MAX_DESC_LENGTH);
        String edition = optionalText(seed.edition(), "edition", RuleBookEntity.MAX_EDITION_LENGTH);
        if (seed.volumes() == null || seed.volumes().isEmpty()) {
            throw new IllegalStateException("规则书至少需要一卷");
        }

        Set<String> ids = new HashSet<>();
        ids.add(bookId);
        List<RuleChapterEntity> desired = new ArrayList<>();
        int volumeOrder = 0;
        for (RuleBookDtos.SeedVolume volume : seed.volumes()) {
            volumeOrder++;
            if (volume == null) {
                throw new IllegalStateException("规则书卷种子为空");
            }
            String volumeId = requireUniqueId(volume.ruleChapterId(), "卷", ids);
            String volumeNo = requireText(volume.chapterNo(), "卷编号", RuleChapterEntity.MAX_NO_LENGTH);
            String volumeTitle = requireText(volume.title(), "卷标题", RuleChapterEntity.MAX_TITLE_LENGTH);
            if (volume.chapters() == null || volume.chapters().isEmpty()) {
                throw new IllegalStateException("卷「" + volumeTitle + "」没有任何章");
            }
            RuleChapterEntity volumeRow = new ChapterDraft(volumeId, bookId, null, volumeNo, volumeTitle, null,
                    volumeOrder).toEntity();
            desired.add(volumeRow);
            int chapterOrder = 0;
            for (RuleBookDtos.SeedChapter chapter : volume.chapters()) {
                chapterOrder++;
                if (chapter == null) {
                    throw new IllegalStateException("规则书章种子为空");
                }
                String chapterId = requireUniqueId(chapter.ruleChapterId(), "章", ids);
                String chapterNo = requireText(chapter.chapterNo(), "章编号", RuleChapterEntity.MAX_NO_LENGTH);
                String chapterTitle = requireText(chapter.title(), "章标题", RuleChapterEntity.MAX_TITLE_LENGTH);
                String content = requireText(chapter.content(), "章正文「" + chapterTitle + "」",
                        RuleChapterEntity.MAX_CONTENT_LENGTH);
                desired.add(new ChapterDraft(chapterId, bookId, volumeId, chapterNo, chapterTitle, content,
                        chapterOrder).toEntity());
            }
        }

        LocalDateTime now = LocalDateTime.now();
        RuleBookEntity book = ruleBookRepository.findById(bookId).orElse(null);
        if (book == null) {
            book = new RuleBookEntity();
            book.setRuleBookId(bookId);
            book.setCreatedAt(now);
            book.setUpdatedAt(now);
            book.setBookName(bookName);
            book.setBookDesc(bookDesc);
            book.setEdition(edition);
            ruleBookRepository.save(book);
        } else if (!Objects.equals(book.getBookName(), bookName)
                || !Objects.equals(book.getBookDesc(), bookDesc)
                || !Objects.equals(book.getEdition(), edition)) {
            book.setBookName(bookName);
            book.setBookDesc(bookDesc);
            book.setEdition(edition);
            book.setUpdatedAt(now);
            ruleBookRepository.save(book);
        }

        List<RuleChapterEntity> existing = ruleChapterRepository.findByRuleBookId(bookId);
        Map<String, RuleChapterEntity> existingById = new HashMap<>();
        for (RuleChapterEntity row : existing) {
            existingById.put(row.getRuleChapterId(), row);
        }
        Set<String> desiredIds = new HashSet<>();
        for (RuleChapterEntity target : desired) {
            desiredIds.add(target.getRuleChapterId());
            RuleChapterEntity current = existingById.get(target.getRuleChapterId());
            if (current == null) {
                target.setCreatedAt(now);
                target.setUpdatedAt(now);
                ruleChapterRepository.save(target);
                continue;
            }
            boolean changed = !Objects.equals(current.getRuleBookId(), target.getRuleBookId())
                    || !Objects.equals(current.getParentId(), target.getParentId())
                    || !Objects.equals(current.getChapterNo(), target.getChapterNo())
                    || !Objects.equals(current.getChapterTitle(), target.getChapterTitle())
                    || !Objects.equals(current.getChapterContent(), target.getChapterContent())
                    || !Objects.equals(current.getSortNo(), target.getSortNo());
            if (changed) {
                current.setRuleBookId(target.getRuleBookId());
                current.setParentId(target.getParentId());
                current.setChapterNo(target.getChapterNo());
                current.setChapterTitle(target.getChapterTitle());
                current.setChapterContent(target.getChapterContent());
                current.setSortNo(target.getSortNo());
                current.setUpdatedAt(now);
                ruleChapterRepository.save(current);
            }
        }
        for (String oldId : existingById.keySet()) {
            if (!desiredIds.contains(oldId)) {
                ruleChapterRepository.deleteById(oldId);
            }
        }
    }

    private static String requireUniqueId(String raw, String what, Set<String> ids) {
        String id = requireText(raw, what + "ID", 32);
        if (!ids.add(id)) {
            throw new IllegalStateException("规则书种子 " + what + "ID 重复：" + id);
        }
        return id;
    }

    private static String requireText(String raw, String what, int maxLength) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("规则书种子缺少必填项：" + what);
        }
        if (raw.length() > maxLength) {
            throw new IllegalStateException("规则书种子 " + what + " 超过上限 " + maxLength + " 字符（实际 "
                    + raw.length() + "）");
        }
        return raw;
    }

    private static String optionalText(String raw, String what, int maxLength) {
        if (raw != null && raw.length() > maxLength) {
            throw new IllegalStateException("规则书种子 " + what + " 超过上限 " + maxLength + " 字符");
        }
        return raw;
    }

    /** 构造目录行的小工具（只用于入库）。 */
    private record ChapterDraft(String id, String bookId, String parentId, String no, String title, String content,
                                int sortNo) {
        RuleChapterEntity toEntity() {
            RuleChapterEntity e = new RuleChapterEntity();
            e.setRuleChapterId(id);
            e.setRuleBookId(bookId);
            e.setParentId(parentId);
            e.setChapterNo(no);
            e.setChapterTitle(title);
            e.setChapterContent(content);
            e.setSortNo(sortNo);
            return e;
        }
    }
}
