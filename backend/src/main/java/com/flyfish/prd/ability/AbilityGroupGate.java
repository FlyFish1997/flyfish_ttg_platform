package com.flyfish.prd.ability;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Component;

/**
 * **「店家创建的技能 / 天赋只能授予给同组玩家」的唯一判定实现**（契约 §68.5 / 业务规则 §26，
 * 应用层校验第 80 条）。
 *
 * ## 为什么单独一个组件
 *
 * 这条规则有**两个调用点**（角色卡侧「授予天赋 / 授予技能」与商城侧「待授予行授予到卡」），
 * 而两边分属不同模块。判定如果各写一份，迟早会分叉——本项目对这类情况的一贯做法是
 * 收成唯一入口（同 {@code ShopGroupService#requireEnabledGroup}、{@code CharacterUseAccess}）。
 *
 * ## 判定口径
 *
 * 1. `creatorId` 为空 → **放行**（管理员建的定义、或 `creator_id` 列之前的历史定义；
 *    它们不属于任何组，没有"同组"可判）；
 * 2. 否则取创建者的 `group_id`，与**目标卡卡主的 `group_id`** 比较。
 *    沿项目既有口径（{@code CampaignService#addMember} / {@code TradeService}）：
 *    **两侧都为 NULL 视为同组**，**只有一侧 NULL 是不同组**（NULL 不是通配符）。
 *    真实注册 / 建店家都强制选组，NULL 只出现在历史与测试数据上。
 * 3. 不同组 → {@link ErrorCode#ABILITY_GROUP_MISMATCH}。
 *
 * ## 明确不管的事
 *
 * - **不管写权**：谁能改这条定义由各个 Service 的 `requireOwned*` 判（`40302`），不是这里；
 * - **不管定义的启用状态**：停用 → `40000`，那是调用方在更早的判序里做的；
 * - **不管种族 / 职业自带刷新同步**：用户拍板「自带清单是管理员官方内容，刷新不再拦」
 *   （{@code CharacterAbilityService#refresh} 不调本类）；
 * - 管理员没有特权分支：管理员建的定义 `creator_id` 是他自己的 user_id，但管理员没有 `group_id`，
 *   于是「管理员建的」与「`creator_id` 为空」两种情况的判定结果一致（都要求对方也没有组）。
 *   **这是刻意的**——管理员建的内容本来就是对全平台开放的官方内容，把它按组锁住会自相矛盾。
 */
@Component
public class AbilityGroupGate {

    private final UserService userService;

    public AbilityGroupGate(UserService userService) {
        this.userService = userService;
    }

    /**
     * 校验「这份定义能不能授予给这张卡」。不通过 → `40308`。
     *
     * @param creatorId   定义的创建者（`T_SKILL.creator_id` / `T_TALENT.creator_id`），可为 null
     * @param cardOwnerId 目标角色卡的卡主（`T_CHARACTER.user_id`），必填
     */
    public void assertGrantable(String creatorId, String cardOwnerId) {
        if (creatorId == null || creatorId.isBlank()) {
            // 管理员建的定义 / 历史定义：不属于任何组，对所有人可用
            return;
        }
        UserEntity creator = userService.findByIdOrNull(creatorId);
        if (creator == null) {
            // 创建者账号物理缺失（脏数据）：按「无组的历史定义」放行。
            // 拒绝它只会让一条**存在**的定义永远授不出去，而它本来就找不到可比较的组。
            return;
        }
        if (Roles.ADMIN.equals(creator.getUserType())) {
            // **「管理员不受限制」的落点**：管理员建的定义是平台官方内容，对任何卡都放行。
            // 不能只靠「管理员没有组」来推导——管理员没有 `group_id`，而卡主通常有组，
            // 按「只一侧 NULL 是不同组」会把这些官方内容全部锁死（那与用户口径正面冲突）。
            return;
        }
        String creatorGroup = creator.getGroupId();
        String ownerGroup = groupOf(cardOwnerId);
        if (!sameGroup(creatorGroup, ownerGroup)) {
            throw new BizException(ErrorCode.ABILITY_GROUP_MISMATCH);
        }
    }

    /**
     * 同组判定：**两侧都为 NULL 视为同组**，只有一侧 NULL 是不同组。
     *
     * 与 {@code CampaignService} 的校验第 43 条、`TradeService` 的第 ③ 步逐字同一条口径——
     * 三处都这么写是刻意的：它是一句规则，不是一个可以随手抽走的工具（抽走就得给三处各留注释）。
     */
    static boolean sameGroup(String groupA, String groupB) {
        if (groupA == null && groupB == null) {
            return true;
        }
        return groupA != null && groupA.equals(groupB);
    }

    /**
     * 取账号的 `group_id`。
     *
     * **账号物理缺失时返回 null**（而不是抛 `40400`）：定义与卡主都是刚刚被别的校验取出来的行，
     * 走到这里还缺失属于脏数据；这时按「无组」处理能让「两侧都无组 → 放行」继续工作，
     * 不会把一条已存在的定义打成 500 或 404。
     */
    private String groupOf(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        UserEntity user = userService.findByIdOrNull(userId);
        return user == null ? null : user.getGroupId();
    }
}
