package com.flyfish.prd.item;

import com.flyfish.prd.asset.DefaultAssets;
import com.flyfish.prd.buff.BuffDtos;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 物品与装备接口的传输对象（契约 §26.2 / §26.3）。
 *
 * 两条与其它模块一致的纪律：
 *
 * 1. **入参里没有 `status`**（创建恒启用、改不碰状态，启停是独立端点）；
 *    也没有任何"服务端推导"的字段——`effects` 是物品的**输入**（不是推导值）。
 * 2. **请求体字段按契约原文排列**，不在 DTO 上挂 Bean Validation：字段错误统一报 `40000`，
 *    而「哪一条先判」是契约 §26.2 / §26.3 的**顺序**要求，交给 {@code @Min} / {@code @NotBlank}
 *    会把顺序交给框架，报出的 message 也不再是契约里那几句（与 {@code CharacterDtos} 同一条理由）。
 *
 * 出参形状：
 * - 物品定义 = 契约 §26.2 的字段集 + 后续批次按列顺序追加的列（契约 §76 起 **25 项**），
 *   `effects` 来自 `T_ATTR_VALUE`（`owner_type = ITEM`）；
 * - 角色持有 = 「持有列表 + 汇总 `{ backpackCapacity,looseVolume }`」（§26.3 原文）。
 *   `looseVolume` 用 `Long`：没有背包时它只是展示值、没有上限可借，写死 `int` 会留一个
 *   默默溢出的角落。
 *
 * 物品图标 `iconUrl`：**可选、≤ 500、空白 = 用默认物品图标**。规则正本是
 * `docs/业务规则契约.md` **§25 默认素材的通用规则**（R1 上传或默认二选一 / R2 默认图随程序分发 /
 * R3 默认值不落库、读侧解析 / R4 是否默认必须可区分 / R5 由界面保证不强制必填）——库里的
 * `T_ITEM.icon_url` 只存用户填的值，`ItemView.iconUrl` 给的是**生效值**（永不为 `null`），
 * 另用 `iconIsDefault` 说清楚"这个值是不是默认图"。
 * 与其它默认图**不同的一点**：物品的默认图**按 `item_type` 挑**（七个码值各一张，未知落通用兜底图），
 * 所以读侧解析除了自定义值还要带上类型（`DefaultAssets.itemIconUrl(itemType,customUrl)`）。
 *
 * （批次 81，契约 §78.2 / 业务规则 §35 R1）`SaveItemRequest` 末尾加可选 `buffs`（增减益行），
 * `ItemView` 末尾加 `buffs`（**无行 = 空数组，不返回 `null`**）。「行」= 一个增减益 + 作用回合数 +
 * 作用对象 + 作用时点；保存是**整体替换**子表（不传 = 清空全部行）。
 */
public final class ItemDtos {

    private ItemDtos() {
    }

    // ---------- 物品定义（§26.2）----------

    /**
     * `effects` 的一项：属性码 + 数值。
     *
     * `numValue` 可为负（规则可能给负修正）；`attrCode` 必须取字典 `CHAR_ATTR`，
     * 由服务层经 {@code DictService#requireCode} 校验，**不在这里挂枚举**——
     * 码值真源是字典，不是编译期常量。
     */
    public record ItemEffectInput(String attrCode, Integer numValue) {
    }

    /**
     * `buffs` 的一项入参（契约 §78.2 的 `SaveItemBuffItem`）。
     *
     * - `buffId` 必填，且必须是**存在 + 启用**的增减益定义，否则 `40432` / `40000`；
     * - `durationRounds` **可空**：空 = 取增减益定义的 `T_BUFF.duration_rounds`（再空按 1）；
     *   取值 1~99，**物品没有无限回合**（`-1` → `40000`）；
     * - `targetType` **可空，缺省 `SELF`**；`timingType` **可空，缺省 `HOLD`**；
     *   取 `USE_TARGET` 时后端把 `timingType` **归一为 `USE`**（用户规则 8，不报错）。
     */
    public record SaveItemBuffItem(String buffId, Integer durationRounds, String targetType,
                                   String timingType) {
    }

