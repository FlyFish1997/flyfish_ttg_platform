package com.flyfish.prd.worldview;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/**
 * 世界观（D31，契约 §42.4）。
 *
 * 本类落地的口径：
 * - **可见性**（§42.4.8）：详情 / 列表只对创建者或**被有效授权者**开口；
 *   他人一律 {@code 40425}（不泄露存在性）。
 * - **有效授权在读取时判定**（§42.4.5）：`T_WORLDVIEW_SHARE.status = ACTIVE` **且**
 *   `from_user_id = 世界观当前 creator_id`。所以转让之后旧授权自动失效——不依赖转让时
 *   有没有顺手把行置 REVOKED（那是数据卫生，不是拦截）。
 * - **授权 / 转让目标必须是同组店家**（§42.4.5 / §42.4.7）：`user_type = SHOP`，且两侧
 *   `group_id` 非空且相等；管理员无组 ⇒ 不接转让、不能作为授权目标。不满足一律 `40000`。
 * - **停用只拦新挂载**（§42.4.6）：本类只负责状态位；「新挂载」的拦截在
 *   {@link #requireMountable}，已有挂载关系的剧本发布 / 读取 / 快照不经过这里。
 */
@Service
public class WorldviewService {

    private final WorldviewRepository worldviewRepository;
    private final WorldviewShareRepository shareRepository;
    private final UserRepository userRepository;

    public WorldviewService(WorldviewRepository worldviewRepository,
                            WorldviewShareRepository shareRepository,
                            UserRepository userRepository) {
        this.worldviewRepository = worldviewRepository;
        this.shareRepository = shareRepository;
        this.userRepository = userRepository;
    }

    // ---------- 创建与编辑（§42.4.1）----------

    /**
     * 建世界观。`creatorId` 由 Controller 按当前登录用户填，绝不从请求体收；
     * 状态固定从启用起步（停用只能是后续动作）。
     *
     * ⚠️ （契约 §3.2）起这是**保留的旧重载**：封面走 4 参那个。留着它是为了让
     * 既有调用点（脚本 / 将来的演示数据）一处都不用改——「不传封面」与「传 null 封面」是同一件事。
     */
    @Transactional
    public WorldviewEntity create(String creatorId, String worldviewTitle, String worldviewContent) {
        return create(creatorId, worldviewTitle, worldviewContent, null);
    }

    /**
     * 建世界观的**完整入口**（契约 §3.2 新增 `coverUrl`）。
     *
     * `coverUrl` 为 `null` / 空白 = 用默认封面——**不在这里补默认图地址**：
     * 列里只存「用户填了什么」，生效值由读侧 {@code DefaultAssets} 换算（与剧本封面同一条道理）。
     */
    @Transactional
    public WorldviewEntity create(String creatorId, String worldviewTitle, String worldviewContent,
                                  String coverUrl) {
        WorldviewEntity worldview = new WorldviewEntity();
        worldview.setWorldviewId(UserService.newId());
        worldview.setWorldviewTitle(requireTitle(worldviewTitle));
        // 正文可空；空串按空存（§42.4.1）——不做 null / "" 的互相改写
        worldview.setWorldviewContent(worldviewContent);
        worldview.setCoverUrl(coverUrl);
        worldview.setCreatorId(creatorId);
        worldview.setStatus(WorldviewStatuses.WORLDVIEW_ENABLED);
        LocalDateTime now = LocalDateTime.now();
        worldview.setCreatedAt(now);
        worldview.setUpdatedAt(now);
        return worldviewRepository.save(worldview);
    }

    /**
     * 部分更新：只改标题 / 正文，不动状态与创建者；**停用也可编辑**（§42.3）。
     *
     * 契约 §63 起这是**保留的旧重载**（封面走 5 参那个），理由同 {@link #create}。
     */
    @Transactional
    public WorldviewEntity update(String worldviewId, String userId,
                                  String worldviewTitle, String worldviewContent) {
        return update(worldviewId, userId, worldviewTitle, worldviewContent, null);
    }

