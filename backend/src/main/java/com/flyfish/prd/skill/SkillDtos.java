package com.flyfish.prd.skill;

import com.flyfish.prd.asset.DefaultAssets;
import com.flyfish.prd.buff.BuffDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 技能定义接口的传输对象（契约 §36.3）。
 *
 * 与 {@code TalentDtos} 同形，多一组消耗明细（`costs`）与 `costDesc`；同样的纪律：
 * 入参没有 `status` / `skillId`，不挂 Bean Validation（判定顺序由服务层掌握，
 * 理由见 {@code ItemDtos}），PUT 是整体替换（不传即清空）。
 *
 * 消耗是**多条明细**（契约 §39.6 / 业务规则 §58）：一个技能可挂生命值 / 精神值 / 职业点 /
 * 心灵点 / 物品，逐条 1~999；无行 = 不消耗（读响应里 `costs` 恒为数组，不是 `null`）。
 *
 * （D53，契约 §39.2 / 校验第 58 条）加 `buffDurationRounds`：**0 或空 = 不产生增益**
 * （归一化后落 0），1~99；只影响**战斗内施放**（§39.5 第 3 条：`≥ 1` 才可施放）。
 *
 * （契约 §52.5 / 校验第 68 条）加 `firstStrike`：**可选、缺省 0**、只收 0 / 1
 * （否则 `40000`）；PUT 不传即回到 0（不声明必然先手）。
 *
 * （契约 §75.2 / §75.3 / 业务规则 §32 R4）加 `reviveEffect`（是否拥有复活效果）：**可选、缺省 0**、
 * 只收 0 / 1（否则 `40000`）；PUT 不传即回到 0（不拥有复活效果）。
 * 语义只有一条：**生命值归 0 的角色只可被拥有复活效果的技能与物品增加生命值**——
 * 本列不参与有效属性、不参与先手排序，也不改任何「能不能施放」的判定（§75.6 效力边界）。
 *
 * （契约 §59 / 校验第 70 条；契约 §77 / 业务规则 §34）加 `useRange`（技能释放距离）：
 * **可选、缺省 / 空 = 1**、**0~99**（越界 `40000`）；PUT 不传即回到 1。
 * **`0 = 只可以作用于自身`**：释放点只能是施放者所在格（距离 0），距离 ≥ 1 → `40949`。
 * `0` 是合法值，**不能**被当成"没填"再归一成 1。
 *
 * （契约 §76.2 / 业务规则 §33 R1）加 `effectRange`（作用距离）：**可选、缺省 / 空 = 0**、
 * 0~99（越界 `40000`）；PUT 不传即回到 0。语义是**作用范围的半径**——以释放点为中心的
 * 切比雪夫距离 ≤ 作用距离的地图格都被作用；0 = 只作用释放点那一格（与旧单目标行为一致）。
 * 与 `useRange` 是两个独立的距离：`useRange` 管「能不能放到那里」，`effectRange` 管「放到那里后打多大」。
 *
 * 技能图标 `iconUrl`：**可选、≤ 500、空白 = 用默认图标**。规则正本是
 * `docs/业务规则契约.md` **§25 默认素材的通用规则**（R1 上传或默认二选一 / R3 默认值不落库 /
 * R4 是否默认必须可区分 / R5 由界面保证不强制必填）——库里只存用户填的值，
 * `SkillView.iconUrl` 给的是**生效值**（永不为 null），另用 `iconIsDefault` 说清楚
 * "这个值是不是默认图"。前端靠这对字段决定「显示哪张图」与「按钮写'使用默认图标'还是'恢复默认'」。
 * 接口落点见 `docs/接口契约.md` §66。
 *
 * （批次 81，契约 §78.2 / 业务规则 §35 R1）`SaveSkillRequest` 末尾加可选 `buffs`（增减益行），
 * `SkillView` 末尾加 `buffs`（**无行 = 空数组，不返回 `null`**）。「行」= 一个增减益 + 作用回合数 +
 * 作用对象；保存是**整体替换**子表（不传 = 清空全部行）。
 */
