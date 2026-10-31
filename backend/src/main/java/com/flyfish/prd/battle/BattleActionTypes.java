package com.flyfish.prd.battle;

/**
 * 行动类型码值（字典 {@code BATTLE_ACTION_TYPE}）。
 *
 * 批次 8 只产出 {@link #MOVE} 与 {@link #SKILL_DAMAGE}；{@link #WEAPON_DAMAGE} 在批次 8 ~ 36 是
 * **占位码值**（接口收到它给 `40000`），**批次 37（契约 §44.3）起落地为真实行动**：
 * 用可选 `characterItemId` 选武器、空手时武器修正按 0。
 *
 * 批次 32（D53，契约 §39.3）追加 {@link #ITEM_USE} 与 {@link #SKILL_CAST}：
 * 分别用 `characterItemId` / `skillId`；批次 53（契约 §58）起动作唯一入口是
 * `POST /api/campaigns/{campaignId}/actions`（`POST /battles/{id}/actions` 已删除）。
 *
 * 批次 49（契约 §54.6）追加 {@link #SAY}：`sayText` + 可选目标，字典 `BATTLE_ACTION_TYPE` 同步
 * 追加第 6 个码值（「对话」）；码值集合的唯一定义点是 {@link #ALL}。
 */
public final class BattleActionTypes {

    public static final String MOVE = "MOVE";
    public static final String SKILL_DAMAGE = "SKILL_DAMAGE";

    /** 武器伤害（批次 37 / §44.3）：`item_id` 记所用武器的定义 ID，空手留空。 */
    public static final String WEAPON_DAMAGE = "WEAPON_DAMAGE";

    /** 使用物品（批次 32 / §39.3）：`item_id` + 目标治疗前后生命值写进行动记录。 */
    public static final String ITEM_USE = "ITEM_USE";

    /** 施放技能（批次 32 / §39.3）：`skill_id` 与目标写进行动记录，伤害 / 生命字段留空。 */
    public static final String SKILL_CAST = "SKILL_CAST";

    /**
     * 对话（批次 49 / 契约 §54.6）：`say_text` 记录台词（trim 后 1~500），目标**可选**；
     * 与移动同级——**算一次行动**（写本行即代表本回合已行动）。
     */
    public static final String SAY = "SAY";

    /**
     * 结束回合（批次 50 / 契约 §55.3）：把「这一回合交给下一位」的动作**显式化**。
     *
     * 为什么需要它：批次 49 把「本回合有过行动记录」当成回合结束的判据，
     * 于是**同一角色一回合只能做一个动作**（用户 2026-10-29 手测发现，待办 D76 ①）。
     * 从一个动作制改成「多次动作 + 显式交棒」后，回合推进的判据只能是这个动作本身。
     *
     * 它**不消耗任何资源**（体力 / 职业点 / 心灵点都不动），也不写目标 / 坐标类字段。
     */
    public static final String END_TURN = "END_TURN";

    /** 全部合法码值（`execute` 的分派清单；`BATTLE_ACTION_TYPE` 字典 7 个码值逐一对应）。 */
    public static final java.util.List<String> ALL = java.util.List.of(
            MOVE, SKILL_DAMAGE, WEAPON_DAMAGE, ITEM_USE, SKILL_CAST, SAY, END_TURN);

    private BattleActionTypes() {
    }
}