    /**
     * 部分更新（契约 §3.2 新增 `coverUrl`）。
     *
     * 封面口径：**`null` = 不改**（与其它字段同一条「只改非空项」习惯）；传空串是**有意义的业务值**
     * ——「清掉自定义封面、回到默认图」，所以不把空串当"没传"折掉。
     */
    @Transactional
    public WorldviewEntity update(String worldviewId, String userId,
                                  String worldviewTitle, String worldviewContent, String coverUrl) {
        WorldviewEntity worldview = requireById(worldviewId);
        assertCreator(worldview, userId);

        boolean changed = false;
        if (worldviewTitle != null) {
            worldview.setWorldviewTitle(requireTitle(worldviewTitle));
            changed = true;
        }
        if (worldviewContent != null) {
            worldview.setWorldviewContent(worldviewContent);
            changed = true;
        }
        if (coverUrl != null) {
            worldview.setCoverUrl(coverUrl);
            changed = true;
        }
        if (changed) {
            worldview.setUpdatedAt(LocalDateTime.now());
        }
        return worldview;
    }

    // ---------- 启停（§42.4.6，幂等）----------

    @Transactional
    public WorldviewEntity enable(String worldviewId, String userId) {
        return setStatus(worldviewId, userId, WorldviewStatuses.WORLDVIEW_ENABLED);
    }

    @Transactional
    public WorldviewEntity disable(String worldviewId, String userId) {
        return setStatus(worldviewId, userId, WorldviewStatuses.WORLDVIEW_DISABLED);
    }

    /** 已是目标状态就**不写库**（幂等）；停用不影响任何已挂剧本。 */
    private WorldviewEntity setStatus(String worldviewId, String userId, String status) {
        WorldviewEntity worldview = requireById(worldviewId);
        assertCreator(worldview, userId);
        if (!status.equals(worldview.getStatus())) {
            worldview.setStatus(status);
            worldview.setUpdatedAt(LocalDateTime.now());
        }
        return worldview;
    }

    // ---------- 读 ----------

    @Transactional(readOnly = true)
    public WorldviewEntity requireById(String worldviewId) {
        return worldviewRepository.findById(worldviewId)
                .orElseThrow(() -> new BizException(ErrorCode.WORLDVIEW_NOT_FOUND));
    }

    /**
     * 详情入口：创建者或被有效授权者可见；**其它人 → `40425`**（不泄露存在性，§42.4.8）。
     */
    @Transactional(readOnly = true)
    public WorldviewEntity requireVisibleBy(String worldviewId, String viewerId) {
        WorldviewEntity worldview = requireById(worldviewId);
        if (!canRead(worldview, viewerId)) {
            throw new BizException(ErrorCode.WORLDVIEW_NOT_FOUND);
        }
        return worldview;
    }

    /** 创建者，或持有一条**有效**授权（状态有效且授权者 = 当前创建者）。 */
    public boolean canRead(WorldviewEntity worldview, String userId) {
        return worldview.getCreatorId().equals(userId)
                || effectiveShare(worldview, userId).isPresent();
    }

    /**
     * 有效授权 = 状态为有效 **且** `from_user_id` = 世界观**当前** `creator_id`（§42.4.5）。
     *
     * 后半句就是「转让之后旧授权自动失效」：授权是创建者给的，创建者换人了，旧授权不再代表
     * 新创建者的意愿。判定放在读取时，所以它不依赖转让时有没有清理数据。
     */
    public Optional<WorldviewShareEntity> effectiveShare(WorldviewEntity worldview, String toUserId) {
        return shareRepository.findByWorldviewIdAndToUserId(worldview.getWorldviewId(), toUserId)
                .filter(share -> WorldviewStatuses.SHARE_ACTIVE.equals(share.getStatus()))
                .filter(share -> share.getFromUserId().equals(worldview.getCreatorId()));
    }

    /** **我创建的**（含停用，§42.3）。 */
    @Transactional(readOnly = true)
    public List<WorldviewEntity> listMine(String creatorId) {
        return worldviewRepository.findByCreatorIdOrderByCreatedAtDesc(creatorId);
    }

    /**
     * **授权给我的**：只留有效授权（状态有效且授权者 = 当前创建者）；含停用——
     * 契约只要求「有效授权」，停用与否由 {@link #listAttachable} 再筛。
     */
    @Transactional(readOnly = true)
    public List<WorldviewEntity> listSharedToMe(String userId) {
        List<WorldviewEntity> result = new ArrayList<>();
        for (WorldviewShareEntity share : shareRepository.findByToUserIdOrderByCreatedAtDesc(userId)) {
            if (!WorldviewStatuses.SHARE_ACTIVE.equals(share.getStatus())) {
                continue;
            }
            WorldviewEntity worldview = worldviewRepository.findById(share.getWorldviewId()).orElse(null);
            if (worldview != null && worldview.getCreatorId().equals(share.getFromUserId())) {
                result.add(worldview);
            }
        }
        return result;
    }

