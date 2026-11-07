package com.flyfish.prd.skill;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 技能增减益行。对应 {@code T_SKILL_BUFF}（契约 §78.1 / 业务规则 §35 R1）。
 *
 * 真源是 {@code tools/schema/designs/t-skill-buff.json}，这里只映射，不靠 JPA 反改表
 * （{@code ddl-auto:none}）。
 *
 * ## 一行 = 「这个技能挂哪个增减益、作用几个回合、作用给谁」
 *
 * - {@link #buffId} 指向增减益定义 {@code T_BUFF.buff_id}（**没有外键**，约定 7）；
 * - {@link #targetType} 取字典 {@code SKILL_BUFF_TARGET}（{@link SkillBuffTargets}）：
 *   `SELF` 挂到施放者、`CAST_TARGET` 挂到被施放对象（业务规则 §35 R5 / R6）；
 * - {@link #durationRounds} 是**本行的**作用回合数（覆盖增减益定义的默认值）：
 *   主动技能 1~99；被动技能只有「自身」行且归一为 **`-1`（无限回合）**
 *   （契约 §78.1：`-1` 是无限哨兵，`T_CAMPAIGN_BUFF.remaining_rounds = -1` 永不递减）。
 *
 * 唯一键 `uq_t_skill_buff (skill_id, buff_id, target_type)` 是「同一技能同一增减益同一作用对象
 * 只允许一行」的落点；保存是**整体替换**（先删后插，见 {@link SkillBuffRepository}），
 * 所以这条约束是并发下的最终防线。
 *
 * `reserve_1/2/3` 刻意不映射（与 {@code ScenarioForbiddenEntity} / {@code ItemEntity}
 * 同一条纪律）：本期没有对外的读写口径。
 */
@Entity
@Table(name = "T_SKILL_BUFF")
public class SkillBuffEntity {

    @Id
    @Column(name = "SKILL_BUFF_ID", length = 32, nullable = false)
    private String skillBuffId;

    /** 所属技能，存 {@code T_SKILL.skill_id}。**没有外键**（约定 7），归属由服务层校验。 */
    @Column(name = "SKILL_ID", length = 32)
    private String skillId;

    /** 增减益定义，存 {@code T_BUFF.buff_id}。 */
    @Column(name = "BUFF_ID", length = 32)
    private String buffId;

    /** 作用回合数（主动 1~99；被动自身行恒 `-1` = 无限回合，契约 §78.1）。 */
    @Column(name = "DURATION_ROUNDS")
    private Integer durationRounds;

    /** 作用对象，取字典 {@code SKILL_BUFF_TARGET}（`SELF` / `CAST_TARGET`）。 */
    @Column(name = "TARGET_TYPE", length = 64)
    private String targetType;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected SkillBuffEntity() {
    }

    /**
     * 新建一行：主键与审计时间由服务层给。
     *
     * `updated_at` 与 `created_at` 同值——本表没有「改一行」的动作，`PUT` 是删了重建
     * （与 {@code ScenarioForbiddenEntity#create} 同一条理由）。
     */
    static SkillBuffEntity create(String skillBuffId, String skillId, String buffId,
                                  Integer durationRounds, String targetType, LocalDateTime now) {
        SkillBuffEntity row = new SkillBuffEntity();
        row.skillBuffId = skillBuffId;
        row.skillId = skillId;
        row.buffId = buffId;
        row.durationRounds = durationRounds;
        row.targetType = targetType;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getSkillBuffId() {
        return skillBuffId;
    }

    public String getSkillId() {
        return skillId;
    }

    public String getBuffId() {
        return buffId;
    }

    public Integer getDurationRounds() {
        return durationRounds;
    }

    public String getTargetType() {
        return targetType;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
