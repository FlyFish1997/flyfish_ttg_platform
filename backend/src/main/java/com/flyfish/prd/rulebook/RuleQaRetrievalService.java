package com.flyfish.prd.rulebook;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则问答本地检索服务：每次从 {@code T_RULE_BOOK} / {@code T_RULE_CHAPTER} 的现行正文读取章节点，
 * 按目录顺序组装 {@link RuleQaRetriever.SourceChapter}，再交给纯函数检索器切片与打分。
 *
 * <p>这里不缓存索引：规则书虽为内置只读数据，但测试或后续入库同步可能更新正文；每次重建成本很低，
 * 且保证切片一定来自数据库里的现行章节正文。
 */
@Service
public class RuleQaRetrievalService {

    private final RuleBookRepository ruleBookRepository;
    private final RuleChapterRepository ruleChapterRepository;

    public RuleQaRetrievalService(RuleBookRepository ruleBookRepository,
                                  RuleChapterRepository ruleChapterRepository) {
        this.ruleBookRepository = ruleBookRepository;
        this.ruleChapterRepository = ruleChapterRepository;
    }

    /**
     * 读取规则书，构建切片并检索问题。
     *
     * @return 书名 / 版次等规则书元数据 + 本次本地检索结果
     */
    @Transactional(readOnly = true)
    public RetrievalSnapshot retrieve(String question) {
        RuleBookEntity book = ruleBookRepository.findAll().stream()
                .min(Comparator.comparing(RuleBookEntity::getRuleBookId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "规则书尚未入库"));
        List<RuleChapterEntity> rows = new ArrayList<>(ruleChapterRepository.findByRuleBookId(book.getRuleBookId()));

        List<RuleChapterEntity> volumes = rows.stream()
                .filter(RuleChapterEntity::isVolume)
                .sorted(RuleQaRetrievalService::compareOrder)
                .toList();
        Map<String, List<RuleChapterEntity>> chaptersByVolume = new HashMap<>();
        for (RuleChapterEntity row : rows) {
            if (!row.isVolume()) {
                chaptersByVolume.computeIfAbsent(row.getParentId(), key -> new ArrayList<>()).add(row);
            }
        }

        List<RuleQaRetriever.SourceChapter> sources = new ArrayList<>();
        for (RuleChapterEntity volume : volumes) {
            List<RuleChapterEntity> chapters = chaptersByVolume.getOrDefault(volume.getRuleChapterId(), List.of())
                    .stream()
                    .sorted(RuleQaRetrievalService::compareOrder)
                    .toList();
            for (RuleChapterEntity chapter : chapters) {
                sources.add(new RuleQaRetriever.SourceChapter(
                        chapter.getRuleChapterId(), chapter.getChapterNo(), chapter.getChapterTitle(),
                        volume.getRuleChapterId(), volume.getChapterNo(), volume.getChapterTitle(),
                        chapter.getChapterContent()));
            }
        }

        RuleQaRetriever retriever = new RuleQaRetriever(sources);
        RuleQaRetriever.Result result = retriever.retrieve(question);
        return new RetrievalSnapshot(
                blankToEmpty(book.getRuleBookId()),
                blankToEmpty(book.getBookName()),
                blankToEmpty(book.getEdition()),
                result);
    }

    private static int compareOrder(RuleChapterEntity a, RuleChapterEntity b) {
        int sa = a.getSortNo() == null ? Integer.MAX_VALUE : a.getSortNo();
        int sb = b.getSortNo() == null ? Integer.MAX_VALUE : b.getSortNo();
        if (sa != sb) {
            return Integer.compare(sa, sb);
        }
        return String.valueOf(a.getRuleChapterId()).compareTo(String.valueOf(b.getRuleChapterId()));
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 规则书元数据 + 本地检索结果。 */
    public record RetrievalSnapshot(String ruleBookId, String bookName, String edition,
                                    RuleQaRetriever.Result result) {
    }
}
