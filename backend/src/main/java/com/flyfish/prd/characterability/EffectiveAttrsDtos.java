package com.flyfish.prd.characterability;

import java.util.List;

/**
 * 角色卡有效属性接口的传输对象（批次 33 / D54，契约 §40.3）。
 *
 * 三个刻意的形状选择：
 *
 * 1. **`base` / `effective` 同形**（五项属性），前端可以逐项做差显示「加成多少」，
 *    不必自己从 `modifiers` 里再求和一遍；
 * 2. **`modifiers` 每行一个来源 × 一个属性**（`{sourceType, sourceId, sourceName, attrCode, value}`），
 *    来源名是**查定义表摊进来的展示字段**：详情页要显示「力量武器 · 力量 +3」，一次请求就够；
 * 3. **`effective` 与 `modifiers` 同一次计算产出**（不封顶、不取整）：两边永远对得上，
 *    不会出现「明细里有一行、汇总里没算」这种两处各算一遍才会有的漂移。
 *
 * 视图**不含本场战斗增益**（契约 §40.3 末条）：增益是临时来源，只体现在战斗公式里。
 */
public final class EffectiveAttrsDtos {

    private EffectiveAttrsDtos() {
    }

    /**
     * 五项属性（与 `T_CHARACTER` 五列同名同义、顺序一致：力量 / 体质 / 精神 / 敏捷 / 魅力）。
     *
     * `base` 与 `effective` 都用它：历史空值按 0 读（契约 §40.3「历史空值按 0 读」）。
     */
    public record AttrValues(int strength, int constitution, int spirit, int agility, int charm) {

        public static final AttrValues ZERO = new AttrValues(0, 0, 0, 0, 0);

        /** 逐项相加（`effective` = `base` + 全部 `modifiers` 求和）。 */
        public AttrValues plus(AttrValues other) {
            return new AttrValues(
                    strength + other.strength(),
                    constitution + other.constitution(),
                    spirit + other.spirit(),
                    agility + other.agility(),
                    charm + other.charm());
        }
    }

    /**
     * 一条属性来源明细（契约 §40.3 的 `EffectiveAttrModifierView`；批次 34 / §41.3 加 `remainingRounds`）。
     *
     * `sourceType ∈ {TALENT, SKILL, ITEM, STATE}`；`sourceName` 取**天赋名 / 技能名 / 物品名 / 状态来源名**
     * （角色状态显示其来源技能名）；`value` 可为负；**`value = 0` 的行不返回**（§40.3）。
     *
     * `remainingRounds` **只在 `sourceType = STATE` 时非空**（该状态的剩余回合）；
     * 天赋 / 被动技能 / 物品是常驻来源，无法表示「回合」，一律 `null`。
     */
    public record EffectiveAttrModifierView(
            String sourceType,
            String sourceId,
            String sourceName,
            String attrCode,
            int value,
            Integer remainingRounds) {
    }

    /**
     * 角色卡有效属性视图（契约 §40.3 的 `EffectiveAttrsView`）：
     * `{characterId, base, modifiers, effective}`。
     *
     * `modifiers` 按 `sourceType`（TALENT → SKILL → ITEM → STATE）再按 `sourceId` 升序
     * （§40.3 + 批次 34 / §41.3）；`effective` = `base` + 全部 `modifiers` 求和，**不做上限裁剪**。
     */
    public record EffectiveAttrsView(
            String characterId,
            AttrValues base,
            List<EffectiveAttrModifierView> modifiers,
            AttrValues effective) {
    }
}
