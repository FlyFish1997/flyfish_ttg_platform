package com.flyfish.prd.item;

/**
 * 属性主体类型码值，对应字典 {@code ATTR_OWNER_TYPE}（批次 18：契约 §5.4 第 1、2 条）。
 *
 * `T_ATTR_VALUE` 是**多态**子表：`owner_type` + `owner_id` 指向「属性挂在谁身上」。
 * 映射是**按 owner_type 分流属性码值字典**的：
 *
 * | owner_type | 属性码值字典 | 本批谁在写 |
 * |---|---|---|
 * | `MAP` / `MAP_CELL` / `BUILDING_CELL` / `MAP_BUILDING_CELL` | `MAP_ATTR` | 地图模块本批**不开放**写入口 |
 * | `CHARACTER` | `CHAR_ATTR` | 本批无写入口（物品效果只挂 ITEM） |
 * | `ITEM` | `CHAR_ATTR` | **本类**（物品定义 `effects`） |
 *
 * 这里只给 {@link #ITEM} 起名字：地图类四个码值散布在战斗模块的 SQL 里（历史原因），
 * 本批不重构它们；`CHARACTER` 本批没有写入方，等角色数值修正落地时再补。
 *
 * ⚠️ **不加 `RACE`**：种族值真源是 {@code T_RACE_ATTR} 五列，再进这里就是同一个事实两个来源。
 */
public final class AttrOwnerTypes {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "ATTR_OWNER_TYPE";

    /** 物品自身固有效果——本批唯一的新写入方。 */
    public static final String ITEM = "ITEM";

    private AttrOwnerTypes() {
    }
}
