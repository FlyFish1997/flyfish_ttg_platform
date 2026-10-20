package com.flyfish.prd.scenario;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 剧本。
 *
 * 本类落地的应用层校验（无外键 ⇒ 数据库一条都不拦）：
 * - **第 16 条**：只有店家（含管理员）能创建剧本——在 Controller 上用
 *   {@code Roles.SHOP_OR_ADMIN} 挡住，服务层再兜一层创建人必填；
 * - **第 8 条**：`creator_id` 必须真实存在——**由服务端按当前登录用户填**，不从请求体收，
 *   从根上就没有"传一个不存在的用户"这条路。
 *
 * 状态机与可见性都是**明确口径**（Q-52、Q-53）：
 *
 * ```
 * 可见性：拥有者看得到全部；其他人只看得到「已发布」
 * 状态：  草稿 ←→ 已发布 ←→ 已归档      （可回退，Q-52）
 * ```
 */
@Service
public class ScenarioService {

    private final ScenarioRepository repository;
    private final UserService userService;
    /**
     * 发布前置要看章节状态（批次 27 / D43-①，契约 §34.2 第 1 行）。
     * **注入仓储而不是 {@link ChapterService}**：后者已经依赖本类，反过来直接成环。
     */
    private final ChapterRepository chapterRepository;

    public ScenarioService(ScenarioRepository repository, UserService userService,
                           ChapterRepository chapterRepository) {
        this.repository = repository;
        this.userService = userService;
        this.chapterRepository = chapterRepository;
    }

    @Transactional
    public ScenarioEntity create(String name, String summary, String creatorId) {
        // 引用存在性：创建人必须是真实用户（校验第 8 条）
        userService.requireById(creatorId);

        ScenarioEntity scenario = new ScenarioEntity();
        scenario.setScenarioId(UserService.newId());
        scenario.setScenarioName(name);
        scenario.setScenarioSummary(summary);
        scenario.setCreatorId(creatorId);
        scenario.setStatus(ContentStatuses.SCENARIO_DRAFT);
        LocalDateTime now = LocalDateTime.now();
        scenario.setCreatedAt(now);
        scenario.setUpdatedAt(now);
        return repository.save(scenario);
    }

    @Transactional(readOnly = true)
    public ScenarioEntity requireById(String scenarioId) {
        return repository.findById(scenarioId)
                .orElseThrow(() -> new BizException(ErrorCode.SCENARIO_NOT_FOUND));
    }

    /**
     * 取出来并断言「当前用户看得到」——**读接口的入口**。
     *
     * 可见性口径（Q-53）：拥有者看得到全部，其他人**只看得到已发布**。
     * 看不到时返回 **404 而不是 403**：403 等于承认"这东西存在"，
     * 对一个还没发布的草稿来说，那本身就是不该泄露的信息。
     */
    @Transactional(readOnly = true)
    public ScenarioEntity requireVisibleBy(String scenarioId, String viewerId) {
        ScenarioEntity scenario = requireById(scenarioId);
        if (!isVisibleTo(scenario, viewerId)) {
            throw new BizException(ErrorCode.SCENARIO_NOT_FOUND);
        }
        return scenario;
    }

    /** 拥有者，或者内容已发布。 */
    public static boolean isVisibleTo(ScenarioEntity scenario, String viewerId) {
        return scenario.getCreatorId().equals(viewerId)
                || ContentStatuses.SCENARIO_PUBLISHED.equals(scenario.getStatus());
    }

    /** 取出来并断言「当前用户是创建者」——**写接口的入口**，避免各处各写一遍判定。 */
    @Transactional(readOnly = true)
    public ScenarioEntity requireOwnedBy(String scenarioId, String userId) {
        ScenarioEntity scenario = requireById(scenarioId);
        assertOwnedBy(scenario, userId);
        return scenario;
    }

