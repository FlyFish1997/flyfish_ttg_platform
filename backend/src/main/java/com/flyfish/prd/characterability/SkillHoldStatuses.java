package com.flyfish.prd.characterability;

/**
 * 角色技能行的状态码值，对应字典 {@code SKILL_HOLD_STATUS}（契约 §26 起使用，见契约 §37）。
 *
 * <p>语义（契约 **§94**，2026-11-17 起）：**授予即装配**——
 * {@link #EQUIPPED} = **已授予 / 已装配**（行存在就占一个技能槽），
 * {@link #UNEQUIPPED} = **已解除授予**（不再拥有它，腾出槽位；行保留以便重新授予时复用）。
 * 判「已拥有」只看 {@link #EQUIPPED}；解除后可重新授予，旧行被重新激活（不再 40934）。
 * 刷新同步把「来源不在了」的行置为 {@link #UNEQUIPPED}（§37.4 第 3 条 / §94.3）。
 */
public final class SkillHoldStatuses {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "SKILL_HOLD_STATUS";

    /** 已授予（= 已装配，占用技能槽）。 */
    public static final String EQUIPPED = "EQUIPPED";

    /** 已解除授予（不再拥有，可重新授予）。 */
    public static final String UNEQUIPPED = "UNEQUIPPED";

    private SkillHoldStatuses() {
    }
}
