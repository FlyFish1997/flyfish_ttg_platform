package com.flyfish.prd.battle;

/**
 * 本批**恒为 0** 的修正项**留位**（用户逐字口径：批次 8「天赋修正 / 武器修正 / 物品修正」
 * 一律取 0，接口留位；契约 §16.2 第 5 步、[`业务规则契约.md`](../../../../../../../../../docs/业务规则契约.md) §4.2）。
 *
 * 为什么做成一个 record 而不是直接写 0：
 *
 * 1. **算式里留位**——命中的三项修正与伤害的三项修正都从这些参数进来，将来天赋 / 武器 /
 *    物品模块接上时**只改取值处，公式一个字不动**；
 * 2. **可被注入式实验打红**——把 {@link #ZERO} 换成非 0 值（或把某一项写死成非 0），
 *    公式用例必须变红；如果它们只是字面量 `0`，这类实验就无从下手。
 *
 * 另外两个**没有数值来源**的项也以参数形式留位、本批取 0：
 * `技能基础伤害`（技能情况；`T_SKILL` 只有 `effect_desc` 文本）与
 * `目标减伤`（§3.3 公式里的 `− 目标减伤`，契约 §16.2 第 5 步）。
 * 注意：**公式里没有「物品修正」这一项**——它在 `T_CHARACTER` 的体力 / 职业点上限公式里才出现
 * （§3.5），所以这个 record 同时服务两处算式。
 *
 * 批次 37（契约 §44）起「武器修正」**有了真实来源**：`WEAPON_DAMAGE` 行动从所选武器的
 * `T_ITEM.weapon_damage` 取值（空手按 0），不再经过这个 record 的 `weaponModifier`。
 * 该字段保持 0 只服务**仍无来源**的算式（例如 `SKILL_DAMAGE` 的武器修正一项，§44.7 效力边界 ⑤
 * 要求技能公式一字不改），不是「忘了接」。
 *
 * 批次 47（契约 §52）起「**必然先手**」也不再是这里的占位布尔：四路来源（天赋 / 技能 / 物品 /
 * 本场增益）已由 {@link BattleService#hasGuaranteedInitiative} 直接查询落实（§52.3），
 * 原来的 `GUARANTEED_INITIATIVE_SOURCE_AVAILABLE = false` 已**删除**——留着它只会让
 * 「本批恒走第 2 步」的旧口径继续骗人。目标减免里的 `DEFENSE` 同样不进本 record：
 * 它和 `DAMAGE_REDUCTION` 一起从目标格读（§52.4 / {@code BattleService.CellBonus}）。
 */
public record BattleModifiers(int talentModifier, int weaponModifier, int itemModifier,
                              int skillBaseDamage, int targetDamageReduction) {

    /** 本批的唯一取值：全 0。 */
    public static final BattleModifiers ZERO = new BattleModifiers(0, 0, 0, 0, 0);
}
