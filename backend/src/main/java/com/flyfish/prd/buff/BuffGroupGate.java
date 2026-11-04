package com.flyfish.prd.buff;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Component;

/**
 * **「店家只能把同组的增减益挂到自己的地图格上」的唯一判定实现**
 * （契约 §70.5 / 业务规则契约 §28 R5，应用层校验**第 85 条**）。
 *
 * ## 为什么单独一个组件
 *
 * 这条规则的作用点只有一个（`PUT /api/maps/{mapId}/cells/{mapCellId}/buffs/{buffId}`，
 * 契约 §70.5 末条），但它**同时需要两样东西**：增减益定义的 `creator_id` 与地图归属方的 `group_id`。
 * 前者是本包的实体，后者是 map / 章节模块的领域——放在调用点（地图模块）里写，等于让地图模块
 * 也拥有「增减益归属怎么判」这份知识；放在本包，则「依定义归属判组」这件事只有一处
 * （同 {@code AbilityGroupGate}、{@code ScenarioForbiddenService#candidateScope} 的收口做法）。
 *
 * **不要**把它和 {@link BuffVisibility} 合并：那边判「谁能**看**」，这边判「能不能**挂**」。
 * 一条别组的增减益完全可能是可见的——只是不许可挂到自己的图上（所以给 `40311` 而不是 `40432`，
 * 契约 §70.5 明写）。
 *
 * ## 判定口径（契约 §70.5 逐条）
 *
 * 1. `creatorId` 为空 → **放行**（管理员建的定义 / 或 `creator_id` 列之前的历史定义；
 *    它们不属于任何组，没有"同组"可判）；
 * 2. 创建者账号 `user_type = ADMIN` → **放行**（管理员建的是平台官方内容，对全平台开放。
 *    不能只靠「管理员没有组」推导——地图归属方通常有组，按「只一侧 NULL 是不同组」会把这些
 *    官方内容全部锁死，与用户口径正面冲突）；
 * 3. 否则取创建者 `group_id`，与**地图归属方**的 `group_id` 比较。
 *    沿项目既有口径（{@code AbilityGroupGate} / {@code CampaignService#addMember} / {@code TradeService}）：
 *    **两侧都为 NULL 视为同组**，**只有一侧 NULL 是不同组**（NULL 不是通配符）。
 *    真实注册 / 建店家都强制选组，NULL 只出现在历史与测试数据上；
 * 4. 不同组 → {@link ErrorCode#BUFF_GROUP_MISMATCH}（`40311`）。
 *
 * ## 明确不管的事
 *
 * - **不管「地图归属方是谁」**：调用方必须自己用 `MapService#isOwnedBy` 的同一来源算出归属方，
 *   再把其 `user_id` 传进来——本类**不查地图、不查章节、不另造一份归属判定**
 *   （契约 §70.5：「与 `MapService#isOwnedBy` 同一个来源，不许在这里另写一份」）；
 * - **不管写权**：谁能改这条增减益定义由 {@link BuffService} 判（`40302`）；
 * - **不管启用状态**：停用 → `40000`，那是调用方在更早的判序里做的（判序：地图归属 `40407` →
 *   格子属于该图 `40407` → 增减益存在 `40432` → 增减益启用 `40000` → **组闸 `40311`** →
 *   持续回合 `40000`）；
 * - **运行时不判**：物化、回合递减、施加到角色都不看组（业务规则 §28 R5 末条）。
 */
@Component
public class BuffGroupGate {

    private final UserService userService;

    public BuffGroupGate(UserService userService) {
        this.userService = userService;
    }

    /**
     * 校验「这条增减益能不能挂到这张图上」。不通过 → `40311`。
     *
     * @param creatorId  增减益定义的创建者（`T_BUFF.creator_id`），**可为 null**（历史 / 官方定义）
     * @param mapOwnerId 地图归属方的 `user_id`（= 章节的归属方，由调用方按 `MapService#isOwnedBy`
     *                   同一来源算出），可为 null（脏数据按「无组」处理，不把一条存在的增减益打成 500）
     */
    public void assertCellAttachable(String creatorId, String mapOwnerId) {
        if (creatorId == null || creatorId.isBlank()) {
            // 管理员建的定义 / 历史定义：不属于任何组，对任何图都可用
            return;
        }
        UserEntity creator = userService.findByIdOrNull(creatorId);
        if (creator == null) {
            // 创建者账号物理缺失（脏数据）：按「无组的历史定义」放行。
            // 拒绝它只会让一条**存在**的增减益永远挂不出去，而它本来就找不到可比较的组。
            return;
        }
        if (Roles.ADMIN.equals(creator.getUserType())) {
            // **「管理员不受限制」的落点**：管理员建的是平台官方内容，对任何图都放行。
            // 不能只靠「管理员没有组」来推导——地图归属方通常有组，按「只一侧 NULL 是不同组」
            // 会把这些官方内容全部锁死（那与用户口径正面冲突）。
            return;
        }
        String creatorGroup = blankToNull(creator.getGroupId());
        String ownerGroup = groupOf(mapOwnerId);
        if (!sameGroup(creatorGroup, ownerGroup)) {
            throw new BizException(ErrorCode.BUFF_GROUP_MISMATCH);
        }
    }

    /**
     * 同组判定：**两侧都为 NULL 视为同组**，只有一侧 NULL 是不同组。
     *
     * 与 {@code AbilityGroupGate#sameGroup}、`CampaignService` 的校验第 43 条、`TradeService` 逐字同一条口径——
     * 三处都这么写是刻意的：它是一句规则，不是一个可以随手抽走的工具。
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
     * **账号物理缺失时返回 null**（而不是抛 404）：增减益与地图归属方都是刚刚被别的校验取出来的行，
     * 走到这里还缺失属于脏数据；这时按「无组」处理能让「两侧都无组 → 放行」继续工作，
     * 不会把一次合法挂靠打成 500 或 404。
     */
    private String groupOf(String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        UserEntity user = userService.findByIdOrNull(userId);
        return user == null ? null : blankToNull(user.getGroupId());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
