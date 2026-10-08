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

    @Transactional(readOnly = true)
    public List<ChapterEntity> listByScenario(String scenarioId) {
        // 剧本不存在就 404，而不是"空列表"——空列表会让调用方以为剧本是空的（校验第 8 条）
        scenarioService.requireById(scenarioId);
        return chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenarioId);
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

    @Transactional
    public ChapterEntity publish(String chapterId, String userId) {
        ChapterEntity chapter = requireById(chapterId);
        scenarioService.requireOwnedBy(chapter.getScenarioId(), userId);

        if (!ContentStatuses.CHAPTER_DRAFT.equals(chapter.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "章节当前状态是 " + chapter.getStatus() + "，只有草稿能发布");
        }
        chapter.setStatus(ContentStatuses.CHAPTER_PUBLISHED);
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