public final class SkillDtos {

    private SkillDtos() {
    }

    /** `effects` 的一项：属性码 + 数值（与物品 / 天赋定义同形）。 */
    public record EffectInput(String attrCode, Integer numValue) {
    }

    /** 出参里的一项效果（与入参同形）。 */
    public record EffectView(String attrCode, Integer numValue) {
    }

    /**
     * 技能消耗行视图（契约 §39.6）：一条消耗 = 类型 + 数量 +（物品消耗时的）物品定位。
     *
     * `itemId` / `itemName` 只在「按具体物品」时有值；`itemType` 只在「按物品类型」时有值。
     * 两者同时为空 = 生命值 / 精神值 / 职业点 / 心灵点这四种资源消耗。
     */
    public record SkillCostView(
            String skillCostId,
            String costType,
            Integer costAmount,
            /** 数量口径（契约 §107）：`FIXED` 固定数量 / `PERCENT` 按上限比例（只有生命值 / 精神值）。 */
            String amountMode,
            String itemId,
            String itemName,
            String itemType,
            Integer sortNo) {
    }

    /**
     * 保存技能时的一条消耗入参（契约 §39.6）：
     *
     * - `costType` 必填，取字典 `SKILL_COST_TYPE` 的启用码值；
     * - `costAmount` 必填，1~999；
     * - `itemId` / `itemType` **只在 `costType = ITEM` 时允许**，且**二选一**：
     *   `itemId` = 指定具体物品；`itemType` = 指定物品类型（取字典 `ITEM_TYPE`）。
     */
    public record SaveSkillCostItem(
            String costType,
            Integer costAmount,
            /** 数量口径（契约 §107）：`FIXED`（缺省）/ `PERCENT`；只有生命值 / 精神值允许 `PERCENT`。 */
            String amountMode,
            String itemId,
            String itemType) {
    }

    /**
     * 技能增减益行视图（契约 §78.2 的 `SkillBuffView`，**8 项**）。
     *
     * `effects` 复用 {@link BuffDtos.BuffEffectView}（与战役增减益视图同一形状，契约 §70.3）：
     * 增减益的效果行在读取时按定义展开，形状只有一处定义。
     *
     * `buffCategoryLabel` / `targetTypeLabel` 是**字典中文标签**而非库里的值；取不到
     * （字典项目被停用 / 脏码值）时回落成码值本身——历史定义不该因为字典改动而变成空白标签
     * （与 {@code BuffDtos.BuffView#of} 同一条做法）。
     *
     * `durationRounds` **原样返回**：`-1` = 无限回合（被动技能作用于自身的行），不做归一。
     */
    public record SkillBuffView(
            String buffId,
            String buffName,
            String buffCategory,
            String buffCategoryLabel,
            Integer durationRounds,
            String targetType,
            String targetTypeLabel,
            List<BuffDtos.BuffEffectView> effects) {
    }

    /**
     * `buffs` 的一项入参（契约 §78.2 的 `SaveSkillBuffItem`）。
     *
     * - `buffId` 必填，且必须是**存在 + 启用**的增减益定义，否则 `40432` / `40000`；
     * - `durationRounds` **可空**：空 = 取增减益定义的 `T_BUFF.duration_rounds`（再空按 1）；
     *   被动技能的行不读它，后端**归一为 `-1`（无限回合）且不报错**（契约 §78.2 第 7 条）；
     * - `targetType` **可空，缺省 `SELF`**；被动技能只允许 `SELF`，其它 → `40000`。
     */
    public record SaveSkillBuffItem(String buffId, Integer durationRounds, String targetType) {
    }

