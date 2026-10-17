package com.flyfish.prd.item;

/**
 * 防具部位码值，对应字典 {@code ARMOR_PART}（契约 §26.2）。
 *
 * 真源是 {@code tools/schema/seeds/dict.json}。三个码值与三个防具槽（{@link EquipSlots#HEAD}
 * / {@link EquipSlots#BODY} / {@link EquipSlots#LEG}）**同名**是设计使然：槽位匹配就是
 * 「{@code armor_part} 与槽位码值相等」，不需要一张对照表（§5.4 第 8 条）。
 */
public final class ArmorParts {

    /** 字典类型编码——校验「防具部位取值」时用。 */
    public static final String DICT_TYPE = "ARMOR_PART";

    /** 头部：只上头槽。 */
    public static final String HEAD = "HEAD";

    /** 上身：只上上身槽。 */
    public static final String BODY = "BODY";

    /** 下身：只上下身槽。 */
    public static final String LEG = "LEG";

    private ArmorParts() {
    }
}
