package com.flyfish.prd.shelf;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioRepository;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 剧本分享：作者把剧本授权给别的店家上架（{@code T_SCENARIO_SHARE}）。
 *
 * **单向授权、即刻生效**——不需要接收方同意（与「转让」同一套风格）。
 *
 * 本类是两个应用层校验的落点：
 * - **第 4 条**：分享的 `from_user_id` 必须是**剧本作者**；
 * - **第 3 条**（判定部分）：店家能上架的剧本 = **自己创作的 ∪ 别人分享给他的**。
 */
@Service
public class ScenarioShareService {

    private final ScenarioShareRepository shareRepository;
    private final ScenarioRepository scenarioRepository;
    private final ScenarioService scenarioService;
    private final UserService userService;
    private final ShelfEntryCleanupService shelfEntryCleanupService;

    public ScenarioShareService(ScenarioShareRepository shareRepository,
                                ScenarioRepository scenarioRepository,
                                ScenarioService scenarioService,
                                UserService userService,
                                ShelfEntryCleanupService shelfEntryCleanupService) {
        this.shareRepository = shareRepository;
        this.scenarioRepository = scenarioRepository;
        this.scenarioService = scenarioService;
        this.userService = userService;
        this.shelfEntryCleanupService = shelfEntryCleanupService;
    }

    // ---------- 应用层校验第 3 条 ----------

    /**
     * **这个店家能上架这个剧本吗？**
     *
     * 自己创作的 → 能；否则要看有没有一条**有效的、且分享者就是剧本当前作者**的分享。
     */
    @Transactional(readOnly = true)
    public boolean canShelve(String shopId, ScenarioEntity scenario) {
        if (scenario.getCreatorId().equals(shopId)) {
            return true;
        }
        return effectiveShareTo(scenario, shopId).isPresent();
    }

