package com.flyfish.prd.campaign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役角色卡。对应 {@code T_CAMPAIGN_CHARACTER}——**"把某张角色卡放进某个战役"这件事本身就是这一行**
 * （§18）；它的主键 `campaign_character_id` 正是 §16.1 战斗加参战者时要传的那个 id。
 *
 * 这一行**不复制角色卡上的任何东西**（名字 / 类别 / 卡主都在 {@code T_CHARACTER} 上）：
 * 副本迟早与真源打架，所以 §18.2 的派生字段一律在服务层**批量**取（见
 * {@link CampaignCharacterService}），而不是在这里冗余一列。
 *
 * ⚠️ 与 {@code DictItemEntity} 同一个取法：**`reserve_1/2/3` 不映射**——本期没有对外的读写口径。
 *
 * 唯一约束 `uq_t_campaign_character (campaign_id,character_id)` 已由契约 §14 建好：
 * 同一张卡在同一个战役里只有一行，"重复登记"就是撞它 → `40920`（§18.3 R5）。
 */
@Entity
@Table(name = "T_CAMPAIGN_CHARACTER")
public class CampaignCharacterEntity {

    @Id
    @Column(name = "CAMPAIGN_CHARACTER_ID", length = 32, nullable = false)
    private String campaignCharacterId;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "CHARACTER_ID", length = 32, nullable = false)
    private String characterId;

    /** 取字典 {@code CAMPAIGN_CHARACTER_STATUS}：在用 / 已停用。 */
    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    /**
     * 取字典 {@code CAMPAIGN_COMBAT_STATUS}（契约 §16 加列）：可战斗 / 不可战斗。
     *
     * **本类只映射、不解释**：「不可战斗」由战斗结算写
     * （{@code BattleService} 生命值归零时 `update combat_status`），这里只负责读出来给前端看。
     */
    @Column(name = "COMBAT_STATUS", length = 64)
    private String combatStatus;

    /**
     * 战役层行动顺序（契约 §57.2）：1 最小、先行动；为空 = 先手尚未结算。
     * 结算先手（`POST /campaigns/{id}/initiative`）时写入，是行动顺序的唯一来源。
     */
    @Column(name = "TURN_ORDER")
    private Integer turnOrder;

    /**
     * 视野是否共享给玩家（D167 / 契约 §140.1）：0 = 不共享，1 = 共享。
     * 只对 NPC 与固定物建筑有意义，玩家卡恒 0；缺省 0。
     */
    @Column(name = "VISION_SHARED_TO_PLAYERS")
    private Integer visionSharedToPlayers;

    /**
     * 主持人指定参与行动排序（用户 2026-12-19）：0 = 未指定，1 = 指定。
     * 只对 NPC 有意义，玩家卡恒 0；缺省 0。
     */
    @Column(name = "TURN_DESIGNATED")
    private Integer turnDesignated;

    /**
     * 是否由 AI 托管（0 = 未指定或已暂停，1 = 店家指定该角色由 AI 托管；只对战役内在用 NPC 有意义）。
     * 这是战役 × 角色这一行的属性，不影响同一角色卡在其他战役中的状态；空按 0 读。
     */
    @Column(name = "AI_HOSTED")
    private Integer aiHosted = 0;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignCharacterEntity() {
    }

    public String getCampaignCharacterId() {
        return campaignCharacterId;
    }

    public void setCampaignCharacterId(String campaignCharacterId) {
        this.campaignCharacterId = campaignCharacterId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getCombatStatus() {
        return combatStatus;
    }

    public void setCombatStatus(String combatStatus) {
        this.combatStatus = combatStatus;
    }

    public Integer getTurnOrder() {
        return turnOrder;
    }

    public void setTurnOrder(Integer turnOrder) {
        this.turnOrder = turnOrder;
    }

    /** 视野是否共享给玩家（D167 / 契约 §140.1）；空按 0 读。 */
    public Integer getVisionSharedToPlayers() {
        return visionSharedToPlayers;
    }

    public void setVisionSharedToPlayers(Integer visionSharedToPlayers) {
        this.visionSharedToPlayers = visionSharedToPlayers;
    }

    /** 主持人指定参与行动排序；空按 0 读。 */
    public Integer getTurnDesignated() {
        return turnDesignated;
    }

    public void setTurnDesignated(Integer turnDesignated) {
        this.turnDesignated = turnDesignated;
    }

    /** 是否由 AI 托管；空按 0 读。 */
    public boolean isAiHosted() {
        return aiHosted != null && aiHosted == 1;
    }

    public Integer getAiHosted() {
        return aiHosted;
    }

    public void setAiHosted(Integer aiHosted) {
        this.aiHosted = aiHosted;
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
