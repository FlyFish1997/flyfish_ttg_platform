package com.flyfish.prd.ability;

import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shopgroup.ShopGroupRepository;
import com.flyfish.prd.shopgroup.ShopGroupStatuses;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.user.UserStatuses;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * **玩家视角的「这个定义我能不能用」判定**（接口契约 §68.4 的玩家两行 / 业务规则 §26 R5）。
 *
 * ## 为什么要单独一份，而不复用 {@code SkillService#list} / {@code TalentService#list}
 *
 * 那两个 `list` 是**维护页**的读口：它们按调用者角色（管理员 / 店家 / 玩家）给列表，
 * 店家那两行要额外包含「自己创建的」，而商城只关心玩家那一档。更要紧的是：商城要的是
 * 「给定一堆 id 判可见」，不是「给一页列表」——把定义模块的列表口径搬过来只为了判几条 id，
 * 会让两处对同一个 id 给出不同答案（一处按角色，一处按组）。
 *
 * 所以这里只实现**玩家**那一档，逐字照 §68.4：
 *
 * | 玩家 | 可见 |
 * |---|---|
 * | `group_id` 非空 | `creator_id is null` ∪ **本组店家创建的** |
 * | `group_id` 为空 | `creator_id is null` ∪ `group_id` 为空的店家创建的 |
 *
 * 「两侧都为空视为同组、只有一侧为空是不同组」这条项目口径（业务规则 §26 R3）在这里的形态是
 * **同组店家的 id 集合**：玩家 `group_id` 为 G 时取「G 的店家」、为空时取「无组店家」，
 * 定义创建者落在这个集合里就是「本组店家创建的」。这样不需要再写一遍组比较，
 * 也不会和 {@link AbilityGroupGate} 的同组判定分叉（那条是**授予**的事，这条是**可见**的事，
 * 两者判定材料不同：那边比两个账号的组，这边比创建者是否属于调用者那一撮店家）。
 *
 * ## 与「状态正常店家 / 组启用」的分层
 *
 * 本类只回答**可见范围**（§68.4），不看店家账号状态、不看组状态——那是商城**价格来源**的口径
 * （§68.7：本组状态正常的店家、组启用）。两层分开：可见范围决定「这个定义在不在你的世界里」，
 * 状态过滤决定「这世界里现在能不能买」。混成一层会让「组被停用」表现成「定义不可见」（404），
 * 而契约要的是「空商店」（200 + 空数组）。
 */
@Component
public class AbilityVisibility {

    private final UserService userService;
    private final UserRepository userRepository;
    private final ShopGroupRepository shopGroupRepository;

