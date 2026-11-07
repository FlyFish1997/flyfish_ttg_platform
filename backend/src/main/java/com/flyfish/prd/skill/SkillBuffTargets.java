package com.flyfish.prd.skill;

/**
 * 技能增减益行的**作用对象**码值，对应字典 {@code SKILL_BUFF_TARGET}（契约 §78.1）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码里引用它时的名字
 * （与 {@code BuffCategories} / {@code CharacterStatuses} 同一条纪律）：
 * 只有两个码值，写入口按字典校验取值，读侧按字典取中文标签。
 */
public final class SkillBuffTargets {

    /** 字典类型编码——校验「作用对象取值」与读侧取标签时用。 */
    public static final String DICT_TYPE = "SKILL_BUFF_TARGET";

    /** 自身：挂到**施放者**身上（业务规则 §35 R5 / R6）。 */
    public static final String SELF = "SELF";

    /** 被施放对象：挂到技能的主目标 / 作用范围内的对象（业务规则 §35 R5 / R6）。 */
    public static final String CAST_TARGET = "CAST_TARGET";

    private SkillBuffTargets() {
    }
}
