package com.flyfish.prd.character;

/**
 * 角色**上限公式**需要的「常驻三路属性修正」来源（契约 §89 / 业务规则 §41）。
 *
 * <p>为什么要有这个接口：上限公式的唯一实现是 {@link CharacterCapService}（`character` 包），
 * 而「天赋 EFFECTIVE 行 + 已装配被动技能 + 已装备物品」的求和实现在 `characterability` 包
 * （{@code EffectiveAttributeService#residentSumsWithoutState}，那里已经有「哪些来源计入常驻」的
 * 唯一一份过滤条件）。如果 `character` 直接依赖 `characterability`，两个包就互相依赖。
 * 所以在这里只声明一个**反向接口**：`characterability` 侧实现它，`character` 侧只认接口。
 *
 * <p>实现方：{@code com.flyfish.prd.characterability.EffectiveAttributeService}。
 */
public interface CharacterCapModifierSource {

    /** 对应属性的常驻修正（单位与属性相同；不含临时状态 / 战斗增益）。 */
    record Modifiers(int constitution, int spirit) {

        /** 无来源时的零修正（新建卡、无角色 id 时用）。 */
        public static final Modifiers ZERO = new Modifiers(0, 0);
    }

    /**
     * 该角色**对应属性**的常驻三路修正：天赋 `EFFECTIVE` 行 + 已装配被动技能 + 已装备物品。
     *
     * @param characterId 实际角色卡 id；空 / 不存在返回 {@link Modifiers#ZERO}
     */
    Modifiers residentModifiersOf(String characterId);
}
