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

    /**
     * 加入时的回合号（批次 31 / D42，契约 §38.3）：
     * {@code 0} = 战斗开始前就在名单里（第 1 回合即可行动）；
     * {@code N} = 第 N 回合中途加入（**从下一回合起**可行动，即 {@code round_no > join_round}）。
     *
     * 历史行该列为 `NULL`——读侧按 0 处理（见 {@code BattleService#requireActable}）。
     */
    @Column(name = "JOIN_ROUND")
    private Integer joinRound;

    /**
     * 参战状态（批次 31 / D42，契约 §38.2）：字典 {@code BATTLE_PARTICIPANT_STATUS}
     * （{@code ACTIVE} / {@code LEFT}）。历史行为 `NULL`，读侧按在战处理。
     */
    @Column(name = "PARTICIPANT_STATUS", length = 64)
    private String participantStatus;

    /** 退出的回合号；未退出留空。 */
    @Column(name = "LEFT_ROUND")
    private Integer leftRound;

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

    public Integer getJoinRound() {
        return joinRound;
    }

    public void setJoinRound(Integer joinRound) {
        this.joinRound = joinRound;
    }

    public String getParticipantStatus() {
        return participantStatus;
    }

    public void setParticipantStatus(String participantStatus) {
        this.participantStatus = participantStatus;
    }

    public Integer getLeftRound() {
        return leftRound;
    }

    public void setLeftRound(Integer leftRound) {
        this.leftRound = leftRound;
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
