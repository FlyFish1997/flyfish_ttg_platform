package com.flyfish.prd.characterability;

/**
 * 角色技能行的状态码值，对应字典 {@code SKILL_HOLD_STATUS}（契约 §26 起使用，见契约 §37）。
 *
 * 语义（契约 §37.3）：技能**可拆装**——{@link #EQUIPPED} = 已装配、{@link #UNEQUIPPED} = 已拆下。
 * 「拆下」不是删除（本批**不提供收回**）；刷新同步只会把「来源不在了」的行置拆下（§37.4 第 3 条），
 * 而装配 / 拆下由卡主显式操作，且装配数受职业 `skill_slot_limit` 约束（校验第 52 条）。
 */
public final class SkillHoldStatuses {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "SKILL_HOLD_STATUS";

    /** 已装配（计入装配数上限）。 */
    public static final String EQUIPPED = "EQUIPPED";

    /** 已拆下。 */
    public static final String UNEQUIPPED = "UNEQUIPPED";

    private SkillHoldStatuses() {
    }
}
