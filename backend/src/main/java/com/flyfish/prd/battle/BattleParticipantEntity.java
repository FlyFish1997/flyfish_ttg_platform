package com.flyfish.prd.battle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 参战者。对应 {@code T_BATTLE_PARTICIPANT}。
 *
 * 唯一约束 `uq_t_battle_participant(battle_id, campaign_character_id)`：同一角色在同一场战斗里
 * 只参战一次，重复加 → `40918`（业务码）。
 *
 * **「不可战斗」不在这张表上**——它按战役记在 `T_CAMPAIGN_CHARACTER.combat_status`（决策 34），
 * 参战视图里的 `combatStatus` 是**派生**的。
 */
@Entity
@Table(name = "T_BATTLE_PARTICIPANT")
public class BattleParticipantEntity {

    @Id
    @Column(name = "PARTICIPANT_ID", length = 32, nullable = false)
    private String participantId;

    @Column(name = "BATTLE_ID", length = 32)
    private String battleId;

    /** 参战的战役角色卡（存 `T_CAMPAIGN_CHARACTER.campaign_character_id`）。 */
    @Column(name = "CAMPAIGN_CHARACTER_ID", length = 32)
    private String campaignCharacterId;

    /** 先手顺序（1 最小、先行动）；**结算前为空**，结算后可重复覆盖。 */
    @Column(name = "INITIATIVE_ORDER")
    private Integer initiativeOrder;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BattleParticipantEntity() {
    }

    public String getParticipantId() {
        return participantId;
    }

    public void setParticipantId(String participantId) {
        this.participantId = participantId;
    }

    public String getBattleId() {
        return battleId;
    }

    public void setBattleId(String battleId) {
        this.battleId = battleId;
    }

    public String getCampaignCharacterId() {
        return campaignCharacterId;
    }

    public void setCampaignCharacterId(String campaignCharacterId) {
        this.campaignCharacterId = campaignCharacterId;
    }

    public Integer getInitiativeOrder() {
        return initiativeOrder;
    }

    public void setInitiativeOrder(Integer initiativeOrder) {
        this.initiativeOrder = initiativeOrder;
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
