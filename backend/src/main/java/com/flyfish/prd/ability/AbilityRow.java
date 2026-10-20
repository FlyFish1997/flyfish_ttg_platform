package com.flyfish.prd.ability;

import java.time.LocalDateTime;

/**
 * 两张自带清单表（`T_RACE_ABILITY` / `T_PROFESSION_ABILITY`）的公共形状。
 *
 * 为什么抽这个接口：「PUT 整体替换」的语义与两张表**逐字相同**（新列表启用 / 缺的插入 /
 * 不在列表的置停用，不删行，§36.3），只有 owner 列名（`race_id` / `profession_id`）不同。
 * 让 {@link AbilityService} 对着接口写一遍替换逻辑，比对着两个实体抄两遍更不容易漂移。
 *
 * 只是**替换逻辑的视图**，不是 JPA 继承：两张表各是各的实体，映射关系不因这个接口改变。
 */
interface AbilityRow {

    String getAbilityId();

    String getAbilityType();

    String getStatus();

    void setStatus(String status);

    void setUpdatedAt(LocalDateTime updatedAt);
}