    public AbilityVisibility(UserService userService,
                            UserRepository userRepository,
                            ShopGroupRepository shopGroupRepository) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.shopGroupRepository = shopGroupRepository;
    }

    /** 取账号的 `group_id`（账号物理缺失按「无组」处理，与 {@link AbilityGroupGate} 同一条防御）。 */
    public String groupIdOf(String userId) {
        UserEntity user = userService.findByIdOrNull(userId);
        return user == null ? null : user.getGroupId();
    }

    /**
     * 定义对**玩家**是否可见（§68.4 玩家两行）。
     *
     * @param creatorId  定义的 `T_SKILL.creator_id` / `T_TALENT.creator_id`，可为 null（历史 / 管理员定义）
     * @param playerGroupId 玩家自己的 `group_id`，可为 null
     */
    public boolean isVisibleToPlayer(String creatorId, String playerGroupId) {
        if (creatorId == null || creatorId.isBlank()) {
            // 历史定义 / 列引入之前建的定义：对所有人可见（§68.4 第一列）
            return true;
        }
        if (adminIds().contains(creatorId)) {
            // **表外的一条必要补充**（与定义模块 `SkillService#visibleCreators` 逐字同一条）：
            // §68.4 的表只写了 `creator_id is null`，但管理员**现在**新建的定义归属是他自己的
            // `user_id`（§68.3：新建时创建者 = 调用者，管理员也照此）。而「管理员建的内容是平台官方
            // 内容、对所有人可用」是业务规则 §26 R3 的明文口径——若这里不认管理员账号的 id，
            // 管理员建的定义一旦被本组店家挂了价，商城就会把它藏起来（玩家明明该能买），
            // 与「官方内容」自相矛盾。
            return true;
        }
        return shopIdsOfGroup(playerGroupId).contains(creatorId);
    }

    /**
     * 某个组里的**全部店家** id（**任一状态**，供可见范围判定用）。
     *
     * 为什么含停用店家：可见范围是 §68.4 的口径，它没有对店家状态设条件；一家店被停用不等于
     * 它建过的定义突然变成"不该被看见"的历史垃圾——那些定义还在别家店的价上卖着。
     * 取「活跃店家」是另一件事，见 {@link #activeShopIdsOfGroup}。
     *
     * `groupId` 为 null 时取**无组店家**：无组不是通配符（业务规则 §26 R3 / 契约 §53.4 同一条口径），
     * 不能因为调用者没组就把全部店家算进来。
     */
    public List<String> shopIdsOfGroup(String groupId) {
        List<UserEntity> shops = groupId == null
                ? userRepository.findByUserTypeAndGroupIdIsNullOrderByCreatedAtDescUserIdAsc(Roles.SHOP)
                : userRepository.findByUserTypeAndGroupIdOrderByCreatedAtDescUserIdAsc(Roles.SHOP, groupId);
        return shops.stream().map(UserEntity::getUserId).toList();
    }

    /**
     * 某个组里**状态正常**的店家 id（商城价格来源的第一层过滤，§68.7）。
     *
     * 与 {@link #shopIdsOfGroup} 的区别只有状态：停用的店家不计入「本组可买」，
     * 但它的定义仍然算「本组店家创建的」（可见）。
     */
    public List<String> activeShopIdsOfGroup(String groupId) {
        if (groupId == null) {
            return List.of();
        }
        return userRepository.findByUserTypeAndGroupIdOrderByCreatedAtDescUserIdAsc(Roles.SHOP, groupId)
                .stream()
                .filter(shop -> UserStatuses.ACTIVE.equals(shop.getStatus()))
                .map(UserEntity::getUserId)
                .toList();
    }

    /**
     * 组是否**启用**（§68.7「组启用」）。
     *
     * `groupId` 为 null → **false**：无组玩家没有「本组」这个概念的实体，商城给他空列表
     * （与 `ItemPriceService#catalogForPlayer` 对无组玩家给空商店同一条口径）。
     */
    public boolean isGroupEnabled(String groupId) {
        if (groupId == null) {
            return false;
        }
        return shopGroupRepository.findById(groupId)
                .map(group -> ShopGroupStatuses.ENABLED.equals(group.getStatus()))
                .orElse(false);
    }

    /**
     * 该玩家的价格来源店家：本组 + 状态正常 + 组启用；任一条件不满足 → 空列表。
     *
     * **另外并入全部管理员账号**（「平台直售」）：管理员给某个定义定的价，`shop_id` 是他自己的账号，
     * 而管理员不属于任何组。若不并进来，管理员定的价永远进不了任何玩家的商城 —— 那等于
     * 「管理员可以定价」这条写权没有任何意义。业务规则 §26 R3 的「管理员建的内容是平台官方内容、
     * 对所有人可用」在这条上同样成立，所以管理员的价格行对所有组可见。
     */
    public List<String> priceSourceShopIds(String playerGroupId) {
        if (!isGroupEnabled(playerGroupId)) {
            return List.of();
        }
        List<String> sources = new java.util.ArrayList<>(activeShopIdsOfGroup(playerGroupId));
        sources.addAll(adminIds());
        return sources;
    }

    /**
     * **全部管理员账号**的 id（§68.4 表外的那条补充，见 {@link #isVisibleToPlayer}）。
     *
     * 每次现查而不缓存：账号数小，而缓存会在「管理员刚建完定义」时给出过期答案；
     * 定义模块那边也是同一做法（每次 `visibleCreators` 现查一遍）。
     */
    private Set<String> adminIds() {
        Set<String> ids = new HashSet<>();
        for (UserEntity admin : userRepository.findByUserTypeInOrderByCreatedAtDesc(
                List.of(Roles.ADMIN))) {
            ids.add(admin.getUserId());
        }
        return ids;
    }
}
