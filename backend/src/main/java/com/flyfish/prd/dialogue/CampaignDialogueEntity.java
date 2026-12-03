package com.flyfish.prd.dialogue;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役对话记录。对应 {@code T_CAMPAIGN_DIALOGUE}：<b>一句 SAY 一行</b>。
 *
 * <p>为什么要把它从 {@code T_CAMPAIGN_ACTION} 里分出来：行动流水回答的是「谁在第几回合做了什么」，
 * 只留一份 {@code say_text} 就足以重放。而对话要回答的是另一组问题——
 * 「这句话被谁听见了」「我和某人的往来」。后者是<b>一对多</b>的（一句 × 若干听者），
 * 塞进行动流水的单行里只能存一个数字（{@code heard_count}），答不了「张三听到了哪些话」。
 * 于是分成三张表：本表存「这句是什么」（一句一行），{@link CampaignDialogueHeardEntity}
 * 存「谁听到了」（一句 × 一个听者一行）。
 *
 * <p>本表与行动记录<b>一对一</b>（{@code action_id} 唯一指向 {@code T_CAMPAIGN_ACTION}）：
 * 一句 SAY 必然对应一条行动，反之 SAY 行动必然在这里有一行。{@code NARRATE}（旁白）
 * <b>不写这里</b>——旁白不是对话，不进对话记录，只在行动流水里。
 *
 * <p><b>不指定对话对象 = 自言自语</b>：{@code listener_campaign_character_id} 为空就是独白，
 * 仍然算一次行动、仍然要算「谁听见了」（喊出来旁边的人也听得见）。
 *
 * <p>{@code reserve_1/2/3} 刻意不映射（与 {@code CampaignCharacterEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_CAMPAIGN_DIALOGUE")
public class CampaignDialogueEntity {

    @Id
    @Column(name = "DIALOGUE_ID", length = 32, nullable = false)
    private String dialogueId;

    /** 所属战役。对话按战役隔离：同一句话不会串到别的战役。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 第几回合（与行动发生时战役的回合号一致；契约 §57.3 起回合号是战役层的）。 */
    @Column(name = "ROUND_NO")
    private Integer roundNo;

    /** 对应的行动记录（{@code T_CAMPAIGN_ACTION.action_id}）：对话与行动流水一对一。 */
    @Column(name = "ACTION_ID", length = 32)
    private String actionId;

    /** 说话者（{@code T_CAMPAIGN_CHARACTER.campaign_character_id}）。 */
    @Column(name = "SPEAKER_CAMPAIGN_CHARACTER_ID", length = 32)
    private String speakerCampaignCharacterId;

    /** 对话对象；<b>为空 = 自言自语</b>（不指定对象也是一种 SAY）。 */
    @Column(name = "LISTENER_CAMPAIGN_CHARACTER_ID", length = 32)
    private String listenerCampaignCharacterId;

    /** 对话内容（trim 后 1~500 字，与列宽对齐）。 */
    @Column(name = "SAY_TEXT", length = 500)
    private String sayText;

    /**
     * 听到这句的角色数 = 本句在 {@code T_CAMPAIGN_DIALOGUE_HEARD} 里的行数。
     *
     * <p><b>冗余但保留</b>：读列表时要显示「N 人听见」，不冗余就得对每一行做一次
     * {@code count(*)}；明细表才是真源，本列只是它的缓存，两者由 {@code CampaignDialogueService}
     * 在<b>同一次写</b>里一起落下。
     */
    @Column(name = "HEARD_COUNT")
    private Integer heardCount;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignDialogueEntity() {
    }

    /**
     * 新建一行：主键与审计时间由服务层给。
     *
     * <p>{@code heardCount} 先落 0，<b>服务层在写出收听明细后用真实条数回填</b>——
     * 「先建行、再算听者、再回填」这个顺序是刻意的：听者集合的判定要读本图位置与建筑，
     * 让它在实体构造之前算完，会把「写对话」与「算几何」耦成一步。
     */
    public static CampaignDialogueEntity create(String dialogueId, String campaignId, Integer roundNo,
                                                String actionId, String speakerCampaignCharacterId,
                                                String listenerCampaignCharacterId, String sayText,
                                                LocalDateTime now) {
        CampaignDialogueEntity row = new CampaignDialogueEntity();
        row.dialogueId = dialogueId;
        row.campaignId = campaignId;
        row.roundNo = roundNo;
        row.actionId = actionId;
        row.speakerCampaignCharacterId = speakerCampaignCharacterId;
        row.listenerCampaignCharacterId = listenerCampaignCharacterId;
        row.sayText = sayText;
        row.heardCount = 0;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getDialogueId() {
        return dialogueId;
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

    public String getSpeakerCampaignCharacterId() {
        return speakerCampaignCharacterId;
    }

    public String getListenerCampaignCharacterId() {
        return listenerCampaignCharacterId;
    }

    public String getSayText() {
        return sayText;
    }

    public Integer getHeardCount() {
        return heardCount;
    }

    /** 收听明细写完之后回填真实条数（冗余列的**唯一**写入口）。 */
    public void setHeardCount(Integer heardCount) {
        this.heardCount = heardCount;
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