    /**
     * 建 / 改物品定义（**POST 与 PUT 同一套字段**，契约 §26.2 原文）。
     *
     * 因此 PUT 是**整体替换**：`armorPart` / `capacity` 在"不该有值的类型"上不传就会被写成空，
     * `effects` 不传就是"这件物品没有固有修正"（清空），不是"这一项不改"。
     *
     * （D41，契约 §32.2）加 `isCurrency`：缺省按 0 读（既有物品都不是货币）。
     * 它与 `itemType` 构成**双条件**（校验第 47 条）：`isCurrency = 1` ⟺ `itemType = CURRENCY`，
     * 所以在 PUT 里把一件货币物品的 `isCurrency` 省掉 → `itemType` 仍是 `CURRENCY`，
     * 双条件不成立 → `40000`。这是「整体替换」的直接后果，不是漏判。
     *
     * （D53，契约 §39.2 / 校验第 57 条）加 `healAmount`：**0 或空 = 不治疗**（归一化后落 0），
     * 1~999；**仅 CONSUMABLE 可 > 0**，其它类型必须 0 / 空。
     *
     * （契约 §44.4 / 校验第 62 条）加 `weaponDamage`：同一条归一化 / 校验写法——
     * 缺省按 0 读、0~999；**仅 WEAPON 可 > 0**，其它类型填正数 → `40000`。
     *
     * （契约 §49.2 / 校验第 65 条）加 `handHoldMode`：**仅 WEAPON 可填**；
     * 武器缺省 / 空 → `ONE_HAND`（落库与视图都归一），非武器必须为空（填非空 → `40000`）。
     *
     * （契约 §52.5 / 校验第 68 条）加 `firstStrike`：**可选、缺省 0**、只收 0 / 1
     * （否则 `40000`）；PUT 不传即回到 0（不声明必然先手）。
     *
     * （契约 §75.3 / 业务规则 §32 R4）加 `reviveEffect`（是否拥有复活效果）：**可选、缺省 0**、
     * 只收 0 / 1（否则 `40000`）；PUT 不传即回到 0（不拥有复活效果）。
     * 语义只有一条：**生命值归 0 的角色只可被拥有复活效果的技能与物品增加生命值**。
     * 它**与物品类型无关**（不像 `healAmount` / `weaponDamage` 只在特定类型上有意义）——
     * 「这件物品是否带复活效果」是效果语义，不是类型条件字段；真正读它的是
     * {@code ItemUseService#applyUse} 的加血闸门（§75.4）。
     *
     * （契约 §59 / 校验第 70 条）加 `attackRange` / `useRange` 两个距离字段：
     * `attackRange` **仅武器可填**（缺省 / 空 = 1，1~99；非武器填非空 → `40000`），
     * `useRange` 任何类型都可填（缺省 / 空 = 1，**0~99**）。PUT 不传即回到 1（整体替换）。
     * （契约 §77 / 业务规则 §34）`useRange = 0` 合法：**0 = 只可以作用于自身**——
     * 释放点只能是使用者所在格（距离 0），任何距离 ≥ 1 的目标 / 释放点 → `40949`；
     * `attackRange` 的 1~99 下界**不变**（武器攻击距离不放开到 0）。
     *
     * （契约 §76.2 / 业务规则 §33 R1）加 `effectRange`（作用距离）：**可选、缺省 / 空 = 0**、
     * 0~99（越界 `40000`）；PUT 不传即回到 0。语义是**作用范围的半径**——以释放点为中心的
     * 切比雪夫距离 ≤ 作用距离的地图格都被作用；0 = 只作用释放点那一格（与旧单目标行为一致）。
     * 与 `useRange` 是两个独立的距离：`useRange` 管「能不能用在那里」，`effectRange` 管「用了之后作用多大」。
     *
     * `iconUrl` 按列顺序落在 `effectRange` 之后、`effects` 之前。它是**自由文本、没有任何联动校验**
     * （不强制必填、不校验 URL 形态，§25 R5：'必须上传或使用默认'由界面保证），
     * 只有长度 ≤ 500 一条；**PUT 不传它就等于「改回默认物品图标」**（§25 R1：用默认是可撤销的选择）。
     *
     * （批次 81，契约 §78.2）末尾追加 `buffs`：**可选、缺省 / `null` = 空数组**；
     * PUT 是整体替换，不传 = **清空全部增减益行**。
     *
     * 保留旧的 19 参构造器：契约 §78 之前的既有调用方（`DemoDataSeeder` 的验收物品、
     * 各测试夹具）不传 `buffs`，用兼容构造器补 `null` 即可，不必逐处改调用。
     */
    public record SaveItemRequest(
            String itemName,
            String itemType,
            String armorPart,
            Integer volume,
            Integer capacity,
            String itemDesc,
            String effectDesc,
            Integer healAmount,
            Integer weaponDamage,
            String handHoldMode,
            Integer stackable,
            Integer isCurrency,
            Integer firstStrike,
            /** 是否拥有复活效果（契约 §75.3）：**可选、缺省 0**、只收 0 / 1（否则 `40000`）。 */
            Integer reviveEffect,
            Integer attackRange,
            Integer useRange,
            /** 作用距离（契约 §76.2）：**可选、缺省 / 空 = 0**、0~99（否则 `40000`）。0 = 只作用释放点那一格。 */
            Integer effectRange,
            /** 物品图标地址，**可选**；不传 / `null` / 空串都等于「用默认物品图标」（§25 R3 / R5）。 */
            String iconUrl,
            List<ItemEffectInput> effects,
            /** 增减益行（契约 §78.2）：**可选、缺省 / `null` = 空数组**；PUT 整体替换（不传 = 清空）。 */
            List<SaveItemBuffItem> buffs) {

        /** 兼容构造器：契约 §78 之前的调用方不传 `buffs`（= 没有增减益行）。 */
        public SaveItemRequest(String itemName, String itemType, String armorPart,
                               Integer volume, Integer capacity, String itemDesc,
                               String effectDesc, Integer healAmount, Integer weaponDamage,
                               String handHoldMode, Integer stackable, Integer isCurrency,
                               Integer firstStrike, Integer reviveEffect, Integer attackRange,
                               Integer useRange, Integer effectRange, String iconUrl,
                               List<ItemEffectInput> effects) {
            this(itemName, itemType, armorPart, volume, capacity, itemDesc, effectDesc,
                    healAmount, weaponDamage, handHoldMode, stackable, isCurrency, firstStrike,
                    reviveEffect, attackRange, useRange, effectRange, iconUrl, effects, null);
        }
    }

