package com.flyfish.prd.item;

/**
 * 角色持有物品状态码值，对应字典 {@code HOLD_STATUS}（契约 §26.3 / §5.4 第 7 条）。
 *
 * 「装备 / 卸下」由 {@code equip_slot} 表达，「还拥有 / 已移除」由这一列表达——
 * **两个维度分开**，避免同一件事有两个来源。
 *
 * 移除 = {@link #REMOVED} **且同时清空 `equip_slot`**（应用层校验第 12 条），
 * **不物理删除**：一行记录留着，将来「出售 / 支付走哪条记录路径」（Q-27 / Q-28）
 * 要在此基础上扩展。
 */
public final class HoldStatuses {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "HOLD_STATUS";

    /** 持有中：列表只出这一种。 */
    public static final String HELD = "HELD";

    /** 已移除：「丢弃」语义。数量归零即移除，本批不做「用掉」。 */
    public static final String REMOVED = "REMOVED";

    private HoldStatuses() {
    }
}
