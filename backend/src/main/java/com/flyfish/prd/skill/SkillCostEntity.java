package com.flyfish.prd.skill;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 技能消耗行。对应 {@code T_SKILL_COST}——真源是 {@code tools/schema/designs/t-skill-cost.json}，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto:none}）。
 *
 * 一个技能可以挂**多条**消耗（生命值 / 精神值 / 职业点 / 心灵点 / 物品），施放时逐条扣减
 * （契约 §39.6）。`T_SKILL` 上不再有消耗列——旧的两列已迁移到本表，单一来源。
 *
 * 物品消耗有两种指定方式，**二选一**（服务层校验）：
 *
 * 1. `item_id` 非空 = 按**具体物品**消耗（指向 `T_ITEM.item_id`）；
 * 2. `item_type` 非空 = 按**物品类型**消耗（取字典 `ITEM_TYPE`），施放时在该类型里任选一件。
 */
@Entity
@Table(name = "T_SKILL_COST")
public class SkillCostEntity {

    @Id
    @Column(name = "SKILL_COST_ID", length = 32, nullable = false)
    private String skillCostId;

    /** 所属技能（指向 `T_SKILL.skill_id`；不建外键，删除由服务层整体替换保证）。 */
    @Column(name = "SKILL_ID", length = 32)
    private String skillId;

    /** 消耗类型，取字典 {@code SKILL_COST_TYPE}：HEALTH / SPIRIT / PROFESSION / MIND / ITEM。 */
    @Column(name = "COST_TYPE", length = 64)
    private String costType;

    /** 每次施放消耗的数量：`FIXED` 时 1~999；`PERCENT` 时是百分比 1~100。 */
    @Column(name = "COST_AMOUNT")
    private Integer costAmount;

    /** 数量口径（字典 `SKILL_COST_MODE`：FIXED / PERCENT；契约 §107）。 */
    @Column(name = "AMOUNT_MODE", length = 16)
    private String amountMode;

    /** 按具体物品消耗时填的物品 id；其余情况为空（与 `item_type` 二选一）。 */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    /** 按物品类型消耗时填的字典 `ITEM_TYPE` 码值；其余情况为空（与 `item_id` 二选一）。 */
    @Column(name = "ITEM_TYPE", length = 64)
    private String itemType;

    /** 排序号：保存时按提交顺序重排 0 起，读侧按它升序。 */
    @Column(name = "SORT_NO")
    private Integer sortNo;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected SkillCostEntity() {
    }

    static SkillCostEntity create(String skillCostId, String skillId, String costType,
                                  Integer costAmount, String amountMode, String itemId,
                                  String itemType, Integer sortNo, LocalDateTime now) {
        SkillCostEntity row = new SkillCostEntity();
        row.skillCostId = skillCostId;
        row.skillId = skillId;
        row.costType = costType;
        row.costAmount = costAmount;
        row.amountMode = amountMode;
        row.itemId = itemId;
        row.itemType = itemType;
        row.sortNo = sortNo;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getSkillCostId() {
        return skillCostId;
    }

    public String getSkillId() {
        return skillId;
    }

    public String getCostType() {
        return costType;
    }

    public Integer getCostAmount() {
        return costAmount;
    }

    public String getAmountMode() {
        return amountMode;
    }

    public String getItemId() {
        return itemId;
    }

    public String getItemType() {
        return itemType;
    }

    public Integer getSortNo() {
        return sortNo;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