    private void assertOwnedBy(ScenarioEntity scenario, String userId) {
        if (!scenario.getCreatorId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
    }

    @Transactional
    public ScenarioEntity update(String scenarioId, String userId, String name, String summary) {
        ScenarioEntity scenario = requireOwnedBy(scenarioId, userId);
        if (name != null && !name.isBlank()) {
            scenario.setScenarioName(name);
        }
        if (summary != null) {
            scenario.setScenarioSummary(summary);
        }
        scenario.setUpdatedAt(LocalDateTime.now());
        return scenario;
    }

    // ---------- 状态流转（Q-52：可回退）----------
    //
    // 状态图：草稿 ←→ 已发布 ←→ 已归档
    // 每一对相邻状态之间都可以双向走。**「草稿 ↔ 已归档」之间没有直接通道**——
    // 要走就先发布再归档（回退同理）。这是对"可回退"最直接的一种读法。

    @Transactional
    public ScenarioEntity publish(String scenarioId, String userId) {
        return transit(scenarioId, userId, ContentStatuses.SCENARIO_DRAFT,
                ContentStatuses.SCENARIO_PUBLISHED, "只有草稿能发布");
    }

    @Transactional
    public ScenarioEntity unpublish(String scenarioId, String userId) {
        return transit(scenarioId, userId, ContentStatuses.SCENARIO_PUBLISHED,
                ContentStatuses.SCENARIO_DRAFT, "只有已发布的能撤回成草稿");
    }

    @Transactional
    public ScenarioEntity archive(String scenarioId, String userId) {
        return transit(scenarioId, userId, ContentStatuses.SCENARIO_PUBLISHED,
                ContentStatuses.SCENARIO_ARCHIVED, "只有已发布的能归档");
    }

    @Transactional
    public ScenarioEntity unarchive(String scenarioId, String userId) {
        return transit(scenarioId, userId, ContentStatuses.SCENARIO_ARCHIVED,
                ContentStatuses.SCENARIO_PUBLISHED, "只有已归档的能恢复");
    }

    /** 出版/回退/归档共用的一段：权限 → 前置状态 → 发布前置检查 → 落状态。 */
    private ScenarioEntity transit(String scenarioId, String userId, String from, String to, String hint) {
        ScenarioEntity scenario = requireOwnedBy(scenarioId, userId);
        if (!from.equals(scenario.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "剧本当前状态是 " + scenario.getStatus() + "，" + hint);
        }
        if (ContentStatuses.SCENARIO_PUBLISHED.equals(to)) {
            assertPublishable(scenario);
        }
        scenario.setStatus(to);
        scenario.setUpdatedAt(LocalDateTime.now());
        return scenario;
    }

    @Transactional(readOnly = true)
    public List<ScenarioEntity> listMine(String userId) {
        return repository.findByCreatorIdOrderByCreatedAtDesc(userId);
    }

    /**
     * 发布（含"从已归档恢复"）前的额外前置检查（批次 27 / D43-①，契约 §34.2 第 1 行）。
     *
     * 口径（Q-43 的答案）：该剧本下**所有章节**必须 `CHAPTER_STATUS = PUBLISHED`，
     * 否则 `40930`（`SCENARIO_CHAPTERS_NOT_PUBLISHED`）。**零章节视为通过**（空真）——
     * 规则约束的是"不能带着未发布章节发布"，不是"必须有章节才能发布"。
     *
     * 只看章节自身的状态，不看正文/序号；**发布后新增的草稿章节不拦**
     * （效力边界①：口径只约束发布动作，见契约 §34.7）。
     */
    private void assertPublishable(ScenarioEntity scenario) {
        List<ChapterEntity> chapters =
                chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenario.getScenarioId());
        for (ChapterEntity chapter : chapters) {
            if (!ContentStatuses.CHAPTER_PUBLISHED.equals(chapter.getStatus())) {
                throw new BizException(ErrorCode.SCENARIO_CHAPTERS_NOT_PUBLISHED);
            }
        }
    }
}
