package com.flyfish.prd.item;

/**
 * 角色与物品属性码值，对应字典 {@code CHAR_ATTR}（批次 18 新增，契约 §5.4 第 1 条）。
 *
 * `T_ATTR_VALUE.attr_code` 按 `owner_type` **分流**：地图类四个 owner 用 `MAP_ATTR`，
 * `CHARACTER` / `ITEM` 用这张 `CHAR_ATTR`。一张字典不混两种语义。
 *
 * 字典的五个码值就是角色卡的五个属性（`STRENGTH` / `CONSTITUTION` / `SPIRIT` /
 * `AGILITY` / `CHARM`，与 `T_CHARACTER` 五列同名同义），物品效果以「属性 × 数值」的
 * 形式引用它们，不新建列、不把属性摊成列名。
 *
 * 代码里**刻意没有再给五个码值各写一个常量**：本批没有任何分支依赖具体是哪一个属性
 * （校验只问「在不在 CHAR_ATTR 里」），先造五个没人引用的名字只会变成第二份容易漂移的真源。
 * 真源始终是 {@code tools/schema/seeds/dict.json}，运行时经 {@code DictService#requireCode} 校验。
 *
 * 本批**只存不算**（§5.4 第 9 条）：物品修正写进属性表、能从详情读出，
 * 但**不参与战斗计算**（`BattleService` 的「物品修正本批取 0」一字不变）。
 */
public final class CharAttrs {

    /** 字典类型编码——校验 {@code effects[].attrCode} 时用。 */
    public static final String DICT_TYPE = "CHAR_ATTR";

    private CharAttrs() {
    }
}
