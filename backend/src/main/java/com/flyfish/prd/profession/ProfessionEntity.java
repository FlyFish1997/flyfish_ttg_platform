package com.flyfish.prd.profession;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 职业定义。对应 {@code T_PROFESSION}——真源是 {@code tools/schema/designs/t-profession.json}，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 契约 §27 之前，这张表只被 {@code ReferenceValidator} 用 SQL 查存在性（建卡时
 * `professionId` 必须真实存在，应用层校验第 8 条）；批次 20 起有了自己的维护接口
 * （{@link ProfessionService}）。
 *
 * **职业等级经验曲线不在这里**：`T_PROFESSION_LEVEL_EXP` 是另一张表、另属成长批次（§27.8），
 * 所以本实体没有等级 / 经验字段——它们长在角色卡上（`profession_level` / `profession_exp`）。
 *
 * 批次 29（契约 §36.2）加 `skill_slot_limit`：同时装配技能的数量上限（0~99，0 = 不能装配；
 * **库内为空按 3 读**）。它是批次 30「装配校验第 52 条」的唯一数据来源——上限按职业配，
 * 天赋不设数量上限，所以这个列只出现在职业上。
 *
 * `reserve_1/2/3` 刻意不映射：本期没有对外的读写口径（与 {@code ItemEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_PROFESSION")
public class ProfessionEntity {

    @Id
    @Column(name = "PROFESSION_ID", length = 32, nullable = false)
    private String professionId;

    @Column(name = "PROFESSION_NAME", length = 200)
    private String professionName;

    @Column(name = "PROFESSION_DESC", length = 2000)
    private String professionDesc;

    /** 同时装配技能的数量上限（0~99；0 = 不能装配技能；库内为空按 3 读，契约 §36.2）。 */
    @Column(name = "SKILL_SLOT_LIMIT")
    private Integer skillSlotLimit;

    /** 状态，取字典 {@code ENABLE_STATUS}（{@link ProfessionStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ProfessionEntity() {
    }

    /** 新建一个职业定义：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static ProfessionEntity create(String professionId, LocalDateTime now) {
        ProfessionEntity profession = new ProfessionEntity();
        profession.professionId = professionId;
        profession.createdAt = now;
        profession.updatedAt = now;
        return profession;
    }

    public String getProfessionId() {
        return professionId;
    }

    public String getProfessionName() {
        return professionName;
    }

    public void setProfessionName(String professionName) {
        this.professionName = professionName;
    }

    public String getProfessionDesc() {
        return professionDesc;
    }

    public void setProfessionDesc(String professionDesc) {
        this.professionDesc = professionDesc;
    }

    public Integer getSkillSlotLimit() {
        return skillSlotLimit;
    }

    public void setSkillSlotLimit(Integer skillSlotLimit) {
        this.skillSlotLimit = skillSlotLimit;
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
