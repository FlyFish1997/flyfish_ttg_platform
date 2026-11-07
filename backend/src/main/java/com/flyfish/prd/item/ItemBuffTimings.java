package com.flyfish.prd.item;

/**
 * 物品增减益行的**作用时点**码值，对应字典 {@code ITEM_BUFF_TIMING}（契约 §78.1）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字，
 * 与 {@code ItemBuffTargets} 是同一种「码值不散落在各处」的常量入口。
 *
 * 两个时点对应两条完全不同的运行时链路（业务规则 §35 R3 / R5）：
 * {@link #HOLD} 只在**战役回合开始**挂载（持有该物品即满足），
 * {@link #USE} 在**使用物品**时挂载（作用于自身的行还要立即结算一次）。
 */
public final class ItemBuffTimings {

    /** 字典类型编码——校验「作用时点取值」与读侧取标签时用。 */
    public static final String DICT_TYPE = "ITEM_BUFF_TIMING";

    /** 持有：回合开始挂载（`T_CHARACTER_ITEM.status = HELD`，不限装备槽；业务规则 §35 R3）。 */
    public static final String HOLD = "HOLD";

    /** 使用：使用物品时挂载；`targetType = USE_TARGET` 时**固定**为本值（用户规则 8）。 */
    public static final String USE = "USE";

    private ItemBuffTimings() {
    }
}
