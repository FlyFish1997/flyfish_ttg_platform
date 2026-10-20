package com.flyfish.prd.ability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 种族自带能力清单行。对应 {@code T_RACE_ABILITY}——真源是
 * {@code tools/schema/designs/t-race-ability.json}，这里只映射，不靠 JPA 反改表。
 *
 * 一条行 = 「这个种族自带这个天赋 / 技能」：`ability_type` 取字典 {@code ABILITY_TYPE}
 * （`TALENT` / `SKILL`），`ability_id` 按类型指向 `T_TALENT.talent_id` / `T_SKILL.skill_id`
 * （**没有外键**，存在性由应用层校验，§36.4 的 40422 / 40423）。
 *
 * 停用行表示「不再作为自带来源」，**不物理删除**（§36.2）：整体替换时缺的置 `DISABLED`、
 * 重新加入复用同一行——唯一键 `(race_id, ability_type, ability_id)` 保证不会插出第二条。
 *
 * `reserve_1/2/3` 刻意不映射：本期没有对外的读写口径（与 {@code ItemEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_RACE_ABILITY")
public class RaceAbilityEntity implements AbilityRow {

    @Id
    @Column(name = "RACE_ABILITY_ID", length = 32, nullable = false)
    private String raceAbilityId;

    @Column(name = "RACE_ID", length = 32)
    private String raceId;

    /** 取字典 {@code ABILITY_TYPE}（{@link AbilityTypes}）。 */
    @Column(name = "ABILITY_TYPE", length = 64)
    private String abilityType;

    /** 按 `ability_type` 指向天赋 / 技能定义的主键。 */
    @Column(name = "ABILITY_ID", length = 32)
    private String abilityId;

    /** 取字典 {@code ENABLE_STATUS}（{@link AbilityStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected RaceAbilityEntity() {
    }

    /** 新建一条自带来源行：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static RaceAbilityEntity create(String raceAbilityId, LocalDateTime now, String raceId,
                                    String abilityType, String abilityId, String status) {
        RaceAbilityEntity row = new RaceAbilityEntity();
        row.raceAbilityId = raceAbilityId;
        row.raceId = raceId;
        row.abilityType = abilityType;
        row.abilityId = abilityId;
        row.status = status;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getRaceAbilityId() {
        return raceAbilityId;
    }

    public String getRaceId() {
        return raceId;
    }

    @Override
    public String getAbilityId() {
        return abilityId;
    }

    @Override
    public String getAbilityType() {
        return abilityType;
    }

    @Override
    public String getStatus() {
        return status;
    }

    @Override
    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
