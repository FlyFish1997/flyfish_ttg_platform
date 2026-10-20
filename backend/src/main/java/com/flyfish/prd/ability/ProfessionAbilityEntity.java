package com.flyfish.prd.ability;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 职业自带能力清单行。对应 {@code T_PROFESSION_ABILITY}——与 {@link RaceAbilityEntity}
 * **逐字同形**，只有 owner 列换成 `profession_id`（§36.2 的两张平行表）。
 *
 * 两条表为什么不合并成一张：owner 是两种独立实体（种族 / 职业），合并成
 * `(owner_type, owner_id)` 会让查询多一个协调列、且 `owner_type` 与 `ability_type`
 * 两个方向码值混在一张表里更难读；两张平行表的代价只是多一个实体。
 *
 * 停用行表示「不再作为自带来源」，**不物理删除**：整体替换时缺的置 `DISABLED`。
 */
@Entity
@Table(name = "T_PROFESSION_ABILITY")
public class ProfessionAbilityEntity implements AbilityRow {

    @Id
    @Column(name = "PROFESSION_ABILITY_ID", length = 32, nullable = false)
    private String professionAbilityId;

    @Column(name = "PROFESSION_ID", length = 32)
    private String professionId;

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

    protected ProfessionAbilityEntity() {
    }

    /** 新建一条自带来源行：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static ProfessionAbilityEntity create(String professionAbilityId, LocalDateTime now,
                                          String professionId, String abilityType,
                                          String abilityId, String status) {
        ProfessionAbilityEntity row = new ProfessionAbilityEntity();
        row.professionAbilityId = professionAbilityId;
        row.professionId = professionId;
        row.abilityType = abilityType;
        row.abilityId = abilityId;
        row.status = status;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getProfessionAbilityId() {
        return professionAbilityId;
    }

    public String getProfessionId() {
        return professionId;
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