    /**
     * 建 / 改技能定义（**POST 与 PUT 同一套字段**，契约 §36.3）。
     *
     * `iconUrl` 按列顺序落在 `useRange` 之后、`effects` 之前——它不参与任何校验联动，
     * 所以位置只影响可读性；**但 PUT 是整体替换**，不传它就等于「改回默认图标」
     * （默认素材通用规则 §25 R1：用默认是可撤销的选择），这一点与 `useRange` 不传即回到 1 同源。
     *
     * （批次 81，契约 §78.2）末尾追加 `buffs`：**可选、缺省 / `null` = 空数组**；
     * PUT 是整体替换，不传 = **清空全部增减益行**（不是「这一项不改」）。
     *
     * 保留旧的 15 参构造器：契约 §78 之前的既有调用方（`DemoDataSeeder` 的验收技能、
     * 各测试夹具）不传 `buffs`，用兼容构造器补 `null` 即可，不必逐处改调用（record 加 component
     * 会破坏既有构造调用，这里用重载把影响收在 DTO 内）。
     */
    public record SaveSkillRequest(
            String skillName,
            String skillDesc,
            String skillType,
            /** 技能基础伤害（契约 §107）：**可选、缺省 0**、0~999；「技能伤害」与「施放技能」都读它。 */
            Integer damageValue,
            String effectDesc,
            String costDesc,
            /** 消耗明细（契约 §39.6）：**可选、缺省 / `null` = 空数组**；PUT 整体替换（不传 = 清空）。 */
            List<SaveSkillCostItem> costs,
            Integer buffDurationRounds,
            Integer firstStrike,
            /** 是否拥有复活效果（契约 §75.3）：**可选、缺省 0**、只收 0 / 1（否则 `40000`）。 */
            Integer reviveEffect,
            Integer useRange,
            /** 作用距离（契约 §76.2）：**可选、缺省 / 空 = 0**、0~99（否则 `40000`）。0 = 只作用释放点那一格。 */
            Integer effectRange,
            /** 技能图标地址，**可选**；不传 / `null` / 空串都等于「用默认技能图标」（§25 R3 / R5）。 */
            String iconUrl,
            List<EffectInput> effects,
            /** 增减益行（契约 §78.2）：**可选、缺省 / `null` = 空数组**；PUT 整体替换（不传 = 清空）。 */
            List<SaveSkillBuffItem> buffs,
            /**
             * 技能范围类型（契约 §109）：`SINGLE` / `AREA`，可选。
             * 不传 = 按 `effectRange` 推断（0 → 单体、> 0 → 范围），兼容旧调用方；
             * 单体 + `effectRange > 0` → `40000`。
             */
            String rangeType,
            /**
             * 冷却时长（回合；契约 §128.2 / 业务规则 §75）：**可选、缺省 0**、0~99（否则 40000）。
             * 0 = 不冷却、可以连续施放；1 = 下一个战役回合才能再次施放；按角色各自计算。
             * PUT 是整体替换：不传 = 回到 0（不冷却）。
             */
            Integer cooldownRounds) {

        /** 兼容构造器：契约 §78 之前的调用方不传 `buffs` / `rangeType`。 */
        public SaveSkillRequest(String skillName, String skillDesc, String skillType,
                                Integer damageValue, String effectDesc, String costDesc,
                                List<SaveSkillCostItem> costs,
                                Integer buffDurationRounds, Integer firstStrike,
                                Integer reviveEffect, Integer useRange, Integer effectRange,
                                String iconUrl, List<EffectInput> effects) {
            this(skillName, skillDesc, skillType, damageValue, effectDesc, costDesc,
                    costs, buffDurationRounds, firstStrike, reviveEffect,
                    useRange, effectRange, iconUrl, effects, null, null, null);
        }

        /** 兼容构造器：批次 135 之前的调用方不传 cooldownRounds（缺省 0）。 */
        public SaveSkillRequest(String skillName, String skillDesc, String skillType,
                                Integer damageValue, String effectDesc, String costDesc,
                                List<SaveSkillCostItem> costs,
                                Integer buffDurationRounds, Integer firstStrike,
                                Integer reviveEffect, Integer useRange, Integer effectRange,
                                String iconUrl, List<EffectInput> effects,
                                List<SaveSkillBuffItem> buffs, String rangeType) {
            this(skillName, skillDesc, skillType, damageValue, effectDesc, costDesc,
                    costs, buffDurationRounds, firstStrike, reviveEffect,
                    useRange, effectRange, iconUrl, effects, buffs, rangeType, null);
        }
    }

