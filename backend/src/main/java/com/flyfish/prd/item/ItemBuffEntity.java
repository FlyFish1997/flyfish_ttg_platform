package com.flyfish.prd.item;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 物品增减益行。对应 {@code T_ITEM_BUFF}（契约 §78.1 / 业务规则 §35 R1）。
 *
 * 真源是 {@code tools/schema/designs/t-item-buff.json}，这里只映射，不靠 JPA 反改表
 * （{@code ddl-auto:none}）。
 *
 * ## 一行 = 「这个物品挂哪个增减益、作用几个回合、作用给谁、什么时候挂」
 *
 * - {@link #buffId} 指向增减益定义 {@code T_BUFF.buff_id}（**没有外键**，约定 7）；
 * - {@link #targetType} 取字典 {@code ITEM_BUFF_TARGET}（{@link ItemBuffTargets}）：
 *   `SELF` 挂到使用者、`USE_TARGET` 挂到被使用对象（业务规则 §35 R5 / R6）；
 * - {@link #timingType} 取字典 {@code ITEM_BUFF_TIMING}（{@link ItemBuffTimings}）：
 *   `HOLD` 只在回合开始挂、`USE` 在使用物品时挂（业务规则 §35 R3 / R5）；
 *   **`targetType = USE_TARGET` 时固定为 `USE`**（用户规则 8，后端归一、不报错）；
 * - {@link #durationRounds} 是**本行的**作用回合数：1~99，**物品没有无限回合**
 *   （契约 §78.1：`-1` 只允许出现在技能被动自身行上）。
 *
 * 唯一键 `uq_t_item_buff (item_id, buff_id, target_type, timing_type)` 是「同一物品同一增减益
 * 同一作用对象同一时点只允许一行」的落点；保存是**整体替换**（先删后插，见
 * {@link ItemBuffRepository}），所以这条约束是并发下的最终防线。
 *
 * `reserve_1/2/3` 刻意不映射（与 {@code ScenarioForbiddenEntity} / {@code ItemEntity}
 * 同一条纪律）：本期没有对外的读写口径。
 */
@Entity
@Table(name = "T_ITEM_BUFF")
public class ItemBuffEntity {

    @Id
    @Column(name = "ITEM_BUFF_ID", length = 32, nullable = false)
    private String itemBuffId;

    /** 所属物品，存 {@code T_ITEM.item_id}。**没有外键**（约定 7），归属由服务层校验。 */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    /** 增减益定义，存 {@code T_BUFF.buff_id}。 */
    @Column(name = "BUFF_ID", length = 32)
    private String buffId;

    /** 作用回合数（1~99；**物品没有无限回合**，契约 §78.1）。 */
    @Column(name = "DURATION_ROUNDS")
    private Integer durationRounds;

    /** 作用对象，取字典 {@code ITEM_BUFF_TARGET}（`SELF` / `USE_TARGET`）。 */
    @Column(name = "TARGET_TYPE", length = 64)
    private String targetType;

    /** 作用时点，取字典 {@code ITEM_BUFF_TIMING}（`HOLD` / `USE`）。 */
    @Column(name = "TIMING_TYPE", length = 64)
    private String timingType;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ItemBuffEntity() {
    }

    /**
     * 新建一行：主键与审计时间由服务层给。
     *
     * `updated_at` 与 `created_at` 同值——本表没有「改一行」的动作，`PUT` 是删了重建
     * （与 {@code ScenarioForbiddenEntity#create} 同一条理由）。
     */
    static ItemBuffEntity create(String itemBuffId, String itemId, String buffId,
                                 Integer durationRounds, String targetType, String timingType,
                                 LocalDateTime now) {
        ItemBuffEntity row = new ItemBuffEntity();
        row.itemBuffId = itemBuffId;
        row.itemId = itemId;
        row.buffId = buffId;
        row.durationRounds = durationRounds;
        row.targetType = targetType;
        row.timingType = timingType;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getItemBuffId() {
        return itemBuffId;
    }

    public String getItemId() {
        return itemId;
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

    public String getTimingType() {
        return timingType;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
