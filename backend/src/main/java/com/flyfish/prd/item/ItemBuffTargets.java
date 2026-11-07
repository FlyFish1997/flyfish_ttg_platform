package com.flyfish.prd.item;

/**
 * 物品增减益行的**作用对象**码值，对应字典 {@code ITEM_BUFF_TARGET}（契约 §78.1）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字
 * （与 {@code ItemTypes} / {@code HoldStatuses} 同一条纪律）：
 * 只有两个码值，写入口按字典校验取值，读侧按字典取中文标签。
 */
public final class ItemBuffTargets {

    /** 字典类型编码——校验「作用对象取值」与读侧取标签时用。 */
    public static final String DICT_TYPE = "ITEM_BUFF_TARGET";

    /** 自身：挂到**使用者**身上（业务规则 §35 R3 / R5）。 */
    public static final String SELF = "SELF";

    /**
     * 被使用对象：挂到物品的主目标 / 作用范围内的对象（业务规则 §35 R5 / R6）。
     *
     * 用户规则 8 / 契约 §78.2 第 9 条：取它时**作用时点固定为 {@link ItemBuffTimings#USE}**，
     * 后端归一、不报错。
     */
    public static final String USE_TARGET = "USE_TARGET";

    private ItemBuffTargets() {
    }
}
