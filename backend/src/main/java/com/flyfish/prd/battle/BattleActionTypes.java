package com.flyfish.prd.battle;

/**
 * 行动类型码值（字典 {@code BATTLE_ACTION_TYPE}）。
 *
 * 契约 §16 只产出 {@link #MOVE} 与 {@link #SKILL_DAMAGE}；{@link #WEAPON_DAMAGE} 在 §16 ~ §43 是
 * **占位码值**（接口收到它给 `40000`），**（契约 §44.3）起落地为真实行动**：
 * 用可选 `characterItemId` 选武器、空手时武器修正按 0。
 *
 * （D53，契约 §39.3）追加 {@link #ITEM_USE} 与 {@link #SKILL_CAST}：
 * 分别用 `characterItemId` / `skillId`（契约 §58）起动作唯一入口是
 * `POST /api/campaigns/{campaignId}/actions`（`POST /battles/{id}/actions` 已删除）。
 *
 * （契约 §54.6）追加 {@link #SAY}：`sayText` + 可选目标，字典 `BATTLE_ACTION_TYPE` 同步
 * 追加第 6 个码值（「对话」）；码值集合的唯一定义点是 {@link #ALL}。
 */
public final class BattleActionTypes {

    public static final String MOVE = "MOVE";
    public static final String SKILL_DAMAGE = "SKILL_DAMAGE";

    /** 武器伤害（§44.3）：`item_id` 记所用武器的定义 ID，空手留空。 */
    public static final String WEAPON_DAMAGE = "WEAPON_DAMAGE";

    /** 使用物品（§39.3）：`item_id` + 目标治疗前后生命值写进行动记录。 */
    public static final String ITEM_USE = "ITEM_USE";

    /** 施放技能（§39.3）：`skill_id` 与目标写进行动记录，伤害 / 生命字段留空。 */
    public static final String SKILL_CAST = "SKILL_CAST";

    /**
     * 对话（契约 §54.6）：`say_text` 记录台词（trim 后 1~500），目标**可选**；
     * 与移动同级——**算一次行动**（写本行即代表本回合已行动）。
     */
    public static final String SAY = "SAY";

    /**
     * 结束回合（契约 §55.3）：把「这一回合交给下一位」的动作**显式化**。
     *
     * 为什么需要它：契约 §54 把「本回合有过行动记录」当成回合结束的判据，
     * 于是**同一角色一回合只能做一个动作**（用户 2026-10-29 手测发现，待办 D76 ①）。
     * 从一个动作制改成「多次动作 + 显式交棒」后，回合推进的判据只能是这个动作本身。
     *
     * 它**不消耗任何资源**（体力 / 职业点 / 心灵点都不动），也不写目标 / 坐标类字段。
     */
    public static final String END_TURN = "END_TURN";

    /**
     * 跨章节换位（契约 §64.3 / ③.2）：主持人把一张卡从 A 章地图搬到 B 章地图。
     *
     * 它是**动作流水的记录类型**，不是 `POST /campaigns/{id}/actions` 能选的行动——
     * 所以**刻意不进 {@link #ALL}**：那个清单是"通用动作端点接受哪些 actionType"的判定表，
     * 把内部记录类型加进去会让调用方以为可以手发它。有独立端点
     * `POST /campaigns/{id}/actions/transfer-chapter` 负责它。
     *
     * 字典 `BATTLE_ACTION_TYPE` 本批**不加码值**（契约 §64.7：字典 179 不变）——
     * 这个类型只出现在 `T_CAMPAIGN_ACTION` 的行里，前端按前缀判断即可。
     * 同一笔换章还会**再写一条 {@link #END_TURN}**（换章消耗该角色本回合，契约 ③.2 第 5 步）。
     */
    public static final String TRANSFER_CHAPTER = "TRANSFER_CHAPTER";

    /**
     * 赠予物品（契约 §158.3）：行动者把背包物品直接转给八邻格内角色，无需对方确认。
     * 字典 `CAMPAIGN_ACTION_TYPE` 追加码值；每角色每回合一次。
     */
    public static final String GIVE_ITEM = "GIVE_ITEM";

    /**
     * 探索地图（契约 §158.4）：行动者探索所处地图格，只写一条行动记录，不改视野记忆。
     * 字典 `CAMPAIGN_ACTION_TYPE` 追加码值；每角色每回合一次。
     */
    public static final String EXPLORE = "EXPLORE";

    /** 全部合法码值（`execute` 的分派清单；与 `CAMPAIGN_ACTION_TYPE` 字典逐一对应）。 */
    public static final java.util.List<String> ALL = java.util.List.of(
            MOVE, SKILL_DAMAGE, WEAPON_DAMAGE, ITEM_USE, SKILL_CAST, SAY, END_TURN,
            GIVE_ITEM, EXPLORE);

    private BattleActionTypes() {
    }
}
