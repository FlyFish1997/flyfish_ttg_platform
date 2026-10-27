package com.flyfish.prd.battle;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战斗增益。对应 {@code T_BATTLE_BUFF}（批次 31 / D42，契约 §38.2 / §38.4）。
 *
 * 一条增益 = 「目标参战者 + 属性码 + 修正值 + 来源 + 剩余回合」：
 *
 * - **挂在参战者身上**（{@code participant_id}），不挂在角色卡上——一场战斗结束、参战者退出，
 *   增益就只属于那一场；
 * - **每次进入新回合递减**（`remaining_rounds − 1`，下限 0）；为 0 即**不生效、行保留**
 *   （约定 2：不物理删除，历史可回看）；
 * - **只作用于五属性**（字典 {@code CHAR_ATTR}），生命 / 精神 / 体力点数不是属性码。
 *
 * 与其它实体同一条纪律：`reserve_1/2/3` 不映射——本期没有对外的读写口径。
 */
@Entity
@Table(name = "T_BATTLE_BUFF")
public class BattleBuffEntity {

    @Id
    @Column(name = "BUFF_ID", length = 32, nullable = false)
    private String buffId;

    /** 所属战斗（存 `T_BATTLE.battle_id`）。 */
    @Column(name = "BATTLE_ID", length = 32)
    private String battleId;

    /** 目标参战者（存 `T_BATTLE_PARTICIPANT.participant_id`）。 */
    @Column(name = "PARTICIPANT_ID", length = 32)
    private String participantId;

    /** 修正的属性（字典 `CHAR_ATTR`：力量 / 体质 / 精神 / 敏捷 / 魅力）。 */
    @Column(name = "ATTR_CODE", length = 64)
    private String attrCode;

    /** 属性修正值：可为负；不受属性上限约束。 */
    @Column(name = "MODIFIER_VALUE")
    private Integer modifierValue;

    /** 来源类别（字典 `BATTLE_BUFF_SOURCE`：{@code SKILL} / {@code ITEM}）。 */
    @Column(name = "SOURCE_TYPE", length = 64)
    private String sourceType;

    /** 来源主键（技能存 `skill_id`、物品存 `item_id`）。 */
    @Column(name = "SOURCE_ID", length = 32)
    private String sourceId;

    /** 剩余回合：> 0 生效；每次进入新回合 −1，下限 0。 */
    @Column(name = "REMAINING_ROUNDS")
    private Integer remainingRounds;

    /**
     * 必然先手（批次 47 / 契约 §52.2 / 应用层校验第 68 条）：**0 不声明 / 1 必然先手**；
     * `NULL`（历史行 / 非本批写入方）按 **0** 读。
     *
     * 由「施加增益」请求落在此行上（§52.5），**不依赖来源定义当前状态**——来源定义启用是
     * 施加时校验的（`applyBuff` → 40423 / 40415）；先手判定只读本行 + 本场 `remaining_rounds > 0`
     * （§52.3 表格「增益」行），且只在**重算先手**路径可见（§52.10）。
     */
    @Column(name = "FIRST_STRIKE")
    private Integer firstStrike;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BattleBuffEntity() {
    }

    public String getBuffId() {
        return buffId;
    }

    public void setBuffId(String buffId) {
        this.buffId = buffId;
    }

    public String getBattleId() {
        return battleId;
    }

    public void setBattleId(String battleId) {
        this.battleId = battleId;
    }

    public String getParticipantId() {
        return participantId;
    }

    public void setParticipantId(String participantId) {
        this.participantId = participantId;
    }

    public String getAttrCode() {
        return attrCode;
    }

    public void setAttrCode(String attrCode) {
        this.attrCode = attrCode;
    }

    public Integer getModifierValue() {
        return modifierValue;
    }

    public void setModifierValue(Integer modifierValue) {
        this.modifierValue = modifierValue;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
    }

    public String getSourceId() {
        return sourceId;
    }

    public void setSourceId(String sourceId) {
        this.sourceId = sourceId;
    }

    public Integer getRemainingRounds() {
        return remainingRounds;
    }

    public void setRemainingRounds(Integer remainingRounds) {
        this.remainingRounds = remainingRounds;
    }

    public Integer getFirstStrike() {
        return firstStrike;
    }

    public void setFirstStrike(Integer firstStrike) {
        this.firstStrike = firstStrike;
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
