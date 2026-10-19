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
 * **归属判定分两种情况**（Q-55）：
 *
 * | 情况 | 谁是它的主人 |
 * |---|---|
 * | **已构成剧本**（`scenario_id` 有值） | **剧本的创建者**——章节是剧本的一部分，权威在剧本上 |
 * | **未构成剧本**（独立章节） | **章节自己的 `creator_id`** |
 *
 * 这条区分是「章节可以先于剧本创建」带来的：独立章节还没有剧本可依附，只能自己表达归属。
 *
 * 可见性（Q-53）：拥有者看得到全部；其他人**只能看到已发布的**。
 * 另外，构成剧本的章节还要求**剧本本身也可见**（剧本都看不到，它的章节更不该看到）。
 */
@Service
public class ChapterService {

    private final ChapterRepository chapterRepository;
    private final ScenarioService scenarioService;
    private final UserService userService;

    public ChapterService(ChapterRepository chapterRepository,
                          ScenarioService scenarioService,
                          UserService userService) {
        this.chapterRepository = chapterRepository;
        this.scenarioService = scenarioService;
        this.userService = userService;
    }

    // ---------- 创建 ----------

    /** 直接建在某个剧本下（剧本必须是自己建的），序号须在该剧本内唯一。 */
    @Transactional
    public ChapterEntity create(String scenarioId, String userId, int chapterNo, String name, String content) {
        scenarioService.requireOwnedBy(scenarioId, userId);
        assertContentWithinLimit(content);

        ChapterEntity chapter = newChapter(userId, name, content);
        chapter.setScenarioId(scenarioId);
        chapter.setChapterNo(chapterNo);

        return saveTranslatingDuplicateNo(chapter);
    }

    /**
     * 建**独立章节**（Q-55）：先于剧本存在，`scenario_id` 与 `chapter_no` 都为空。
     * 之后可以用 {@link #attach} 挂到某个剧本上。
     */
    @Transactional
    public ChapterEntity createStandalone(String userId, String name, String content) {
        assertContentWithinLimit(content);
        ChapterEntity chapter = newChapter(userId, name, content);
        // scenarioId / chapterNo 刻意留空——「未构成剧本」就是靠这两个空值表达的
        return chapterRepository.save(chapter);
    }

    private ChapterEntity newChapter(String creatorId, String name, String content) {
        ChapterEntity chapter = new ChapterEntity();
        chapter.setChapterId(UserService.newId());
        chapter.setChapterName(name);
        chapter.setChapterContent(content);
        chapter.setCreatorId(creatorId);
        chapter.setStatus(ContentStatuses.CHAPTER_DRAFT);
        LocalDateTime now = LocalDateTime.now();
        chapter.setCreatedAt(now);
        chapter.setUpdatedAt(now);
        return chapter;
    }

    /** saveAndFlush + 把唯一约束违例翻译成人话（并发下"先查后插"可能双双通过，唯一约束才是最终防线）。 */
    private ChapterEntity saveTranslatingDuplicateNo(ChapterEntity chapter) {
        try {
            return chapterRepository.saveAndFlush(chapter);
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(ErrorCode.CHAPTER_NO_TAKEN);
        }
    }

    // ---------- 读 ----------

    @Transactional(readOnly = true)
    public ChapterEntity requireById(String chapterId) {
        return chapterRepository.findById(chapterId)
                .orElseThrow(() -> new BizException(ErrorCode.CHAPTER_NOT_FOUND));
    }

    /** 章节归属人：构成剧本时看剧本的创建者，独立章节看自己的 creator_id。 */
    @Transactional(readOnly = true)
    public String ownerOf(ChapterEntity chapter) {
        return chapter.getScenarioId() == null
                ? chapter.getCreatorId()
                : scenarioService.requireById(chapter.getScenarioId()).getCreatorId();
    }

