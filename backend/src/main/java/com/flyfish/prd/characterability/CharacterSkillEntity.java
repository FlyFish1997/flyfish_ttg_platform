package com.flyfish.prd.characterability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 角色拥有的技能行。对应 {@code T_CHARACTER_SKILL}——一行 = 「这张卡上有这个技能」。
 *
 * 真源是 {@code tools/schema/designs/t-character-skill.json}；与
 * {@link CharacterTalentEntity} 同形（契约 §37 同样加 `source_type` / `source_id` 两列，§37.2）。
 *
 * 两个维度分开：**来源**（{@link #sourceType} / {@link #sourceId}）与**装没装**
 * （{@link #status}，字典 {@code SKILL_HOLD_STATUS}）。装配数上限不在这张表上——
 * 它是卡**当前职业**的 `skill_slot_limit`（校验第 52 条），由服务层每次装配时读。
 *
 * ⚠️ 唯一索引 `uq_t_character_skill (character_id,skill_id)` **不带状态**：
 * 拆下后重新授予仍是 {@code 40934}，刷新同步不会插出第二条。
 */
@Entity
@Table(name = "T_CHARACTER_SKILL")
public class CharacterSkillEntity {

    @Id
    @Column(name = "CHARACTER_SKILL_ID", length = 32, nullable = false)
    private String characterSkillId;

    /** 存 `T_CHARACTER.character_id`。**没有外键**（约定 7）。 */
    @Column(name = "CHARACTER_ID", length = 32)
    private String characterId;

    /** 存 `T_SKILL.skill_id`。引用的技能定义必须真实存在（应用层校验第 7 条）。 */
    @Column(name = "SKILL_ID", length = 32)
    private String skillId;

    /** 来源类型，取字典 {@code ABILITY_SOURCE}（{@link AbilitySources}）。 */
    @Column(name = "SOURCE_TYPE", length = 64)
    private String sourceType;

    /** 来源 ID（RACE 存 race_id、PROFESSION 存 profession_id、MANUAL 留空）。 */
    @Column(name = "SOURCE_ID", length = 32)
    private String sourceId;

    /** 取字典 {@code SKILL_HOLD_STATUS}（{@link SkillHoldStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CharacterSkillEntity() {
    }

    /** 新建一行「卡拥有技能」：主键与审计时间由服务层给；**新行一律未装配**（装配是另一个动作）。 */
    static CharacterSkillEntity create(String characterSkillId, LocalDateTime now,
                                       String characterId, String skillId,
                                       String sourceType, String sourceId, String status) {
        CharacterSkillEntity row = new CharacterSkillEntity();
        row.characterSkillId = characterSkillId;
        row.characterId = characterId;
        row.skillId = skillId;
        row.sourceType = sourceType;
        row.sourceId = sourceId;
        row.status = status;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getCharacterSkillId() {
        return characterSkillId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public String getSkillId() {
        return skillId;
    }

    public String getSourceType() {
        return sourceType;
    }

    public String getSourceId() {
        return sourceId;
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

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