    /** 出参里的一项数值修正（与入参同形）。 */
    public record ItemEffectView(String attrCode, Integer numValue) {
    }

    /**
     * 物品增减益行视图（契约 §78.2 的 `ItemBuffView`，**10 项**）。
     *
     * 前 8 项与 {@code SkillDtos.SkillBuffView} 同名同义（`buffId` / `buffName` / `buffCategory` /
     * `buffCategoryLabel` / `durationRounds` / `targetType` / `targetTypeLabel` / `effects`），
     * 物品多两项：`timingType`（`HOLD` / `USE`）+ `timingTypeLabel`。
     *
     * `durationRounds` **原样返回**：物品没有无限回合，正常值是 1~99。
     * 两个 label 都是**字典中文标签**，取不到时回落成码值本身（与 `BuffDtos.BuffView#of` 同一条做法）。
     */
    public record ItemBuffView(
            String buffId,
            String buffName,
            String buffCategory,
            String buffCategoryLabel,
            Integer durationRounds,
            String targetType,
            String targetTypeLabel,
            List<BuffDtos.BuffEffectView> effects,
            /** 作用时点（契约 §78.2：`SkillBuffView` 的 8 项 **+** 这 2 项）。 */
            String timingType,
            String timingTypeLabel) {
    }

    /**
     * 物品定义视图：字段顺序与契约 §26.2 的响应列表一致（`isCurrency` 按 T_ITEM 的列顺序
     * 落在 `stackable` 之后；契约 §32 起 14 项）。
     *
     * （D53，契约 §39.3）加 `healAmount`（按列顺序落在 `effectDesc` 与 `stackable` 之间），
     * 共 15 项。旧数据该列为 NULL → 响应里是 `null`（= 不治疗，与 0 同义；写入口会归一化）。
     *
     * （契约 §44.4）加 `weaponDamage`（按列顺序落在 `healAmount` 与 `stackable` 之间），
     * 共 16 项。它**统一返回归一化后的整数**：旧数据该列为 NULL 时响应是 `0`（= 无加成），
     * 前端不必区分 `null` 与 0。
     *
     * （契约 §49.2）加 `handHoldMode`（按列顺序落在 `weaponDamage` 与 `stackable` 之间），
     * 共 17 项。视图口径：**武器恒返回 `ONE_HAND` / `TWO_HAND`**（旧数据 NULL 归一成 `ONE_HAND`），
     * **非武器恒 `null`**——与「不适用就是 null」的全站口径一致，前端不必再用类型兜底。
     *
     * （契约 §52.5）加 `firstStrike`（按列顺序落在 `isCurrency` 与 `status` 之间），共 18 项。
     * 它**统一返回归一化后的整数**：旧数据该列为 NULL 时响应是 `0`（= 不声明），前端不必区分 `null` 与 0。
     *
     * （契约 §53.2）加 `creatorId`（按列顺序**插在 `itemId` 之后**），共 **19 项**。
     * 它是**可空**的：`null` = 本批之前创建的历史物品（只有管理员能维护），前端据此决定是否显示
     * 「编辑 / 停用 / 启用」——判定口径是 `isAdmin || item.creatorId === 当前用户 userId`（§53.5）。
     *
     * （契约 §59）加 `attackRange` / `useRange`（按列顺序落在 `firstStrike` 与 `status` 之间），
     * 共 **21 项**。视图口径：**武器恒返回 1~99**（历史 `NULL` 归一成 **1**），**非武器恒 `null`**
     * （攻击距离不适用）；`useRange` 对任何类型都返回 **0~99**（历史 `NULL` 归一成 1；
     * 契约 §77 起 0 是合法值 = 只可以作用于自身，**不能把 0 当 null 再归一成 1**）。
     *
     * （契约 §75.3）加 `reviveEffect`（按列顺序落在 `firstStrike` 与 `attackRange` 之间），共 **22 项**。
     * 它**统一返回归一化后的整数**：旧数据该列为 NULL 时响应是 `0`（= 不拥有复活效果），
     * 前端不必区分 `null` 与 0（与 `firstStrike` 同一条视图口径）。
     *
     * （契约 §76.2 / 业务规则 §33 R1）加 `effectRange`（按列顺序落在 `useRange` 与 `iconUrl` 之间），
     * 共 **23 项**。视图口径：**任何类型都返回 0~99**（历史 `NULL` 归一成 **0** = 只作用释放点那一格）。
     *
     * 加 `iconUrl` + `iconIsDefault`（按列顺序落在 `effectRange` 与 `status` 之间），共 **25 项**。
     * `iconUrl` 是**生效值**（默认素材通用规则 §25 R4：**永不为 null**）：自定义地址，或者按
     * `itemType` 挑出来的默认图地址；`iconIsDefault` 说它是不是默认图。
     *
     * （批次 81，契约 §78.2）末尾追加 `buffs`，共 **26 项**：物品增减益行，按 `buffId` 升序；
     * **无行 = 空数组，不返回 `null`**。
     */
    public record ItemView(
            String itemId,
            String creatorId,
            String itemName,
            String itemType,
            String armorPart,
            Integer volume,
            Integer capacity,
            String itemDesc,
            String effectDesc,
            Integer healAmount,
            Integer weaponDamage,
            String handHoldMode,
            Integer stackable,
            Integer isCurrency,
            Integer firstStrike,
            /** 是否拥有复活效果（契约 §75.3）：**1 有 / 0 无**；历史 `NULL` 归一成 `0`。 */
            Integer reviveEffect,
            Integer attackRange,
            Integer useRange,
            /** 作用距离（契约 §76.2）：**0~99**（任何类型都有）；历史 `NULL` 归一成 `0`。 */
            Integer effectRange,
            /** 图标**生效值**：自定义图标，或者按物品类型补上的默认图地址（永不为 `null`，§25 R4）。 */
            String iconUrl,
            /** `true` = 这件物品**没有**自定义图标，`iconUrl` 是按类型挑的默认图（§25 R4）。 */
            boolean iconIsDefault,
            String status,
            List<ItemEffectView> effects,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /** 增减益行（契约 §78.2）：**无行 = 空数组**，不返回 `null`；按 `buffId` 升序。 */
            List<ItemBuffView> buffs) {

        static ItemView of(ItemEntity item, List<ItemEffectView> effects,
                           List<ItemBuffView> buffs) {
            return new ItemView(
                    item.getItemId(), item.getCreatorId(),
                    item.getItemName(), item.getItemType(), item.getArmorPart(),
                    item.getVolume(), item.getCapacity(), item.getItemDesc(), item.getEffectDesc(),
                    item.getHealAmount(),
                    // 视图口径：NULL → 0（契约 §44.4「视图统一返回归一化后的整数」）
                    item.getWeaponDamage() == null ? 0 : item.getWeaponDamage(),
                    // 视图口径：武器 NULL → ONE_HAND、非武器 null（契约 §49.2；归一逻辑收在 HandHoldModes）
                    HandHoldModes.of(item),
                    item.getStackable(), item.getIsCurrency(),
                    // 视图口径：NULL → 0（契约 §52.5「可选、缺省 0」）
                    item.getFirstStrike() == null ? 0 : item.getFirstStrike(),
                    // 视图口径：NULL → 0（契约 §75.3「1 有 / 0 无」，历史行按 0 读）
                    item.getReviveEffect() == null ? 0 : item.getReviveEffect(),
                    // （契约 §59）：武器 NULL → 1、非武器 null（攻击距离不适用）
                    ItemTypes.WEAPON.equals(item.getItemType())
                            ? (item.getAttackRange() == null ? 1 : item.getAttackRange())
                            : null,
                    // （契约 §59 / §77）：任何类型都返回归一化后的 0~99（NULL → 1；0 原样返回）
                    item.getUseRange() == null ? 1 : item.getUseRange(),
                    // （契约 §76.2）：NULL → 0（历史行 = 只作用释放点那一格）
                    item.getEffectRange() == null ? 0 : item.getEffectRange(),
                    // 生效值 + 是否默认（§25 R3 / R4）。**按类型选图与补默认值都在 DefaultAssets**，
                    // 不在这里重写映射：物品的默认图是七张，散开写迟早与其它调用方漂移。
                    DefaultAssets.itemIconUrl(item.getItemType(), item.getIconUrl()),
                    DefaultAssets.isDefaultItemIcon(item.getIconUrl()),
                    item.getStatus(), effects, item.getCreatedAt(), item.getUpdatedAt(),
                    buffs == null ? List.of() : buffs);
        }
    }

