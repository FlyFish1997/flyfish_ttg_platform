package com.flyfish.prd.item;

/**
 * 装备槽码值，对应字典 {@code EQUIP_SLOT}（契约 §26.3 / §5.4 第 8 条）。
 *
 * 角色卡上的六个位置**不是六列**，而是 {@code T_CHARACTER_ITEM.equip_slot} 的六个码值；
 * 散放在背包里的物品这一列**留空**——这也是唯一约束 {@code uq_t_character_item_slot}
 * （{@code character_id, equip_slot}）不拦散放物品的原因（NULL 不参与唯一比较）。
 *
 * ⚠️ 唯一约束**不带 status**：已移除的行若还留着槽位，会把那个槽永久占死，
 * 所以「移除必须同时清槽」（应用层校验第 12 条）不是洁癖，是约束逼出来的口径。
 */
public final class EquipSlots {

    /** 字典类型编码——校验「装备槽取值」时用。 */
    public static final String DICT_TYPE = "EQUIP_SLOT";

    /** 背包槽：只放背包类物品；它的 {@code T_ITEM.capacity} 就是背包容量的真源。 */
    public static final String BACKPACK = "BACKPACK";

    /**
     * 左手槽 / 右手槽：只放**武器**。两把单手武器可同时装备靠这两个槽天然成立；
     * 契约 §49 起**双手武器占两个槽**（契约 §49.3 / 校验第 65 条）——判定由
     * 「持有中的手部行 + `T_ITEM.hand_hold_mode`」推导，**不写第二行、不加占用列**，
     * 见 {@link HandHoldModes} 与 {@link CharacterItemService#equip}。
     */
    public static final String LEFT_HAND = "LEFT_HAND";
    public static final String RIGHT_HAND = "RIGHT_HAND";

    /** 头部 / 上身 / 下身槽：只放**对应部位**的防具（{@link ArmorParts}）。 */
    public static final String HEAD = "HEAD";
    public static final String BODY = "BODY";
    public static final String LEG = "LEG";

    private EquipSlots() {
    }
}
