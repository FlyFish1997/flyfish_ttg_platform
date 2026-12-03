package com.flyfish.prd.campaignevent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役角色事件。对应 {@code T_CAMPAIGN_CHARACTER_EVENT}：
 * <b>角色 × 一次行动记录行 × 角色在其中的身份</b>。
 *
 * <h2>为什么不是行动流水的另一列</h2>
 *
 * 行动流水（{@code T_CAMPAIGN_ACTION}）的主语是「行动」：一行一件事，谁发起的、
 * 打在谁身上。而本表的主语是<b>「角色」</b>：一行 = 「这个角色在这一刻被卷进了什么」。
 * 两者回答的问题不同，也不能合并——一次范围技能有 1 个发起者 + N 个被波及者，
 * 行动流水是 N 行（每行一个目标），而「某人这一回合经历了什么」要把发起与波及
 * <b>混在同一条时间线上</b>读出来，只有本表能一条 SQL 给出。
 *
 * <h2>一行里有什么</h2>
 *
 * <ul>
 *   <li>{@code character_role}（字典 {@code CAMPAIGN_EVENT_ROLE}）：
 *       {@code ACTOR} 发起 / {@code AFFECTED} 被波及；</li>
 *   <li>{@code campaign_character_id}：<b>事件归属的人</b>（发起时是行动者，被波及是目标）；</li>
 *   <li>{@code counterpart_campaign_character_id}：<b>对端</b>（发起事件填目标、被波及填行动者，
 *       没有对端时留空）——「我和谁」这一层关系就在这一列；</li>
 *   <li>{@code health_before} / {@code health_after}：<b>只有被波及事件填</b>
 *       （发起者自己的生命不变；他的变化会被写成另一条被波及事件）；</li>
 *   <li>{@code effect_text}：影响说明，<b>中文、不含角色名、只带数字</b>
 *       （名字由读端点 join 出来，文本里再写一遍就会在改名后变成谎话）。</li>
 * </ul>
 *
 * <p>唯一键 {@code uq_t_campaign_character_event (action_id, character_role, campaign_character_id)}
 * 是「同一次行动里的同一个人同一身份恒一行」的落点——幂等靠它，重复记账的写会被服务层先挡住。
 *
 * <p>{@code reserve_1/2/3} 刻意不映射（与 {@code CampaignCharacterEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_CAMPAIGN_CHARACTER_EVENT")
public class CampaignCharacterEventEntity {

    @Id
    @Column(name = "CAMPAIGN_EVENT_ID", length = 32, nullable = false)
    private String campaignEventId;

    /** 所属战役。事件按战役隔离。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 第几回合（与行动发生时战役的回合号一致）。 */
    @Column(name = "ROUND_NO")
    private Integer roundNo;

    /** 对应的行动记录（{@code T_CAMPAIGN_ACTION.action_id}）。 */
    @Column(name = "ACTION_ID", length = 32)
    private String actionId;

    /** 冗余自行动记录（字典 {@code CAMPAIGN_ACTION_TYPE}）：按类型筛事件不必 join 回去。 */
    @Column(name = "ACTION_TYPE", length = 64)
    private String actionType;

    /** 角色在本次行动中的身份（字典 {@code CAMPAIGN_EVENT_ROLE}）：发起 / 被波及。 */
    @Column(name = "CHARACTER_ROLE", length = 64)
    private String characterRole;

    /** 事件归属的角色（{@code T_CAMPAIGN_CHARACTER.campaign_character_id}）。 */
    @Column(name = "CAMPAIGN_CHARACTER_ID", length = 32)
    private String campaignCharacterId;

    /** 对端角色（发起 → 目标；被波及 → 行动者）；没有对端时为空。 */
    @Column(name = "COUNTERPART_CAMPAIGN_CHARACTER_ID", length = 32)
    private String counterpartCampaignCharacterId;

    /** 本次行动前该角色的生命值（<b>只给被波及事件填</b>）。 */
    @Column(name = "HEALTH_BEFORE")
    private Integer healthBefore;

    /** 本次行动后该角色的生命值（<b>只给被波及事件填</b>）。 */
    @Column(name = "HEALTH_AFTER")
    private Integer healthAfter;

    /** 影响说明（中文、不含角色名、只带数字；列宽 500）。 */
    @Column(name = "EFFECT_TEXT", length = 500)
    private String effectText;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignCharacterEventEntity() {
    }

    /** 新建一行：主键由服务层给；审计时间统一取行动那一刻（同一行动的多条事件可稳定排序）。 */
    public static CampaignCharacterEventEntity create(String campaignEventId, String campaignId,
                                                      Integer roundNo, String actionId, String actionType,
                                                      String characterRole, String campaignCharacterId,
                                                      String counterpartCampaignCharacterId,
                                                      Integer healthBefore, Integer healthAfter,
                                                      String effectText, LocalDateTime now) {
        CampaignCharacterEventEntity row = new CampaignCharacterEventEntity();
        row.campaignEventId = campaignEventId;
        row.campaignId = campaignId;
        row.roundNo = roundNo;
        row.actionId = actionId;
        row.actionType = actionType;
        row.characterRole = characterRole;
        row.campaignCharacterId = campaignCharacterId;
        row.counterpartCampaignCharacterId = counterpartCampaignCharacterId;
        row.healthBefore = healthBefore;
        row.healthAfter = healthAfter;
        row.effectText = effectText;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getCampaignEventId() {
        return campaignEventId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public Integer getRoundNo() {
        return roundNo;
    }

    public String getActionId() {
        return actionId;
    }

    public String getActionType() {
        return actionType;
    }

    public String getCharacterRole() {
        return characterRole;
    }

    public String getCampaignCharacterId() {
        return campaignCharacterId;
    }

    public String getCounterpartCampaignCharacterId() {
        return counterpartCampaignCharacterId;
    }

    public Integer getHealthBefore() {
        return healthBefore;
    }

    public Integer getHealthAfter() {
        return healthAfter;
    }

    public String getEffectText() {
        return effectText;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
