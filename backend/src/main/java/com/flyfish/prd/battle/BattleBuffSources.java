package com.flyfish.prd.battle;

/**
 * 增益来源类别码值，对应字典 {@code BATTLE_BUFF_SOURCE}（批次 31 / D42，契约 §38.2 / §38.3）。
 *
 * 本批**不做技能施放 / 物品使用端点**：增益由店家手动施加，
 * `source_id` 只是「来源定义」的引用（技能存 `skill_id`、物品存 `item_id`），
 * 施加时校验该定义**真实存在且启用**。
 */
public final class BattleBuffSources {

    /** 字典类型编码——校验 `sourceType` 时用。 */
    public static final String DICT_TYPE = "BATTLE_BUFF_SOURCE";

    public static final String SKILL = "SKILL";
    public static final String ITEM = "ITEM";

    private BattleBuffSources() {
    }
}
