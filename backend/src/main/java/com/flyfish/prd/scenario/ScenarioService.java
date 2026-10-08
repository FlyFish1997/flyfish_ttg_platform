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
 * 本类落地的两条应用层校验（无外键 ⇒ 数据库一条都不拦）：
 * - **第 16 条**：只有店家（含管理员）能创建剧本——在 Controller 上用
 *   {@code Roles.SHOP_OR_ADMIN} 挡住，服务层再兜一层创建人必填；
 * - **第 8 条**：`creator_id` 必须真实存在——**由服务端按当前登录用户填**，不从请求体收，
 *   从根上就没有"传一个不存在的用户"这条路。
 */
@Service
public class ScenarioService {

    private final ScenarioRepository repository;
    private final UserService userService;

    public ScenarioService(ScenarioRepository repository, UserService userService) {
        this.repository = repository;
        this.userService = userService;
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

    /** 取出来并断言「当前用户是创建者」——改内容的统一入口，避免各处各写一遍判定。 */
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

    @Transactional
    public ScenarioEntity publish(String scenarioId, String userId) {
        ScenarioEntity scenario = requireOwnedBy(scenarioId, userId);
        assertTransitionAllowed(scenario, ContentStatuses.SCENARIO_DRAFT);
        assertPublishable(scenario);
        scenario.setStatus(ContentStatuses.SCENARIO_PUBLISHED);
        scenario.setUpdatedAt(LocalDateTime.now());
        return scenario;
    }

    @Transactional
    public ScenarioEntity archive(String scenarioId, String userId) {
        ScenarioEntity scenario = requireOwnedBy(scenarioId, userId);
        assertTransitionAllowed(scenario, ContentStatuses.SCENARIO_PUBLISHED);
        scenario.setStatus(ContentStatuses.SCENARIO_ARCHIVED);
        scenario.setUpdatedAt(LocalDateTime.now());
        return scenario;
    }

    @Transactional(readOnly = true)
    public List<ScenarioEntity> listMine(String userId) {
        return repository.findByCreatorIdOrderByCreatedAtDesc(userId);
    }

    // ---------- 状态流转 ----------

    /**
     * 只允许「草稿 → 已发布 → 已归档」单向流转，别的组合一律拒绝。
     *
     * ⚠️ 这套流转规则**是推断的**，不是已定口径（见 Q-52）。
     * 尤其「归档后能不能恢复成草稿」目前**明确不允许**——真要做请先补口径，
     * 改动点就是这里（外加 {@link #archive} 的前置状态）。
     */
    private void assertTransitionAllowed(ScenarioEntity scenario, String requiredFrom) {
        if (!requiredFrom.equals(scenario.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "剧本当前状态是 " + scenario.getStatus() + "，该操作要求 " + requiredFrom);
        }
    }

    /**
     * 发布前的额外前置检查。
     *
     * ❓ **目前是空的，这是有意的**：Q-43 还没答——「章节的已发布与剧本的已发布是什么关系？
     * 要不要全部章节发布才能发布剧本？」在它定下来之前，这里刻意不做任何章节检查。
     * 口径定下来后，**只改这一个方法**。
     */
    private void assertPublishable(ScenarioEntity scenario) {
        // 依赖 Q-43；未定之前不拦任何东西
    }
}
