package com.flyfish.prd.buff;

import com.flyfish.prd.dict.DictDtos;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 增减益定义的**可见范围**与**类别标签**（契约 §70.5；业务规则契约 §28 R1）。
 *
 * ## 为什么单独一个组件
 *
 * 「哪些增减益我看得见」有三个消费者：本模块的列表 / 详情（{@link BuffService}）、
 * 将来的地图挂靠候选下拉、战役桌面的施加下拉。判定如果各写一份，迟早在某一处漏掉
 * 「管理员建的对所有人可见」或把「两侧都 NULL 视为同组」写成通配符——本项目对这种情形的
 * 一贯做法是收成唯一入口（同 {@code AbilityGroupGate}、{@code ScenarioForbiddenService#candidateScope}）。
 *
 * ## 判定口径（契约 §70.5 表格，逐行）
 *
 * | 调用者 | 可见定义 |
 * |---|---|
 * | 管理员 | 全部 |
 * | 店家（`group_id` 非空） | `creator_id = 自己` ∪ `creator_id is null` ∪ 同组店家创建的 |
 * | 店家（`group_id` 为空） | `creator_id = 自己` ∪ `creator_id is null` ∪ 无组店家创建的 |
 * | 玩家（`group_id` 非空） | `creator_id is null` ∪ 本组店家创建的 |
 * | 玩家（`group_id` 为空） | `creator_id is null` ∪ 无组店家创建的 |
 *
 * **表外的一条必要补充**（与 {@code SkillService#visibleCreators} 逐字同一条）：
 * 表里只写了 `creator_id is null`，但管理员**现在**新建的定义归属是本管理员自己的 `user_id`，
 * 只有历史行才是空。而「管理员建的内容是平台官方内容、对所有人可用」是业务规则契约 §26 R3 的明文口径，
 * 读侧若不把管理员账号的 id 算进可见集合，店家 / 玩家就会**看不到**刚由管理员建的定义。
 * 所以这里额外并上**全部管理员账号**的 id。
 *
 * 组判定沿项目口径：**两侧都 NULL 视为同组**，只有一侧 NULL 是不同组（NULL 不是通配符）。
 * 账号物理缺失按「无组」处理——那是脏数据，不该把一条**存在**的定义打成 500。
 *
 * ## 明确不管的事
 *
 * - **不管写权**：谁能改由 {@link BuffService} 的归属判定给 `40302`；
 * - **不管组闸**：那是 {@link BuffGroupGate}（应用层校验第 85 条），判的是「增减益 vs 地图归属方」；
 * - **不用于内部入口**：{@link BuffService#requireExists} / {@link BuffService#requireEnabled} /
 *   {@link BuffService#effectsOf} **不做可见范围过滤**（契约 §70.5 末条：历史定义不能变成「用不了」）。
 *   本类只服务「定义维护页 / 下拉」这类**对外读口**。
 */
@Component
public class BuffVisibility {

    private final UserService userService;
    private final UserRepository userRepository;
    private final DictService dictService;

    public BuffVisibility(UserService userService, UserRepository userRepository,
                          DictService dictService) {
        this.userService = userService;
        this.userRepository = userRepository;
        this.dictService = dictService;
    }

    /**
     * 算出「调用者可见的创建者 id 集合」。
     *
     * 为什么一次取出全量店家 / 管理员账号再内存过滤：账号规模小，`group_id` 上没有组合索引，
     * 这样比逐定义 join 用户表直白（与 {@code ItemPriceService#activeShopIdsOfPlayer} 同一条理由）。
     *
     * @param callerId 调用者 `user_id`（来自令牌）
     * @param admin    是否管理员（只有它决定「不过滤」这一支）
     */
    public VisibleCreators visibleCreators(String callerId, boolean admin) {
        if (admin) {
            return new VisibleCreators(true, null);
        }
        UserEntity caller = userService.findByIdOrNull(callerId);
        String callerGroup = caller == null ? null : blankToNull(caller.getGroupId());
        // 「能查停用项」= 店家或管理员（契约 §70.3）；管理员上面已经返回了
        boolean canManage = caller != null && Roles.SHOP.equals(caller.getUserType());

        Set<String> creatorIds = new HashSet<>();
        // `null` 恒可见：历史定义 / 平台官方内容
        creatorIds.add(null);
        // 管理员建的定义（`creator_id` = 管理员自己的 id）同样是官方内容，对所有人可见
        for (UserEntity owner : userRepository.findByUserTypeInOrderByCreatedAtDesc(
                List.of(Roles.ADMIN))) {
            creatorIds.add(owner.getUserId());
        }
        // 本组店家创建的；店家自己恒在 SHOP 列表里且「自己与自己同组」，
        // 所以「自己创建的」由同一份集合覆盖——多写一支会让人以为那是另一条规则。
        for (UserEntity shop : userRepository.findByUserTypeInOrderByCreatedAtDesc(
                List.of(Roles.SHOP))) {
            if (sameGroup(callerGroup, blankToNull(shop.getGroupId()))) {
                creatorIds.add(shop.getUserId());
            }
        }
        return new VisibleCreators(canManage, creatorIds);
    }

    /**
     * 单条定义的可见性判定（详情用）：{@code creator_id} 在不在可见集合里。
     *
     * 组件的对外形状只有这一个方法有第二份便利入口的意义（列表侧直接拿 {@link VisibleCreators} 过滤，
     * 详情侧只问一条）——两处用的是同一个判定，不存在「列表能看见、详情 404」这种分叉。
     */
    public boolean covers(String creatorId, String callerId, boolean admin) {
        return visibleCreators(callerId, admin).covers(creatorId);
    }

    /**
     * 类别码值 → **字典中文标签**（`BUFF` → 增益），一次取全类型。
     *
     * 列表页一次只为全部行取一次字典，不逐行查（列表长度可能上百，
     * 逐行查就是一次教科书式的 N+1）。取不到的码值不进 map，由
     * {@link BuffDtos.BuffView#of} 回落成码值本身：类别项目被停用 / 库里是脏码值时，
     * 历史定义不该出现空白标签。
     *
     * 复用 {@link DictService#listByType}（只出启用项）：这是**展示**，不是校验——
     * 校验走 {@code DictService#requireCode}，那是另一件事（写入口用）。
     */
    public Map<String, String> categoryLabels() {
        Map<String, String> labels = new HashMap<>();
        for (DictDtos.DictItemView item : dictService.listByType(BuffCategories.DICT_TYPE)) {
            if (item.itemCode() != null) {
                labels.put(item.itemCode(), item.itemLabel());
            }
        }
        return labels;
    }

    /** 单个类别码值的标签（详情 / 写接口回显用）；取不到返回 `null`（由视图回落成码值）。 */
    public String categoryLabel(String categoryCode) {
        if (categoryCode == null || categoryCode.isBlank()) {
            return null;
        }
        return categoryLabels().get(categoryCode);
    }

    /** 同组判定：**两侧都 NULL 视为同组**，只有一侧 NULL 是不同组（沿项目口径）。 */
    private static boolean sameGroup(String groupA, String groupB) {
        if (groupA == null && groupB == null) {
            return true;
        }
        return groupA != null && groupA.equals(groupB);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 一次调用者能看到的定义集合。
     *
     * @param canManage  能不能查停用项（店家 / 管理员）；玩家传 `status=DISABLED` → `40300`
     * @param creatorIds 可见的创建者 id 集合，`null` 元素代表「历史行 / 平台官方内容」；
     *                   **`null` 整个字段 = 不过滤**（管理员看全部）
     */
    public record VisibleCreators(boolean canManage, Set<String> creatorIds) {

        /** 这条定义（按 `creator_id`）在不在可见范围内。 */
        public boolean covers(String creatorId) {
            return creatorIds == null || creatorIds.contains(creatorId);
        }
    }
}