    // ---------- 角色持有（§26.3）----------

    /** 加物品：`quantity` 可缺省（服务层按 1 读，见 {@code CharacterItemService}）。 */
    public record AddItemRequest(String itemId, Integer quantity) {
    }

    /** 装备到六槽之一。 */
    public record EquipItemRequest(String equipSlot) {
    }

    /**
     * 需要**人工确认**的两个动作（卸下 / 移除）的请求体（契约 §95.3，批次 103）。
     *
     * 只有一项：`confirm`。缺省（不传请求体 / 不传这一项）按 `false` 读——
     * 这样老调用方（没有请求体）不会因为新增字段改变既有行为：**没有散放物品时不需要确认**，
     * 有散放物品时才会因为缺确认拿到 `40012`。
     */
    public record ConfirmRequest(Boolean confirm) {
    }

    /**
     * 一行持有记录（含它引用的物品定义的展示字段）。
     *
     * 为什么把物品字段摊进来而不只给 `itemId`：前端物品面板要显示名称 / 类型 / 体积，
     * 一次请求就够了；物品定义本身另有 `GET /api/items/{itemId}`。
     *
     * （批次 101，契约 §93.2）末尾追加 `iconUrl` / `iconIsDefault` 两项：装备区要**显示图标**，
     * 而图标是「生效值」（默认素材通用规则 §25 R3 / R4）——由服务端按 `itemType` 补默认图，
     * 前端不自己按类型拼文件名。加这两项之后，画六个装备槽**不必逐行再查**
     * `GET /api/items/{itemId}`（那会是 N+1 次请求，且拿到的仍是同一份生效值）。
     *
     * 定义物理缺失（`item == null`）时 `iconUrl` 仍**不为 null**：落到通用兜底物品图
     * （`DefaultAssets.itemIconUrl(null, null)`），与 §25 R4「生效值永不为 null」同一条口径。
     */
    public record CharacterItemView(
            String characterItemId,
            String characterId,
            String itemId,
            String itemName,
            String itemType,
            String armorPart,
            Integer volume,
            Integer capacity,
            Integer stackable,
            String equipSlot,
            Integer quantity,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            String iconUrl,
            Boolean iconIsDefault) {

        static CharacterItemView of(CharacterItemEntity row, ItemEntity item) {
            // 图标：生效值 + 是否默认图（§25 R3 / R4）。按类型选图与补默认值的唯一实现是 DefaultAssets，
            // 这里不重写映射——物品默认图有七张，散开写迟早与其它调用方漂移。
            String itemType = item == null ? null : item.getItemType();
            String customIcon = item == null ? null : item.getIconUrl();
            return new CharacterItemView(
                    row.getCharacterItemId(), row.getCharacterId(), row.getItemId(),
                    item == null ? null : item.getItemName(),
                    itemType,
                    item == null ? null : item.getArmorPart(),
                    item == null ? null : item.getVolume(),
                    item == null ? null : item.getCapacity(),
                    item == null ? null : item.getStackable(),
                    row.getEquipSlot(), row.getQuantity(), row.getStatus(),
                    row.getCreatedAt(), row.getUpdatedAt(),
                    DefaultAssets.itemIconUrl(itemType, customIcon),
                    DefaultAssets.isDefaultItemIcon(customIcon));
        }
    }

