package com.flyfish.prd.damage;

/**
 * 伤害来源（契约 §110 / 业务规则 §62）：伤害结算管理器只按来源记账与留痕，不按来源改结算规则。
 *
 * 本批真正会产伤害的只有 {@link #SKILL} 与 {@link #WEAPON}；{@link #TALENT} / {@link #ITEM} /
 * {@link #BUFF} 先把入口留出来，出现对应伤害数据时直接走同一条结算，不需要再写第四份扣血代码。
 */
public enum DamageSource {
    /** 技能伤害（`SKILL_DAMAGE`）。 */
    SKILL,
    /** 天赋带来的伤害（预留：当前没有天赋产伤害的数据列）。 */
    TALENT,
    /** 物品带来的伤害（预留：物品当前只有治疗，没有伤害字段）。 */
    ITEM,
    /** 武器攻击（`WEAPON_DAMAGE`）。 */
    WEAPON,
    /** 增减益带来的伤害（预留：增减益当前只改属性，不直接扣血）。 */
    BUFF
}