    @Transactional(readOnly = true)
    public ChapterEntity requireOwnedBy(String chapterId, String userId) {
        ChapterEntity chapter = requireById(chapterId);
        if (!ownerOf(chapter).equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return chapter;
    }

    /**
     * 读章节的入口，带可见性判定（Q-53）。看不到时返回 **404 而不是 403**——
     * 403 等于承认"这东西存在"。
     */
    @Transactional(readOnly = true)
    public ChapterEntity requireVisibleBy(String chapterId, String viewerId) {
        ChapterEntity chapter = requireById(chapterId);
        if (!isVisibleTo(chapter, viewerId)) {
            throw new BizException(ErrorCode.CHAPTER_NOT_FOUND);
        }
        return chapter;
    }

    private boolean isVisibleTo(ChapterEntity chapter, String viewerId) {
        if (ownerOf(chapter).equals(viewerId)) {
            return true;
        }
        if (!ContentStatuses.CHAPTER_PUBLISHED.equals(chapter.getStatus())) {
            return false;
        }
        // 独立章节没有剧本要过；构成剧本的，剧本本身也得是可见的
        if (chapter.getScenarioId() == null) {
            return true;
        }
        return ContentStatuses.SCENARIO_PUBLISHED.equals(
                scenarioService.requireById(chapter.getScenarioId()).getStatus());
    }

    /** 某个剧本下的章节列表：拥有者拿到全部，其他人只拿到已发布的。 */
    @Transactional(readOnly = true)
    public List<ChapterEntity> listVisibleByScenario(String scenarioId, String viewerId) {
        ScenarioEntity scenario = scenarioService.requireVisibleBy(scenarioId, viewerId);
        List<ChapterEntity> all = chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenarioId);

        if (scenario.getCreatorId().equals(viewerId)) {
            return all;
        }
        return all.stream()
                .filter(c -> ContentStatuses.CHAPTER_PUBLISHED.equals(c.getStatus()))
                .toList();
    }

    /** 我创建的、**还没被任何剧本使用**的独立章节（Q-55）。 */
    @Transactional(readOnly = true)
    public List<ChapterEntity> listMyStandalone(String userId) {
        return chapterRepository.findByScenarioIdIsNullAndCreatorIdOrderByUpdatedAtDesc(userId);
    }

    // ---------- 写 ----------

    @Transactional
    public ChapterEntity update(String chapterId, String userId, String name, String content) {
        ChapterEntity chapter = requireOwnedBy(chapterId, userId);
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

    // ---------- 挂载 / 摘除（Q-55 / Q-56）----------

    /**
     * 把**独立章节**挂到某个剧本上（Q-55）：设置 `scenario_id` 与 `chapter_no`。
     *
     * 两道前提：这一章还没被任何剧本使用；目标剧本必须是自己的（不能往别人的剧本里塞章节）。
     * 挂上去之后，它的归属就从"自己"变成"剧本的创建者"了——因为 {@link #ownerOf} 的分支变了。
     */
    @Transactional
    public ChapterEntity attach(String chapterId, String userId, String scenarioId, int chapterNo) {
        ChapterEntity chapter = requireOwnedBy(chapterId, userId);
        if (chapter.getScenarioId() != null) {
            throw new BizException(ErrorCode.CONFLICT, "这一章已经属于某个剧本了，不能重复挂载");
        }
        scenarioService.requireOwnedBy(scenarioId, userId);

        chapter.setScenarioId(scenarioId);
        chapter.setChapterNo(chapterNo);
        chapter.setUpdatedAt(LocalDateTime.now());
        return saveTranslatingDuplicateNo(chapter);
    }

    /**
     * 把已挂载的章节**摘下来**，变回独立章节（Q-56 / Q-57）：`scenario_id` 与 `chapter_no` 一起置空。
     *
     * **批次 23（D37，契约 §30.3）改了两处**：
     * 1. 前置：**所属剧本状态为「已发布」或「已归档」→ `40902`**（Q-57）。只看**剧本**状态，
     *    不看章节自身状态——判据是「剧本已经在被别人开团/上架了」，与这一章是不是草稿无关。
     *    批次 24 收尾（2026-10-19 用户拍板）把「已归档」也纳入：归档只是内容管理侧的状态，
     *    已开团场次的「进度章节归属」照样会被摘走一层。⇒ **摘章节只对草稿剧本生效**。
     * 2. 摘除成功后，同剧本其余章节按原 `chapter_no` 升序**重排为连续 1..n**：
     *    只改 `chapter_no`，章节 id / 内容 / 归属 / 状态都不动；不留单独记录（操作痕迹看
     *    被摘那一章的 `updated_at`）。不重排的话，摘走中间章会留下 `1, 3, 4` 这样的空洞，
     *    而下一次 attach 又要避开这些号，序号空间会越来越碎。
     *    **重排只发生在草稿剧本这一侧**——上面那道前置已经保证非草稿的剧本走不到这里。
     *
     * 重排必须规避 `uq_t_chapter_scenario_no` 唯一索引：直接把 `3` 改成 `2` 时，`2` 可能还
     * 被未处理的章节占着。做法是**同一事务里两段 flush**——先把同剧本剩余章节的 `chapter_no`
     * 全部置空并 flush（NULL 在唯一索引里互不冲突），再赋最终值 `1..n` 并 flush；
     * 中间态只在事务内可见，不会漏给别的读请求。
     *
     * 摘除**不改变归属人**：已挂载章节的主人本来就是剧本的创建者，而它的 `creator_id`
     * 在转让剧本时也一并更新过，所以摘下来之后主人还是同一个。
     */
    @Transactional
    public ChapterEntity detach(String chapterId, String userId) {
        ChapterEntity chapter = requireOwnedBy(chapterId, userId);
        if (chapter.getScenarioId() == null) {
            throw new BizException(ErrorCode.CONFLICT, "这一章本来就是独立章节，没有被任何剧本使用");
        }
        String scenarioId = chapter.getScenarioId();

        // Q-57：已发布 / 已归档的剧本不允许摘章节（只看剧本状态；不新增错误码，复用 40902）
        String scenarioStatus = scenarioService.requireById(scenarioId).getStatus();
        if (ContentStatuses.SCENARIO_PUBLISHED.equals(scenarioStatus)
                || ContentStatuses.SCENARIO_ARCHIVED.equals(scenarioStatus)) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "所属剧本已发布或已归档，不能摘章节——会破坏已开团场次的进度章节归属");
        }

