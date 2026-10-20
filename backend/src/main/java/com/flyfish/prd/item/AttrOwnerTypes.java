package com.flyfish.prd.item;

/**
 * 属性主体类型码值，对应字典 {@code ATTR_OWNER_TYPE}（批次 18：契约 §5.4 第 1、2 条；
 * 批次 29 追加天赋 / 技能两个码值，契约 §36.1 / §36.2）。
 *
 * `T_ATTR_VALUE` 是**多态**子表：`owner_type` + `owner_id` 指向「属性挂在谁身上」。
 * 映射是**按 owner_type 分流属性码值字典**的：
 *
 * | owner_type | 属性码值字典 | 谁在写 |
 * |---|---|---|
 * | `MAP` / `MAP_CELL` / `BUILDING_CELL` / `MAP_BUILDING_CELL` | `MAP_ATTR` | 地图模块（历史 SQL，本批不重构） |
 * | `CHARACTER` | `CHAR_ATTR` | 本批无写入口（角色数值修正另批） |
 * | `ITEM` | `CHAR_ATTR` | {@code ItemService}（物品定义 `effects`） |
 * | `TALENT` | `CHAR_ATTR` | {@code TalentService}（天赋定义 `effects`，批次 29） |
 * | `SKILL` | `CHAR_ATTR` | {@code SkillService}（技能定义 `effects`，批次 29） |
 *
 * ⚠️ **不加 `RACE`**：种族值真源是 {@code T_RACE_ATTR} 五列，再进这里就是同一个事实两个来源。
 */
public final class AttrOwnerTypes {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "ATTR_OWNER_TYPE";

    /** 物品自身固有效果（批次 18 起）。 */
    public static final String ITEM = "ITEM";

    /**
     * 天赋自身固有效果（批次 29，契约 §36.1）：属性码取字典 {@code CHAR_ATTR}。
     * 本批只写 / 读定义层，战斗里「天赋修正」仍按 0 计（§36.6 效力边界 ③）。
     */
    public static final String TALENT = "TALENT";

    /** 技能自身固有效果（批次 29，契约 §36.1）：与 {@link #TALENT} 同形（`CHAR_ATTR`）。 */
    public static final String SKILL = "SKILL";

    private AttrOwnerTypes() {
    }
}
