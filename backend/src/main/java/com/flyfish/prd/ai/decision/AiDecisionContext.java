package com.flyfish.prd.ai.decision;

import java.util.List;

/**
 * 决策协议 v2.0 的请求上下文模型（协议 §5.1 ~ §5.3）。
 *
 * <p>字段名与冻结协议逐字一致，Jackson 可直接序列化后交给 {@link com.flyfish.prd.aicenter.AiDecisionClient}。
 * 本模型只包含 {@code npc / state / history} 与回合号；{@code requestId / stepNo / tools / feedback} 由上层编排器组装。
 */
public record AiDecisionContext(
        int roundNo,
        Npc npc,
        State state,
        History history) {

    /** 协议 §5.1：行动者身份（personaId 是 aicenter 侧 ID，不是 PRD 本地引用）。 */
    public record Npc(
            String campaignCharacterId,
            String characterId,
            String characterName,
            String personaId) {
    }

    /** 协议 §5.2：五维有效属性（含战役内常驻加成与本战役 ATTR 增减益）。 */
    public record Attributes(
            int strength,
            int constitution,
            int spirit,
            int agility,
            int charm) {
    }

    /** 协议 §5.2：已装备物品（持有行 ID 使用来源持有行 ID，与行动引擎收参一致）。 */
    public record Equipment(
            String characterItemId,
            String equipSlot,
            String equipSlotName,
            String itemType,
            String itemTypeName,
            String name,
            String description) {
    }

    /** 协议 §5.2：背包内未装备物品。 */
    public record Item(
            String characterItemId,
            String name,
            int quantity,
            String description) {
    }

    /** 协议 §5.2：角色拥有且生效的技能。 */
    public record Skill(
            String skillId,
            String name,
            String type,
            String typeName,
            String description) {
    }

    /** 协议 §5.2：角色拥有的天赋（本期不发送类型）。 */
    public record Talent(
            String name,
            String description) {
    }

    /** 协议 §5.2：角色当前生效的战役增减益（无限回合按 -1 原样发送）。 */
    public record Buff(
            String name,
            String category,
            String categoryName,
            int remainingRounds,
            String description) {
    }

    /** 协议 §5.2：角色当前可见格（按行、列升序）。 */
    public record VisionCell(
            int row,
            int col,
            String terrainCode,
            boolean passable) {
    }

    /** 协议 §5.2：角色当前能看到的其他战役角色。 */
    public record VisibleCharacter(
            String campaignCharacterId,
            String name,
            String kind,
            int row,
            int col) {
    }

    /** 协议 §5.3：近 5 回合（含当前）该角色参与的行动记录（一行中文，带结果）。 */
    public record HistoryAction(
            int roundNo,
            String text) {
    }

    /** 协议 §5.3：近 5 回合（含当前）该角色参与或旁听的对话记录。 */
    public record HistoryDialogue(
            int roundNo,
            String text) {
    }

    /** 协议 §5.3：历史两块，均按回合升序、同回合按发生顺序。 */
    public record History(
            List<HistoryAction> actions,
            List<HistoryDialogue> dialogues) {
    }

    /** 协议 §5.2：角色当前状态全量。 */
    public record State(
            String name,
            int level,
            String profession,
            Integer professionLevel,
            int healthPoint,
            int maxHealthPoint,
            int spiritPoint,
            int maxSpiritPoint,
            int staminaPoint,
            int professionPoint,
            int mindPoint,
            Attributes attributes,
            boolean attacked,
            boolean dialogued,
            boolean explored,
            List<Equipment> equipment,
            List<Item> items,
            List<Skill> skills,
            List<Talent> talents,
            List<Buff> buffs,
            List<VisionCell> visionCells,
            List<VisibleCharacter> visibleCharacters) {
    }
}
