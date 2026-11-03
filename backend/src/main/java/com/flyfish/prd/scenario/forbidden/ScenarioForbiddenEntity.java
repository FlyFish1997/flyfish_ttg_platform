package com.flyfish.prd.scenario.forbidden;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 剧本禁用清单的一行。对应 {@code T_SCENARIO_FORBIDDEN}（批次 70，契约 §69.2 / 业务规则 §27）。
 *
 * 真源是 {@code tools/schema/designs/t-scenario-forbidden.json}，这里只映射，不靠 JPA 反改表
 * （{@code ddl-auto: none}）。
 *
 * ## 一行 = 一种「某个剧本不许出现某个定义」
 *
 * - {@link #forbiddenType} 决定 {@link #targetId} 指向哪张定义表（字典 {@code FORBIDDEN_TYPE}）；
 * - 唯一键 `uq_t_scenario_forbidden (scenario_id, forbidden_type, target_id)` 保证同一剧本里
 *   同一类同一件东西只出现一次——`PUT` 的整体替换是「先删后建」，所以这条约束是并发下的最终防线。
 *
 * ## 为什么没有 `creator_id`、也没有状态列
 *
 * 清单是**剧本的属性**，不是一条独立的内容：谁能改由剧本的 `requireOwnedBy` 判（`40302`），
 * 而「这一行还有效吗」就是「它还在不在表里」——清单没有停用态（停用的是**被引用的定义**，
 * 那是定义表的 `status`，读侧从定义表取，见 {@code ForbiddenEntryView.definitionStatus}）。
 * 多一列状态就会多出「清单行停用了但没删」这种要另外定义语义的中间态，本批不需要。
 *
 * `reserve_1/2/3` 刻意不映射（与 {@code ItemEntity} / {@code TalentEntity} 同一条纪律）：
 * 本期没有对外的读写口径，映射了也只是多三处要维护的空字段。
 */
@Entity
@Table(name = "T_SCENARIO_FORBIDDEN")
public class ScenarioForbiddenEntity {

    @Id
    @Column(name = "SCENARIO_FORBIDDEN_ID", length = 32, nullable = false)
    private String scenarioForbiddenId;

    /** 所属剧本，存 {@code T_SCENARIO.scenario_id}。**没有外键**（约定 7），归属由服务层校验。 */
    @Column(name = "SCENARIO_ID", length = 32)
    private String scenarioId;

    /** 取字典 {@code FORBIDDEN_TYPE}（{@link ScenarioForbiddenTypes}）。 */
    @Column(name = "FORBIDDEN_TYPE", length = 64)
    private String forbiddenType;

    /** 被禁用的定义 ID：按 {@link #forbiddenType} 指向技能 / 天赋 / 物品表的主键。 */
    @Column(name = "TARGET_ID", length = 32)
    private String targetId;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ScenarioForbiddenEntity() {
    }

    /**
     * 新建一行：主键与审计时间由服务层给。
     *
     * `updated_at` 与 `created_at` 同值——本批没有「改一行」的动作，整体替换是删了重建，
     * 所以这一列只在建行时有值；留着它是为了与全库的审计列口径一致（每张表都有这两列）。
     */
    static ScenarioForbiddenEntity create(String scenarioForbiddenId, String scenarioId,
                                          String forbiddenType, String targetId,
                                          LocalDateTime now) {
        ScenarioForbiddenEntity row = new ScenarioForbiddenEntity();
        row.scenarioForbiddenId = scenarioForbiddenId;
        row.scenarioId = scenarioId;
        row.forbiddenType = forbiddenType;
        row.targetId = targetId;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getScenarioForbiddenId() {
        return scenarioForbiddenId;
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public String getForbiddenType() {
        return forbiddenType;
    }

    public String getTargetId() {
        return targetId;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
