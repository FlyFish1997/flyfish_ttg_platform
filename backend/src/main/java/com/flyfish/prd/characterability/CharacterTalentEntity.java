package com.flyfish.prd.characterability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 角色拥有的天赋行。对应 {@code T_CHARACTER_TALENT}——一行 = 「这张卡上有这个天赋」。
 *
 * 真源是 {@code tools/schema/designs/t-character-talent.json}，这里只映射，不靠 JPA 反改表。
 *
 * 批次 30（契约 §37.2）加两列，让「这条天赋从哪来」可判定：
 * - {@link #sourceType}：字典 {@code ABILITY_SOURCE}（{@code RACE} / {@code PROFESSION} / {@code MANUAL}）；
 * - {@link #sourceId}：种族自带存 `race_id`、职业自带存 `profession_id`、手动授予留空。
 *
 * ⚠️ 唯一索引 `uq_t_character_talent (character_id, talent_id)` **不带状态**：
 * 「同一张卡拥有同一个天赋」只有一行，失效后重新授予仍是 {@code 40934}——
 * 所以刷新同步的「不重复插行」有数据库兜底（§37.4 第 4 条）。
 *
 * 本类**不映射** `reserve_1/2/3`（本批没有读写口径）。
 */
@Entity
@Table(name = "T_CHARACTER_TALENT")
public class CharacterTalentEntity {

    @Id
    @Column(name = "CHARACTER_TALENT_ID", length = 32, nullable = false)
    private String characterTalentId;

    /** 存 `T_CHARACTER.character_id`。**没有外键**（约定 7），存在性由服务层校验。 */
    @Column(name = "CHARACTER_ID", length = 32)
    private String characterId;

    /** 存 `T_TALENT.talent_id`。引用的天赋定义必须真实存在（应用层校验第 7 条）。 */
    @Column(name = "TALENT_ID", length = 32)
    private String talentId;

    /** 来源类型，取字典 {@code ABILITY_SOURCE}（{@link AbilitySources}）。 */
    @Column(name = "SOURCE_TYPE", length = 64)
    private String sourceType;

    /** 来源 ID（RACE 存 race_id、PROFESSION 存 profession_id、MANUAL 留空）。 */
    @Column(name = "SOURCE_ID", length = 32)
    private String sourceId;

    /** 取字典 {@code TALENT_HOLD_STATUS}（{@link TalentHoldStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CharacterTalentEntity() {
    }

    /** 新建一行「卡拥有天赋」：主键与审计时间由服务层给，状态与来源由调用动作决定。 */
    static CharacterTalentEntity create(String characterTalentId, LocalDateTime now,
                                        String characterId, String talentId,
                                        String sourceType, String sourceId, String status) {
        CharacterTalentEntity row = new CharacterTalentEntity();
        row.characterTalentId = characterTalentId;
        row.characterId = characterId;
        row.talentId = talentId;
        row.sourceType = sourceType;
        row.sourceId = sourceId;
        row.status = status;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getCharacterTalentId() {
        return characterTalentId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public String getTalentId() {
        return talentId;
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