    /**
     * 技能定义视图：字段顺序与契约 §36.3 的 `SkillView` 一致（13 项，`effects` 在其间；
     * 契约 §39 加 `buffDurationRounds` 后 14 项，按列顺序落在 `costAmount` 与 `effects` 之间；
     * 契约 §52.5 加 `firstStrike`，按列顺序落在 `effects` 与 `status` 之间，共 15 项；
     * 契约 §59 加 `useRange`，按列顺序落在 `firstStrike` 与 `status` 之间，共 16 项，
     * 视图口径：历史 `NULL` → **1**（契约 §77 起 **0 原样返回**：0 = 只可以作用于自身，
     * 不能被当成"没填"再归一成 1）；加 `iconUrl` + `iconIsDefault` 两项，
     * 按列顺序落在 `useRange` 与 `status` 之间，共 18 项，接口形状见 `docs/接口契约.md` §66.3）。
     *
     * 接口契约 §68.2 加 `creatorId`，按列顺序**插在 `skillId` 之后**，共 **19 项**
     * （与 `ItemView` 的 `creatorId` 同一位置口径）。它是**可空**的：`null` = 归属列引入之前
     * 的历史技能 / 平台官方内容，只有管理员能维护；前端据此决定是否显示「编辑 / 停用 / 启用」，
     * 判定口径是 `isAdmin || skill.creatorId === 当前用户 userId`（接口契约 §68.3 / 业务规则契约 §26 R1）。
     *
     * （契约 §75.3）加 `reviveEffect`，按列顺序落在 `firstStrike` 与 `useRange` 之间，共 **20 项**。
     * 它**统一返回归一化后的整数**：旧数据该列为 NULL 时响应是 `0`（= 不拥有复活效果），
     * 前端不必区分 `null` 与 0（与 `firstStrike` 同一条视图口径）。
     *
     * （契约 §76.2 / 业务规则 §33 R1）加 `effectRange`，按列顺序落在 `useRange` 与 `iconUrl` 之间，
     * 共 **21 项**。视图口径：历史 `NULL` → **0**（= 只作用释放点那一格，旧单目标行为不变）。
     *
     * （批次 81，契约 §78.2）末尾追加 `buffs`，共 **22 项**：技能增减益行，按 `buffId` 升序；
     * **无行 = 空数组，不返回 `null`**（编辑回显与列表稳定）。
     *
     * `iconUrl` 是**生效值**（默认素材通用规则 §25 R4：**永不为 null**），`iconIsDefault` 说它是不是默认图。
     * 逐字保留"生效值"这个措辞：它不是 `T_SKILL.icon_url` 的直读——库里为 `null` / 空串时，
     * 这里给的是 `DefaultAssets.defaultSkillIconUrl()`。两者分开，前端才知道该显示哪张图，
     * 以及"恢复默认"按钮要不要显示。
     */
    public record SkillView(
            String skillId,
            /** 创建者（存 `T_SKILL.creator_id`）；`null` = 历史技能 / 平台官方内容，只有管理员能维护。 */
            String creatorId,
            String skillName,
            String skillDesc,
            String skillType,
            /** 技能基础伤害（契约 §107）：**0~999**；历史 `NULL` 归一成 `0`。 */
            Integer damageValue,
            String effectDesc,
            String costDesc,
            /** 消耗明细（契约 §39.6）：**无行 = 空数组**，按 `sortNo` 升序；不返回 `null`。 */
            List<SkillCostView> costs,
            Integer buffDurationRounds,
            /** 冷却时长（契约 §128.2）：**0~99**；历史 NULL 归一成 **0**（= 不冷却）。 */
            Integer cooldownRounds,
            List<EffectView> effects,
            Integer firstStrike,
            /** 是否拥有复活效果（契约 §75.3）：**1 有 / 0 无**；历史 `NULL` 归一成 `0`。 */
            Integer reviveEffect,
            Integer useRange,
            /** 作用距离（契约 §76.2）：**0~99**；历史 `NULL` 归一成 `0`（= 只作用释放点那一格）。 */
            Integer effectRange,
            /** 图标**生效值**：自定义图标，或者服务端补上的默认技能图标地址（永不为 `null`，§25 R4）。 */
            String iconUrl,
            /** `true` = 这个技能**没有**自定义图标，`iconUrl` 是默认图（§25 R4）。 */
            boolean iconIsDefault,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /** 增减益行（契约 §78.2）：**无行 = 空数组**，不返回 `null`；按 `buffId` 升序。 */
            List<SkillBuffView> buffs,
            /** 技能范围类型（契约 §109）：历史行按作用距离推断，**永不为 `null`**。 */
            String rangeType) {

        static SkillView of(SkillEntity skill, List<SkillCostView> costs,
                            List<EffectView> effects, List<SkillBuffView> buffs) {
            return new SkillView(
                    skill.getSkillId(), skill.getCreatorId(),
                    skill.getSkillName(), skill.getSkillDesc(),
                    skill.getSkillType(),
                    // 视图口径：NULL（历史行 / 未填）→ 0（契约 §107）
                    skill.getDamageValue() == null ? 0 : skill.getDamageValue(),
                    skill.getEffectDesc(),
                    skill.getCostDesc(), costs == null ? List.of() : costs,
                    skill.getBuffDurationRounds(),
                    // 视图口径：NULL → 0（契约 §128.2「0 = 不冷却」，历史行按 0 读）
                    skill.getCooldownRounds() == null ? 0 : skill.getCooldownRounds(),
                    effects,
                    // 视图口径：NULL（历史行 / 未填）→ 0，前端不必区分 null 与 0（契约 §52.5）
                    skill.getFirstStrike() == null ? 0 : skill.getFirstStrike(),
                    // 视图口径：NULL → 0（契约 §75.3「1 有 / 0 无」，历史行按 0 读）
                    skill.getReviveEffect() == null ? 0 : skill.getReviveEffect(),
                    // 视图口径：NULL → 1（契约 §59「空 = 1」；§77 起 0 是合法值，原样返回）
                    skill.getUseRange() == null ? 1 : skill.getUseRange(),
                    // 视图口径：NULL → 0（契约 §76.2「空 = 0」；历史行 = 只作用释放点那一格）
                    skill.getEffectRange() == null ? 0 : skill.getEffectRange(),
                    // 生效值 + 是否默认（§25 R3 / R4）。**解析只走 DefaultAssets**，不在这里重写
                    // "空白就补默认图"的判断——那正是 DefaultAssets 存在要消掉的东西。
                    DefaultAssets.skillIconUrl(skill.getIconUrl()),
                    DefaultAssets.isDefaultSkillIcon(skill.getIconUrl()),
                    skill.getStatus(), skill.getCreatedAt(), skill.getUpdatedAt(),
                    buffs == null ? List.of() : buffs,
                    normalizeRangeType(skill.getRangeType(), skill.getEffectRange()));
        }

        /**
         * 范围类型的读侧归一化（契约 §109）：显式值原样返回；`NULL` / 空白按作用距离推断
         * （`effect_range = 0` → `SINGLE`、`> 0` → `AREA`），历史行因此总有一个确定类型。
         */
        static String normalizeRangeType(String rangeType, Integer effectRange) {
            if (rangeType != null && !rangeType.isBlank()) {
                return rangeType;
            }
            return effectRange != null && effectRange > 0 ? "AREA" : "SINGLE";
        }
    }
}
