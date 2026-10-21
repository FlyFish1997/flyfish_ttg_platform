package com.flyfish.prd.battle;

/**
 * 行动类型码值（字典 {@code BATTLE_ACTION_TYPE}）。
 *
 * 批次 8 只产出 {@link #MOVE} 与 {@link #SKILL_DAMAGE}；{@link #WEAPON_DAMAGE} 是**占位码值**
 * ——武器伤害仍不产出，接口收到它要给 `40000`（契约 §16.2 / §16.5）。
 *
 * 批次 32（D53，契约 §39.3）追加 {@link #ITEM_USE} 与 {@link #SKILL_CAST}：
 * 走**既有** `POST /api/battles/{battleId}/actions`，分别用 `characterItemId` / `skillId`。
 */
public final class BattleActionTypes {

    public static final String MOVE = "MOVE";
    public static final String SKILL_DAMAGE = "SKILL_DAMAGE";
    /** 占位：批次 8 不产出（批次 32 也不产出）。 */
    public static final String WEAPON_DAMAGE = "WEAPON_DAMAGE";

    /** 使用物品（批次 32 / §39.3）：`item_id` + 目标治疗前后生命值写进行动记录。 */
    public static final String ITEM_USE = "ITEM_USE";

    /** 施放技能（批次 32 / §39.3）：`skill_id` 与目标写进行动记录，伤害 / 生命字段留空。 */
    public static final String SKILL_CAST = "SKILL_CAST";

    private BattleActionTypes() {
    }
}
