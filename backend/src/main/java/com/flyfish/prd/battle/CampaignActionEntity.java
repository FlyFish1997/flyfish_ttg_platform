package com.flyfish.prd.battle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役行动记录。对应 {@code T_CAMPAIGN_ACTION}（批次 52 / 契约 §57.2 起替代 {@code T_BATTLE_ACTION}）：
 * 战役层回合里**每一次行动的结果**，无论有没有进行中的战斗。
 *
 * 与旧 {@code T_BATTLE_ACTION} 的差异：
 * - 归属从 {@code battle_id}（必填）改为 {@code campaign_id}（必填）+ {@code battle_id}（可空，
 *   战斗内动作才填）；
 * - 行动者 / 目标从「参战者 ID」改为「**战役角色卡 ID**」——无战斗时也有行动，没有参战者概念。
 *
 * 这张表是「重放与对账」的落点（决策 33）：
 * - **移动**：起止格 + `stamina_cost`；
 * - **技能伤害 / 武器伤害**：`hit_value` / `hit_roll` / `is_hit` / `damage_value` + 目标受击前后生命值。
 *
 * **不适用本行动的字段一律为 `null`**（不是 0）——「没掷骰」和「掷了个 0」必须能分开。
 */
@Entity
@Table(name = "T_CAMPAIGN_ACTION")
public class CampaignActionEntity {

    @Id
    @Column(name = "ACTION_ID", length = 32, nullable = false)
    private String actionId;

    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 行动发生时战役的回合号（批次 52 起回合号是战役层的）。 */
    @Column(name = "ROUND_NO")
    private Integer roundNo;

    /** 所属战斗（该动作发生在战斗内时填写；非战斗内的行动留空）。 */
    @Column(name = "BATTLE_ID", length = 32)
    private String battleId;

    /** 取字典 {@code CAMPAIGN_ACTION_TYPE}。 */
    @Column(name = "ACTION_TYPE", length = 64)
    private String actionType;

    @Column(name = "ACTOR_CAMPAIGN_CHARACTER_ID", length = 32)
    private String actorCampaignCharacterId;

    @Column(name = "TARGET_CAMPAIGN_CHARACTER_ID", length = 32)
    private String targetCampaignCharacterId;

    @Column(name = "FROM_ROW_NO")
    private Integer fromRowNo;

    @Column(name = "FROM_COL_NO")
    private Integer fromColNo;

    @Column(name = "TO_ROW_NO")
    private Integer toRowNo;

    @Column(name = "TO_COL_NO")
    private Integer toColNo;

    @Column(name = "STAMINA_COST")
    private Integer staminaCost;

    @Column(name = "SKILL_ID", length = 32)
    private String skillId;

    /**
     * 使用物品行动记录物品（批次 32 / D53，契约 §39.2）：**仅 `ITEM_USE` 填**，其它行动留空。
     * 技能施放记录的是上面的 `skill_id`（`SKILL_CAST`）。
     */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    @Column(name = "HIT_VALUE")
    private Integer hitValue;

    /** **掷出的 1d20 骰值**——用本场战斗的 `random_seed` 掷出并落库。 */
    @Column(name = "HIT_ROLL")
    private Integer hitRoll;

    /** 0 未命中 / 1 命中。 */
    @Column(name = "IS_HIT")
    private Integer isHit;

    @Column(name = "DAMAGE_VALUE")
    private Integer damageValue;

    @Column(name = "HEALTH_BEFORE")
    private Integer healthBefore;

    @Column(name = "HEALTH_AFTER")
    private Integer healthAfter;

    /**
     * 对话内容（批次 49 / 契约 §54.2）：**仅 `SAY` 行动填写**（trim 后 1~500），其余行动留空。
     */
    @Column(name = "SAY_TEXT", length = 500)
    private String sayText;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignActionEntity() {
    }

    public String getActionId() {
        return actionId;
    }

    public void setActionId(String actionId) {
        this.actionId = actionId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public Integer getRoundNo() {
        return roundNo;
    }

    public void setRoundNo(Integer roundNo) {
        this.roundNo = roundNo;
    }

    public String getBattleId() {
        return battleId;
    }

    public void setBattleId(String battleId) {
        this.battleId = battleId;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
    }

    public String getActorCampaignCharacterId() {
        return actorCampaignCharacterId;
    }

    public void setActorCampaignCharacterId(String actorCampaignCharacterId) {
        this.actorCampaignCharacterId = actorCampaignCharacterId;
    }

    public String getTargetCampaignCharacterId() {
        return targetCampaignCharacterId;
    }

    public void setTargetCampaignCharacterId(String targetCampaignCharacterId) {
        this.targetCampaignCharacterId = targetCampaignCharacterId;
    }

    public Integer getFromRowNo() {
        return fromRowNo;
    }

    public void setFromRowNo(Integer fromRowNo) {
        this.fromRowNo = fromRowNo;
    }

    public Integer getFromColNo() {
        return fromColNo;
    }

    public void setFromColNo(Integer fromColNo) {
        this.fromColNo = fromColNo;
    }

    public Integer getToRowNo() {
        return toRowNo;
    }

    public void setToRowNo(Integer toRowNo) {
        this.toRowNo = toRowNo;
    }

    public Integer getToColNo() {
        return toColNo;
    }

    public void setToColNo(Integer toColNo) {
        this.toColNo = toColNo;
    }

    public Integer getStaminaCost() {
        return staminaCost;
    }

    public void setStaminaCost(Integer staminaCost) {
        this.staminaCost = staminaCost;
    }

    public String getSkillId() {
        return skillId;
    }

    public void setSkillId(String skillId) {
        this.skillId = skillId;
    }

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public Integer getHitValue() {
        return hitValue;
    }

    public void setHitValue(Integer hitValue) {
        this.hitValue = hitValue;
    }

    public Integer getHitRoll() {
        return hitRoll;
    }

    public void setHitRoll(Integer hitRoll) {
        this.hitRoll = hitRoll;
    }

    public Integer getIsHit() {
        return isHit;
    }

    public void setIsHit(Integer isHit) {
        this.isHit = isHit;
    }

    public Integer getDamageValue() {
        return damageValue;
    }

    public void setDamageValue(Integer damageValue) {
        this.damageValue = damageValue;
    }

    public Integer getHealthBefore() {
        return healthBefore;
    }

    public void setHealthBefore(Integer healthBefore) {
        this.healthBefore = healthBefore;
    }

    public Integer getHealthAfter() {
        return healthAfter;
    }

    public void setHealthAfter(Integer healthAfter) {
        this.healthAfter = healthAfter;
    }

    public String getSayText() {
        return sayText;
    }

    public void setSayText(String sayText) {
        this.sayText = sayText;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
