package com.flyfish.prd.dialogue;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 对话收听明细。对应 {@code T_CAMPAIGN_DIALOGUE_HEARD}：<b>一句话 × 一个听者一行</b>。
 *
 * <p>这张表存在的唯一理由是另一类查询：「张三听到了哪些话」。
 * 在 {@link CampaignDialogueEntity#getHeardCount()} 一个数字上答不出来——
 * 它是 {@code T_CAMPAIGN_DIALOGUE} 的<b>一对多</b>展开。
 *
 * <p>唯一键 {@code uq_t_campaign_dialogue_heard (dialogue_id, hearer_campaign_character_id)}
 * 保证「一句 × 一个人」恒一行：服务层算听者时天然不重复，唯一键只是把这条口径钉在库里。
 *
 * <p><b>听者不含说话者本人</b>——「自己听见自己说话」不是一条要留痕的事实，
 * 而且它会让「张三听到了什么」里塞满张三自己的独白。
 *
 * <p>{@code round_no} 冗余自对话记录（契约口径：便于按回合快速筛选，免得为筛回合再 join 回去）。
 * {@code reserve_1/2/3} 刻意不映射。
 */
@Entity
@Table(name = "T_CAMPAIGN_DIALOGUE_HEARD")
public class CampaignDialogueHeardEntity {

    @Id
    @Column(name = "DIALOGUE_HEARD_ID", length = 32, nullable = false)
    private String dialogueHeardId;

    /** 所属战役（收听明细按战役隔离）。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 哪一句（{@code T_CAMPAIGN_DIALOGUE.dialogue_id}）。 */
    @Column(name = "DIALOGUE_ID", length = 32)
    private String dialogueId;

    /** 第几回合（冗余自对话记录，便于按回合快速筛选）。 */
    @Column(name = "ROUND_NO")
    private Integer roundNo;

    /** 听到这句的角色（不含说话者本人）。 */
    @Column(name = "HEARER_CAMPAIGN_CHARACTER_ID", length = 32)
    private String hearerCampaignCharacterId;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignDialogueHeardEntity() {
    }

    /** 新建一行：主键与审计时间由服务层给。 */
    public static CampaignDialogueHeardEntity create(String dialogueHeardId, String campaignId,
                                                     String dialogueId, Integer roundNo,
                                                     String hearerCampaignCharacterId,
                                                     LocalDateTime now) {
        CampaignDialogueHeardEntity row = new CampaignDialogueHeardEntity();
        row.dialogueHeardId = dialogueHeardId;
        row.campaignId = campaignId;
        row.dialogueId = dialogueId;
        row.roundNo = roundNo;
        row.hearerCampaignCharacterId = hearerCampaignCharacterId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getDialogueHeardId() {
        return dialogueHeardId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public String getDialogueId() {
        return dialogueId;
    }

    public Integer getRoundNo() {
        return roundNo;
    }

    public String getHearerCampaignCharacterId() {
        return hearerCampaignCharacterId;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
