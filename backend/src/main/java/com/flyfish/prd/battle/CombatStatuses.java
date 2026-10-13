package com.flyfish.prd.battle;

/**
 * 战役内战斗状态码值（字典 {@code CAMPAIGN_COMBAT_STATUS}）——落在
 * `T_CAMPAIGN_CHARACTER.combat_status` 上，**按战役记**。
 *
 * 刻意只有两个码值：生命值归零 → {@link #UNFIGHTABLE}，可由物品 / 技能恢复。
 * **不新增「阵亡 / 退役」**（用户明确不要，决策 34）。
 */
public final class CombatStatuses {

    /** 可战斗——参战前 / 被恢复后的默认值。 */
    public static final String FIGHTABLE = "FIGHTABLE";
    /** 不可战斗——生命值归零即置；不得再发起战斗行动（校验第 39 条 → 40916）。 */
    public static final String UNFIGHTABLE = "UNFIGHTABLE";

    private CombatStatuses() {
    }
}