    // ---------- 战斗外使用消耗品（§39.3，契约 §39）----------

    /**
     * 战斗外使用消耗品的响应（契约 §39.3 的 `ItemUseView`，10 项）。
     *
     * 三个解释性字段：
     * - `combatStatus` 是**派生值**（§39.4 第 5 条）：治疗后生命值 > 0 → {@code FIGHTABLE}；
     *   可用消耗品 `healAmount ≥ 1`，所以正常使用后它恒为 {@code FIGHTABLE}；
     * - `quantityLeft` = 使用后剩余数量；不可堆叠行直接 `REMOVED` → 0；
     * - `characterItemStatus` = 使用后的持有行状态（`HELD` / `REMOVED`）。
     */
    public record ItemUseView(
            String characterItemId,
            String characterId,
            String itemId,
            String itemName,
            Integer healAmount,
            Integer healthBefore,
            Integer healthAfter,
            String combatStatus,
            Integer quantityLeft,
            String characterItemStatus) {
    }

    // ---------- 仓库取货到卡（§31.4，契约 §31）----------

    /**
     * 取货到卡 `{characterId, quantity}`：从**本人仓库**的一行取出若干件，加到**本人角色卡**上。
     *
     * `quantity` 可缺省（服务层按 1 读，与加物品同一口径）；实际范围校验是
     * `1 ≤ quantity ≤ 仓库行数量`（`40000`），由仓库服务在扣减时判（`WarehouseService#takeOut`）。
     */
    public record TakeOutToCharacterRequest(String characterId, Integer quantity) {
    }

    /**
     * 持有列表 + 汇总（契约 §26.3 的 GET）。
     *
     * `backpackCapacity` = **已装备的那件背包**的 `T_ITEM.capacity`；没有装备背包时为 `null`
     * （不是 0——「没有背包」与「背包容量为 0」是两件事，§5.4 第 6 条）。
     * `looseVolume` = 散放物品体积之和 `Σ(volume × quantity)`，即占用了多少背包容量。
     */
    public record CharacterItemsView(
            Integer backpackCapacity,
            Long looseVolume,
            List<CharacterItemView> items) {
    }
}
