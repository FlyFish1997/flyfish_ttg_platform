package com.flyfish.prd.battle;

/**
 * 行动类型码值（字典 {@code BATTLE_ACTION_TYPE}）。
 *
 * **本批只产出 {@link #MOVE} 与 {@link #SKILL_DAMAGE}**；{@link #WEAPON_DAMAGE} 是**占位码值**
 * ——武器伤害留到物品批次，接口收到它要给 `40000`（契约 §16.2 / §16.5）。
 */
public final class BattleActionTypes {

    public static final String MOVE = "MOVE";
    public static final String SKILL_DAMAGE = "SKILL_DAMAGE";
    /** 占位：批次 8 不产出。 */
    public static final String WEAPON_DAMAGE = "WEAPON_DAMAGE";

    private BattleActionTypes() {
    }
}
