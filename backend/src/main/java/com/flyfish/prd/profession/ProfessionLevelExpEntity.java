package com.flyfish.prd.profession;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 职业等级经验曲线的一行。对应 {@code T_PROFESSION_LEVEL_EXP}——真源是
 * {@code tools/schema/designs/t-profession-level-exp.json}，这里只映射，不靠 JPA 反改表
 * （{@code ddl-auto: none}）。
 *
 * **表早在批次 8 就建好并接进升级逻辑**（{@code CharacterProgressService#curveOf} 只读启用行），
 * 但一直没有维护入口与种子行；批次 44（契约 §50）补上管理员维护端点，本实体就是那 5 个端点的
 * 读写目标。语义按 §50.1 第 4 条：曲线唯一的消费者仍是 {@code CharacterProgressService}——
 * **只读 {@code status = 启用} 的行、按 `profession_level` 升序累加**；停用一行 = 该级门槛消失。
 *
 * 一行 = 一个等级的「升到下一级所需经验」（`required_exp`），不是累计值——累计由读取方算。
 * 同一职业同一等级只有一行：库内唯一索引 {@code uq_t_profession_level_exp (profession_id, profession_level)}
 * 是最终防线，应用层前置判重是为了给出 {@code 40947}（契约 §50.3 第 3 行）。
 *
 * `reserve_1/2/3` 刻意不映射：本期没有对外的读写口径（与 {@link ProfessionEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_PROFESSION_LEVEL_EXP")
public class ProfessionLevelExpEntity {

    @Id
    @Column(name = "PROFESSION_LEVEL_EXP_ID", length = 32, nullable = false)
    private String professionLevelExpId;

    /** 所属职业（存 `T_PROFESSION.profession_id`）。 */
    @Column(name = "PROFESSION_ID", length = 32)
    private String professionId;

    /** 职业等级（1..999，契约 §50.3）：这一行说的是「从这个等级升下一级」。 */
    @Column(name = "PROFESSION_LEVEL")
    private Integer professionLevel;

    /** 从该等级升到下一级所需的经验值（1..999999，契约 §50.3；0 / 负会让该级永远升不上去）。 */
    @Column(name = "REQUIRED_EXP")
    private Integer requiredExp;

    /** 状态，取字典 {@code ENABLE_STATUS}（{@link ProfessionStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ProfessionLevelExpEntity() {
    }

    /** 新建一行曲线：主键与审计时间由服务层给，状态由服务层定（新行一律启用，§50.2）。 */
    static ProfessionLevelExpEntity create(String professionLevelExpId, LocalDateTime now) {
        ProfessionLevelExpEntity row = new ProfessionLevelExpEntity();
        row.professionLevelExpId = professionLevelExpId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getProfessionLevelExpId() {
        return professionLevelExpId;
    }

    public String getProfessionId() {
        return professionId;
    }

    public void setProfessionId(String professionId) {
        this.professionId = professionId;
    }

    public Integer getProfessionLevel() {
        return professionLevel;
    }

    public void setProfessionLevel(Integer professionLevel) {
        this.professionLevel = professionLevel;
    }

    public Integer getRequiredExp() {
        return requiredExp;
    }

    public void setRequiredExp(Integer requiredExp) {
        this.requiredExp = requiredExp;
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