    /**
     * **可挂载候选**：我创建的 ∪ 被有效授权的，**仅 `ENABLED`**（剧本表单下拉用，§42.3）。
     * 顺序：自己创建的在前（按创建时间倒序），被授权的在后（同样倒序），同一个只留一次。
     */
    @Transactional(readOnly = true)
    public List<WorldviewEntity> listAttachable(String userId) {
        LinkedHashMap<String, WorldviewEntity> byId = new LinkedHashMap<>();
        for (WorldviewEntity worldview : listMine(userId)) {
            if (WorldviewStatuses.WORLDVIEW_ENABLED.equals(worldview.getStatus())) {
                byId.putIfAbsent(worldview.getWorldviewId(), worldview);
            }
        }
        for (WorldviewEntity worldview : listSharedToMe(userId)) {
            if (WorldviewStatuses.WORLDVIEW_ENABLED.equals(worldview.getStatus())) {
                byId.putIfAbsent(worldview.getWorldviewId(), worldview);
            }
        }
        return new ArrayList<>(byId.values());
    }

    // ---------- AI 中心同步（创建者本人或管理员）----------

    /**
     * 世界观同步的服务层闸门：创建者本人（店家 / 管理员）可同步自己的世界观；
     * ADMIN 可同步任意世界观；其它店家一律 40302。世界观不存在仍按 40425 处理。
     */
    @Transactional(readOnly = true)
    public WorldviewEntity requireSyncable(String worldviewId, String operatorId) {
        WorldviewEntity worldview = requireById(worldviewId);
        if (worldview.getCreatorId().equals(operatorId)) {
            return worldview;
        }
        UserEntity operator = userRepository.findById(operatorId).orElse(null);
        if (operator != null && Roles.ADMIN.equals(operator.getUserType())) {
            return worldview;
        }
        throw new BizException(ErrorCode.NOT_OWNER, "只能同步自己创建的世界观");
    }

    /** 同步成功后只回写 AI 中心世界观 ID；内容未变，因此不推进内容版本时间 updatedAt。 */
    @Transactional
    public WorldviewEntity saveAiCenterWorldviewId(String worldviewId, String aiCenterWorldviewId) {
        WorldviewEntity worldview = requireById(worldviewId);
        worldview.setAiCenterWorldviewId(aiCenterWorldviewId);
        return worldviewRepository.save(worldview);
    }

    // ---------- 授权 / 撤回 / 转让（§42.4.5 / §42.4.7）----------

    /**
     * 授权给**同组店家**。重复提交**复用同一行**（唯一约束 `(worldview_id, to_user_id)`），
     * 并把它置回有效——幂等。
     */
    @Transactional
    public WorldviewShareEntity share(String worldviewId, String fromUserId, String toUserId) {
        WorldviewEntity worldview = requireById(worldviewId);
        assertCreator(worldview, fromUserId);
        assertSameGroupShopTarget(worldview, fromUserId, toUserId);

        LocalDateTime now = LocalDateTime.now();
        WorldviewShareEntity share = shareRepository
                .findByWorldviewIdAndToUserId(worldviewId, toUserId)
                .orElseGet(() -> {
                    WorldviewShareEntity created = new WorldviewShareEntity();
                    created.setShareId(UserService.newId());
                    created.setWorldviewId(worldviewId);
                    created.setToUserId(toUserId);
                    created.setCreatedAt(now);
                    return created;
                });
        share.setFromUserId(fromUserId);
        share.setStatus(WorldviewStatuses.SHARE_ACTIVE);
        share.setUpdatedAt(now);
        return shareRepository.save(share);
    }

    /** 该世界观的授权记录（**含已撤回**），只有创建者能看。 */
    @Transactional(readOnly = true)
    public List<WorldviewShareEntity> listShares(String worldviewId, String userId) {
        WorldviewEntity worldview = requireById(worldviewId);
        assertCreator(worldview, userId);
        return shareRepository.findByWorldviewIdOrderByCreatedAtAsc(worldviewId);
    }

