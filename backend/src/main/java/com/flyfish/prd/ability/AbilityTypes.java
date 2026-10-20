package com.flyfish.prd.ability;

/**
 * 自带能力清单行 / 能力类型码值，对应字典 {@code ABILITY_TYPE}（批次 29，契约 §36.2）。
 *
 * `T_RACE_ABILITY` / `T_PROFESSION_ABILITY` 两张表的 `ability_type` 只有这两个取值：
 * `TALENT` 指向 `T_TALENT.talent_id`、`SKILL` 指向 `T_SKILL.skill_id`——
 * 一张清单表同时放天赋与技能，靠这一列分流，不建两张表（§36.2 的表设计）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码引用码值时的名字。
 */
public final class AbilityTypes {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "ABILITY_TYPE";

    public static final String TALENT = "TALENT";
    public static final String SKILL = "SKILL";

    private AbilityTypes() {
    }
}
