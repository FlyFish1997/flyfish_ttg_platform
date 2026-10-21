package com.flyfish.prd.item;

/**
 * 物品类型码值，对应字典 {@code ITEM_TYPE}（契约 §26.2）。
 *
 * 与 {@code CharacterKinds} / {@code CharacterStatuses} 同理：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字。
 *
 * 字典里有七个码值（武器 / 防具 / 背包 / 消耗品 / 材料 / 货币 / 其他），但**代码只给用得上的
 * 起名字**：{@code MATERIAL} / {@code OTHER} 在本批没有任何分支依赖（它们既不能上槽，
 * 也不改变背包语义），写入口按字典校验即可。{@code CONSUMABLE} 在批次 32 起有规则依赖
 * （唯一能「使用」、唯一能 `heal_amount > 0` 的类型，契约 §39 / 校验第 57 条），所以补了名字。
 *
 * 批次 25（D41，契约 §32.2）加 {@link #CURRENCY}：它是 `T_ITEM.is_currency = 1` 的**双条件**
 * 另一半（应用层校验第 47 条），也是价格 / 交易的「钱」判定——所以必须有名字。
 */
public final class ItemTypes {

    /** 字典类型编码——校验「物品类型取值」时用。 */
    public static final String DICT_TYPE = "ITEM_TYPE";

    /** 武器：只能上左右手槽（§5.4 第 8 条）。 */
    public static final String WEAPON = "WEAPON";

    /** 防具：只能上头部 / 上身 / 下身槽，且槽位要与 {@code armor_part} 对应。 */
    public static final String ARMOR = "ARMOR";

    /**
     * 背包：能装东西的特殊物品。**只有它能填 {@code capacity}**，也只有它能上背包槽；
     * 它是「没有背包时仍可散放」的唯一豁免（否则角色永远没法起步）。
     */
    public static final String BACKPACK = "BACKPACK";

    /**
     * 消耗品：批次 32（D53，契约 §39.2 / 校验第 57 条）起是**唯一能 `heal_amount > 0` 的类型**，
     * 也是战斗内外「使用物品」唯一的合法类型（其它类型 → `40018`）。
     *
     * 本批消耗品只做**治疗**一种效果（§39.1 不做解毒 / 加属性 / 加体力）；
     * 已装备物品的属性修正仍走批次 31 的「有效属性」路径，使用物品不施加属性修正。
     */
    public static final String CONSUMABLE = "CONSUMABLE";

    /**
     * 货币：`T_ITEM.is_currency = 1` 的物品必须且只能是这个类型（批次 25，校验第 47 条）。
     *
     * 货币体积 0、可堆叠、不可装备；价格表 `T_ITEM_PRICE.currency_item_id` 指向的就是它。
     */
    public static final String CURRENCY = "CURRENCY";

    private ItemTypes() {
    }
}