        chapter.setScenarioId(null);
        chapter.setChapterNo(null);
        chapter.setUpdatedAt(LocalDateTime.now());
        chapterRepository.flush();

        // 剩余章节按**原**序号升序读出（顺序就是重排后的顺序）
        List<ChapterEntity> remaining = chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenarioId);
        // 第一段 flush：全部先置空，腾出所有序号位（NULL 在唯一索引里互不冲突）
        for (ChapterEntity sibling : remaining) {
            sibling.setChapterNo(null);
        }
        chapterRepository.flush();
        // 第二段 flush：赋最终值 1..n，此时目标序号全部空闲，唯一索引不会撞
        for (int i = 0; i < remaining.size(); i++) {
            remaining.get(i).setChapterNo(i + 1);
        }
        chapterRepository.flush();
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
        ChapterEntity chapter = requireOwnedBy(chapterId, userId);
        if (!from.equals(chapter.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "章节当前状态是 " + chapter.getStatus() + "，" + hint);
        }
        chapter.setStatus(to);
        chapter.setUpdatedAt(LocalDateTime.now());
        return chapter;
    }

    // ---------- 转让 ----------

    /**
     * 单独转让**独立章节**（Q-51 / Q-55）。
     *
     * **已构成剧本的章节不能单独转让**——那种情况请转让整个剧本（见 {@link ContentTransferService}），
     * 否则会出现「章节归 A、它的剧本归 B」这种自相矛盾。
     */
    @Transactional
    public ChapterEntity transferStandalone(String chapterId, String fromUserId, String toUserId) {
        ChapterEntity chapter = requireOwnedBy(chapterId, fromUserId);

        if (chapter.getScenarioId() != null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "这一章已经构成剧本，不能单独转让——请转让它所属的剧本");
        }
        if (!ContentStatuses.CHAPTER_PUBLISHED.equals(chapter.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "只有已发布的章节才能转让，当前状态是 " + chapter.getStatus());
        }
        userService.requireShopAccount(toUserId);

        chapter.setCreatorId(toUserId);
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