    /**
     * 撤回。**幂等**；`shareId` 不属于这个世界观 → `40426`（路径参数矛盾，§42.3）。
     */
    @Transactional
    public WorldviewShareEntity revoke(String worldviewId, String shareId, String userId) {
        WorldviewEntity worldview = requireById(worldviewId);
        assertCreator(worldview, userId);

        WorldviewShareEntity share = shareRepository.findById(shareId)
                .filter(found -> found.getWorldviewId().equals(worldviewId))
                .orElseThrow(() -> new BizException(ErrorCode.WORLDVIEW_SHARE_NOT_FOUND));
        if (!WorldviewStatuses.SHARE_REVOKED.equals(share.getStatus())) {
            share.setStatus(WorldviewStatuses.SHARE_REVOKED);
            share.setUpdatedAt(LocalDateTime.now());
        }
        return share;
    }

    /**
     * 转让：仅创建者；目标必须是**同组店家**（管理员不接、自己也不行 → `40000`）。
     *
     * 转让后 `creator_id` 改为目标，并把旧的**有效**授权行顺手置 REVOKED。
     * ⚠️ 那段是**数据卫生、不是拦截**——真正的拦截在 {@link #effectiveShare} 的读取时判定里。
     */
    @Transactional
    public WorldviewEntity transfer(String worldviewId, String fromUserId, String toUserId) {
        WorldviewEntity worldview = requireById(worldviewId);
        assertCreator(worldview, fromUserId);
        assertSameGroupShopTarget(worldview, fromUserId, toUserId);

        LocalDateTime now = LocalDateTime.now();
        worldview.setCreatorId(toUserId);
        worldview.setUpdatedAt(now);

        for (WorldviewShareEntity share : shareRepository.findByWorldviewIdOrderByCreatedAtAsc(worldviewId)) {
            if (WorldviewStatuses.SHARE_ACTIVE.equals(share.getStatus())) {
                share.setStatus(WorldviewStatuses.SHARE_REVOKED);
                share.setUpdatedAt(now);
            }
        }
        return worldview;
    }

    // ---------- 剧本侧「挂载」的校验（§42.4.2）----------

    /**
     * **新挂载 / 换挂**的校验，判定顺序就是契约 §42.4.2 的顺序（剧本归属与冻结在调用方先判）：
     * 世界观存在 → `40425`；**`ENABLED`** → `40939`；创建者或有效授权 → `40306`。
     *
     * 停用只在这里拦；已挂剧本的发布 / 读取 / 快照都不经过本方法（§42.4.6）。
     */
    @Transactional(readOnly = true)
    public WorldviewEntity requireMountable(String worldviewId, String userId) {
        WorldviewEntity worldview = requireById(worldviewId);
        if (!WorldviewStatuses.WORLDVIEW_ENABLED.equals(worldview.getStatus())) {
            throw new BizException(ErrorCode.WORLDVIEW_DISABLED);
        }
        if (!canRead(worldview, userId)) {
            throw new BizException(ErrorCode.WORLDVIEW_NOT_AUTHORIZED);
        }
        return worldview;
    }

    // ---------- 辅助 ----------

    /** 「不是创建者」的写操作 → `40302`（§42.3 权限口径）。 */
    private void assertCreator(WorldviewEntity worldview, String userId) {
        if (!worldview.getCreatorId().equals(userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
    }

    /** 标题：去首尾空白后非空；落库存去空白后的值（§42.4.1）。 */
    private String requireTitle(String title) {
        if (title == null || title.trim().isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "worldviewTitle 必填");
        }
        return title.trim();
    }

    /**
     * 授权 / 转让目标校验（§42.4.5 / §42.4.7）：
     * `user_type = SHOP` 且与创建者 `group_id` **相同且非空**；自己也不行。
     * 两侧 NULL **不是**同组（沿应用层校验第 43 条口径）⇒ 管理员既不能发起（无组），也不能作为目标。
     */
    private void assertSameGroupShopTarget(WorldviewEntity worldview, String fromUserId, String toUserId) {
        if (toUserId == null || toUserId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "toUserId 必填");
        }
        if (fromUserId.equals(toUserId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能授权 / 转让给自己");
        }
        UserEntity creator = userRepository.findById(worldview.getCreatorId())
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, " worldview 创建者不存在"));
        UserEntity target = userRepository.findById(toUserId)
                .orElseThrow(() -> new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是同组店家"));
        if (!Roles.SHOP.equals(target.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是店家");
        }
        String creatorGroup = creator.getGroupId();
        String targetGroup = target.getGroupId();
        if (creatorGroup == null || targetGroup == null || !creatorGroup.equals(targetGroup)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标店家必须与创建者在同一个店家组");
        }
    }
}
