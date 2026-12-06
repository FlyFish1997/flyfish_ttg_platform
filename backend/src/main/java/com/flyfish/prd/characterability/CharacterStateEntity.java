package com.flyfish.prd.characterability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 角色状态。对应 {@code T_CHARACTER_STATE}（D56，契约 §41.2 / §41.4）。
 *
 * 一行 = 「某张角色卡上的某条持续效果」：
 *
 * - 挂在**角色卡**上（`character_id`），因此**跨战役生效**——不复用 `T_ATTR_VALUE`、
 *   也不扩展战斗增益表（`T_BATTLE_BUFF` 已随战斗功能删除，D168）；
 * - 有**剩余回合**：**每推进一个战役回合** −1（`BattleService#advanceCampaignRound` 同一事务；
 *   批次 65 起回合只在战役层，**不区分战斗与非战斗**），到 0 → {@link CharacterStates#EXPIRED}；
 *   **行保留**，不物理删除；
 * - **战役回合不推进就不递减**（§17 第 2 条），所以两次战役回合之间生成的状态可以长期生效。
 *
 * `source_type` 复用字典 {@code BATTLE_BUFF_SOURCE}（`SKILL` / `ITEM`）；本期只由「战斗外施放主动技能」
 * 生成（治疗物品不产生状态，§41.4 第 6 条）。
 *
 * 与其它实体同一条纪律：`reserve_1/2/3` 不映射——本期没有对外的读写口径。
 */
@Entity
@Table(name = "T_CHARACTER_STATE")
public class CharacterStateEntity {

    @Id
    @Column(name = "STATE_ID", length = 32, nullable = false)
    private String stateId;

    /** 状态挂在哪张角色卡上（存 `T_CHARACTER.character_id`；跨战役生效）。 */
    @Column(name = "CHARACTER_ID", length = 32)
    private String characterId;

    /** 修正的属性（字典 `CHAR_ATTR` 五项之一）。 */
    @Column(name = "ATTR_CODE", length = 64)
    private String attrCode;

    /** 属性修正值：可为负；并入有效属性时**不受属性上限约束**。 */
    @Column(name = "MODIFIER_VALUE")
    private Integer modifierValue;

    /** 来源类别（字典 `BATTLE_BUFF_SOURCE`：`SKILL` / `ITEM`）。 */
    @Column(name = "SOURCE_TYPE", length = 64)
    private String sourceType;

    /** 来源主键（技能存 `skill_id`、物品存 `item_id`）。 */
    @Column(name = "SOURCE_ID", length = 32)
    private String sourceId;

    /** 剩余回合：每个**战役回合**推进时 −1（契约 §57 起回合在战役层，不区分战斗 / 非战斗）；为 0 即失效（行保留）。 */
    @Column(name = "REMAINING_ROUNDS")
    private Integer remainingRounds;

    /** 行状态（字典 `CHARACTER_STATE_STATUS`：{@link CharacterStates}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CharacterStateEntity() {
    }

    public String getStateId() {
        return stateId;
    }

    public void setStateId(String stateId) {
        this.stateId = stateId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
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

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