    /**
     * 有效分享 = 状态为「有效」**且** `from_user_id` 等于剧本**当前**的作者。
     *
     * 后半句就是应用层校验第 4 条：**剧本转让给别人之后，旧作者给的分享自动失效**——
     * 授权是作者给的，作者换人了，旧授权不再代表新作者的意愿。
     * 这条判定放在**读取时**，所以它不依赖转让时有没有顺手清理数据。
     */
    private Optional<ScenarioShareEntity> effectiveShareTo(ScenarioEntity scenario, String toUserId) {
        return shareRepository.findByScenarioIdAndToUserId(scenario.getScenarioId(), toUserId)
                .filter(share -> ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus()))
                .filter(share -> share.getFromUserId().equals(scenario.getCreatorId()));
    }

    // ---------- 分享 ----------

    @Transactional
    public ScenarioShareEntity share(String scenarioId, String fromUserId, String toUserId) {
        ScenarioEntity scenario = scenarioService.requireById(scenarioId);

        // 校验第 4 条：只有剧本作者能分享（这里也顺带挡掉了"把别人的剧本分享出去"）
        if (!scenario.getCreatorId().equals(fromUserId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        if (fromUserId.equals(toUserId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能把剧本分享给自己");
        }
        userService.requireShopAccount(toUserId);

        LocalDateTime now = LocalDateTime.now();
        // upsert：唯一约束是 (scenario_id, to_user_id)，撤回之后再分享给同一个人**不能插新行**
        ScenarioShareEntity share = shareRepository.findByScenarioIdAndToUserId(scenarioId, toUserId)
                .orElseGet(() -> {
                    ScenarioShareEntity created = new ScenarioShareEntity();
                    created.setShareId(UserService.newId());
                    created.setScenarioId(scenarioId);
                    created.setToUserId(toUserId);
                    created.setCreatedAt(now);
                    return created;
                });
        share.setFromUserId(fromUserId);
        share.setStatus(ShelfStatuses.SHARE_ACTIVE);
        share.setUpdatedAt(now);
        return shareRepository.save(share);
    }

    /** 撤回分享。**只有剧本当前的作者**能撤回——授权是他给的。 */
    @Transactional
    public ScenarioShareEntity revoke(String scenarioId, String shareId, String userId) {
        ScenarioEntity scenario = scenarioService.requireById(scenarioId);
        ScenarioShareEntity share = shareRepository.findById(shareId)
                .orElseThrow(() -> new BizException(ErrorCode.SHARE_NOT_FOUND));
        // 分享记录必须属于这个剧本，否则 (scenarioId, shareId) 这组路径参数是矛盾的
        if (!share.getScenarioId().equals(scenarioId)) {
            throw new BizException(ErrorCode.SHARE_NOT_FOUND);
        }
        if (!scenario.getCreatorId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        share.setStatus(ShelfStatuses.SHARE_REVOKED);
        share.setUpdatedAt(LocalDateTime.now());
        // 批次 27（契约 §34.2 第 3 行 / D43-④）：撤回授权后**同一事务内**把接收方所有书架上
        // 该剧本的已上架条目自动下架。放在权限 / 存在性判定之后（§34.2 判序），
        // 判定失败时不会改到任何书架数据。
        shelfEntryCleanupService.unshelveOnAllShelvesOf(scenarioId, share.getToUserId());
        return share;
    }

    /** 某个剧本的分享列表。只有作者能看。 */
    @Transactional(readOnly = true)
    public List<ScenarioShareEntity> listByScenario(String scenarioId, String userId) {
        ScenarioEntity scenario = scenarioService.requireById(scenarioId);
        if (!scenario.getCreatorId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return shareRepository.findByScenarioIdOrderByCreatedAtAsc(scenarioId);
    }

    /**
     * 别人分享给我的、**且分享者仍是当前作者**的有效分享（校验第 3 条的「别人分享给他的」那一半）。
     *
     * 注意这里**不过滤剧本状态**——能不能上架还要过校验第 15 条（必须已发布），
     * 那是 {@code BookshelfService.shelve} 的事。本方法只回答"有没有拿到授权"。
     */
    @Transactional(readOnly = true)
    public List<ScenarioShareEntity> listEffectiveSharedToMe(String userId) {
        return shareRepository.findByToUserIdOrderByCreatedAtDesc(userId).stream()
                .filter(share -> ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus()))
                .filter(share -> scenarioRepository.findById(share.getScenarioId())
                        .map(scenario -> scenario.getCreatorId().equals(share.getFromUserId()))
                        .orElse(false))
                .toList();
    }

    /**
     * 同上，但带上剧本名给前端用。
     *
     * ⚠️ 比 {@link #listEffectiveSharedToMe} 多查一次剧本（为了拿名字）——授权列表通常很短，
     * 先换可读性。真变多再改成一次批量取。
     */
    @Transactional(readOnly = true)
    public List<ShelfDtos.SharedToMeView> listSharedToMeViews(String userId) {
        return listEffectiveSharedToMe(userId).stream()
                .map(share -> new ShelfDtos.SharedToMeView(
                        share.getShareId(),
                        share.getScenarioId(),
                        scenarioRepository.findById(share.getScenarioId())
                                .map(ScenarioEntity::getScenarioName).orElse(null),
                        share.getFromUserId(),
                        share.getStatus()))
                .toList();
    }

    /**
     * 把某个剧本上还「有效」的分享全部作废。**转让剧本时调用。**
     *
     * ⚠️ 这段是**数据卫生，不是拦截**——真正的拦截在上面 {@link #effectiveShareTo} 的读取时判定里。
     * 也就是说：**就算删掉这个方法，权限测试也照样全绿**。
     * 所以它必须靠「查库断言」来验，靠权限测试是照不到的。
     * （同理：删掉它不会让任何人多拿到授权，只会让分享列表里留着一堆显示"有效"却没用的记录。）
     */
    @Transactional
    public int revokeAllForScenario(String scenarioId) {
        int revoked = 0;
        for (ScenarioShareEntity share : shareRepository.findByScenarioIdOrderByCreatedAtAsc(scenarioId)) {
            if (ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus())) {
                share.setStatus(ShelfStatuses.SHARE_REVOKED);
                share.setUpdatedAt(LocalDateTime.now());
                revoked++;
            }
        }
        return revoked;
    }
}
