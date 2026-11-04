package com.flyfish.prd.buff;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 增减益的一行效果。对应 {@code T_BUFF_EFFECT}（批次 71 / D74，契约 §70.2 / 业务规则契约 §28 R2）。
 *
 * 真源是 {@code tools/schema/designs/t-buff-effect.json}，这里只映射，不靠 JPA 反改表。
 *
 * ## 一行 = 一种「改什么、改多少」
 *
 * - {@link #effectTarget} 决定语义（字典 {@code BUFF_EFFECT_TARGET}，{@link BuffEffectTargets}）：
 *   生命值 / 精神值 / 体力点 / 心灵点 / 职业点这五类是**即时结算**（施加上去时直接改角色卡当前值、
 *   到期不回滚）；{@code ATTR} 是**持续修正**（存活期间并入有效属性）。
 * - {@link #effectValue} 的正负就是**效果方向**——与 {@code T_BUFF.buff_category} 无关
 *   （业务规则 §28 R3 写清了理由：类别只是展示分类）。
 * - {@link #attrCode} **只有** `effect_target = ATTR` 时有值（取字典 {@code CHAR_ATTR}）；
 *   其它目标是 `NULL`，由写入口归一（契约 §70.4 第 4 条），读侧不区分 `NULL` 与空串。
 *
 * ## 唯一键只兜住 ATTR 行
 *
 * `uq_t_buff_effect (buff_id, effect_target, attr_code)`：H2 把 NULL 视为互不相同，
 * 而非 `ATTR` 行的 `attr_code` 是 NULL，所以「同一增减益同一非属性目标只能一行」
 * **只能由应用层保证**（{@code BuffService#validate} 的重复判定），这条唯一键只兜住 `ATTR` 行。
 * 别把它当成完整的重复防线。
 *
 * `reserve_1/2/3` 刻意不映射（与 {@code BuffEntity} 同一条纪律）。
 */
@Entity
@Table(name = "T_BUFF_EFFECT")
public class BuffEffectEntity {

    @Id
    @Column(name = "BUFF_EFFECT_ID", length = 32, nullable = false)
    private String buffEffectId;

    /** 所属增减益，存 {@code T_BUFF.buff_id}。**没有外键**（约定 7），归属由服务层维护。 */
    @Column(name = "BUFF_ID", length = 32)
    private String buffId;

    /** 作用目标，取字典 {@code BUFF_EFFECT_TARGET}。 */
    @Column(name = "EFFECT_TARGET", length = 64)
    private String effectTarget;

    /** 属性码，取字典 {@code CHAR_ATTR}；**只有** `effect_target = ATTR` 时有值。 */
    @Column(name = "ATTR_CODE", length = 64)
    private String attrCode;

    /** 效果数值：可为负、**不得为 0**、绝对值 ≤ 999（契约 §70.4 第 4 条）。 */
    @Column(name = "EFFECT_VALUE")
    private Integer effectValue;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BuffEffectEntity() {
    }

    /**
     * 新建一行效果：主键与审计时间由服务层给。
     *
     * 传入的 {@code attrCode} 必须**已经是归一后的值**（非 `ATTR` 目标传 `null`）：
     * 归一化在 {@code BuffService#validateEffects} 一处做，实体不重复判。
     */
    static BuffEffectEntity create(String buffEffectId, String buffId, String effectTarget,
                                   String attrCode, Integer effectValue, LocalDateTime now) {
        BuffEffectEntity effect = new BuffEffectEntity();
        effect.buffEffectId = buffEffectId;
        effect.buffId = buffId;
        effect.effectTarget = effectTarget;
        effect.attrCode = attrCode;
        effect.effectValue = effectValue;
        effect.createdAt = now;
        effect.updatedAt = now;
        return effect;
    }

    public String getBuffEffectId() {
        return buffEffectId;
    }

    public String getBuffId() {
        return buffId;
    }

    public String getEffectTarget() {
        return effectTarget;
    }

    public String getAttrCode() {
        return attrCode;
    }

    public Integer getEffectValue() {
        return effectValue;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }
}
