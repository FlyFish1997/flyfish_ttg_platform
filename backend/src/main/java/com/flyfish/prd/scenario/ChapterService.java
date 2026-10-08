package com.flyfish.prd.scenario;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 章节。
 *
 * **归属判定一律看「剧本的创建者」，不看章节自己的 `creator_id`。**
 * 理由：章节是剧本的一部分，能改这份内容的权威在剧本上；
 * `creator_id` 只记「这一章是谁写的」，是事实记录，不是权限依据。
 * 这条在将来支持「转让剧本」时尤其重要——转让剧本，它的章节自然跟着走。
 *
 * 可见性（Q-53）：拥有者看得到全部；其他人**只能看到已发布的章节**，
 * 而且**剧本本身也必须已发布**（剧本都看不到，它的章节更不该看到）。
 */
@Service
public class ChapterService {

    private final ChapterRepository chapterRepository;
    private final ScenarioService scenarioService;

    public ChapterService(ChapterRepository chapterRepository, ScenarioService scenarioService) {
        this.chapterRepository = chapterRepository;
        this.scenarioService = scenarioService;
    }

    @Transactional
    public ChapterEntity create(String scenarioId, String userId, int chapterNo, String name, String content) {
        // 剧本必须存在、且当前用户是它的创建者（校验第 8 条 + 归属）
        scenarioService.requireOwnedBy(scenarioId, userId);
        assertContentWithinLimit(content);

        ChapterEntity chapter = new ChapterEntity();
        chapter.setChapterId(UserService.newId());
        chapter.setScenarioId(scenarioId);
        chapter.setChapterNo(chapterNo);
        chapter.setChapterName(name);
        chapter.setChapterContent(content);
        chapter.setCreatorId(userId);
        chapter.setStatus(ContentStatuses.CHAPTER_DRAFT);
        LocalDateTime now = LocalDateTime.now();
        chapter.setCreatedAt(now);
        chapter.setUpdatedAt(now);

        try {
            // saveAndFlush：让唯一约束在这里就炸，而不是等到事务提交时才炸——
            // 那样就没机会把它翻译成一个人能看懂的错误码了
            return chapterRepository.saveAndFlush(chapter);
        } catch (DataIntegrityViolationException ex) {
            // 唯一约束是最终防线（并发下两次"先查后插"可能双双通过），必须接住它。
            // 实测：去掉这里的翻译，重复序号会变成 500 而不是 409。
            throw new BizException(ErrorCode.CHAPTER_NO_TAKEN);
        }
    }

    @Transactional(readOnly = true)
    public ChapterEntity requireById(String chapterId) {
        return chapterRepository.findById(chapterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHAPTER_NOT_FOUND));
    }

    /**
     * 读章节的入口，带可见性判定（Q-53）。
     *
     * 看不到时返回 **404 而不是 403**——与剧本一致：403 等于承认"这东西存在"。
     */
    @Transactional(readOnly = true)
    public ChapterEntity requireVisibleBy(String chapterId, String viewerId) {
        ChapterEntity chapter = requireById(chapterId);
        ScenarioEntity scenario = scenarioService.requireById(chapter.getScenarioId());

        if (scenario.getCreatorId().equals(viewerId)) {
            return chapter;   // 拥有者看得到自己剧本下的全部章节
        }
        boolean scenarioVisible = ContentStatuses.SCENARIO_PUBLISHED.equals(scenario.getStatus());
        boolean chapterVisible = ContentStatuses.CHAPTER_PUBLISHED.equals(chapter.getStatus());
        if (!scenarioVisible || !chapterVisible) {
            throw new BizException(ErrorCode.CHAPTER_NOT_FOUND);
        }
        return chapter;
    }

    /** 列表：拥有者拿到全部；其他人只拿到**已发布**的那些（Q-53）。 */
    @Transactional(readOnly = true)
    public List<ChapterEntity> listVisibleByScenario(String scenarioId, String viewerId) {
        // 剧本不可见就直接 404，而不是"空列表"——空列表会让人以为剧本是空的
        ScenarioEntity scenario = scenarioService.requireVisibleBy(scenarioId, viewerId);
        List<ChapterEntity> all = chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenarioId);

        if (scenario.getCreatorId().equals(viewerId)) {
            return all;
        }
        return all.stream()
                .filter(c -> ContentStatuses.CHAPTER_PUBLISHED.equals(c.getStatus()))
                .toList();
    }

    @Transactional
    public ChapterEntity update(String chapterId, String userId, String name, String content) {
        ChapterEntity chapter = requireById(chapterId);
        scenarioService.requireOwnedBy(chapter.getScenarioId(), userId);
        if (content != null) {
            assertContentWithinLimit(content);
            chapter.setChapterContent(content);
        }
        if (name != null && !name.isBlank()) {
            chapter.setChapterName(name);
        }
        chapter.setUpdatedAt(LocalDateTime.now());
        return chapter;
    }

    // ---------- 状态流转（Q-52：可回退，章节只有两态）----------

    @Transactional
    public ChapterEntity publish(String chapterId, String userId) {
        return transit(chapterId, userId, ContentStatuses.CHAPTER_DRAFT,
                ContentStatuses.CHAPTER_PUBLISHED, "只有草稿能发布");
    }

    @Transactional
    public ChapterEntity unpublish(String chapterId, String userId) {
        return transit(chapterId, userId, ContentStatuses.CHAPTER_PUBLISHED,
                ContentStatuses.CHAPTER_DRAFT, "只有已发布的能撤回成草稿");
    }

    private ChapterEntity transit(String chapterId, String userId, String from, String to, String hint) {
        ChapterEntity chapter = requireById(chapterId);
        scenarioService.requireOwnedBy(chapter.getScenarioId(), userId);
        if (!from.equals(chapter.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "章节当前状态是 " + chapter.getStatus() + "，" + hint);
        }
        chapter.setStatus(to);
        chapter.setUpdatedAt(LocalDateTime.now());
        return chapter;
    }

    /**
     * 正文长度上限。
     *
     * **数据库那一层才是真防线**（列长度 20000，超长会被拦下而不是静默截断）；
     * 这里判一次只是为了给出人话的错误码，不是替代它。
     */
    private void assertContentWithinLimit(String content) {
        if (content != null && content.length() > ChapterEntity.MAX_CONTENT_LENGTH) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "章节正文最长 " + ChapterEntity.MAX_CONTENT_LENGTH + " 字，当前 " + content.length() + " 字");
        }
    }
}
