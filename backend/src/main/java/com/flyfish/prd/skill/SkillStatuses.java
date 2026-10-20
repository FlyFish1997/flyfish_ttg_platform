package com.flyfish.prd.skill;

/**
 * 技能定义的状态码值，对应字典 {@code ENABLE_STATUS}（批次 29，契约 §36）。
 *
 * 与 {@code RaceStatuses} / {@code ItemStatuses} 等**同一组码值**：真源在
 * {@code tools/schema/seeds/dict.json}，这里只是代码引用它时的名字。
 *
 * 口径：列表默认只出 {@link #ENABLED}，管理员可显式查 {@link #DISABLED}（§36.3）；
 * 停用 = 不再是「新授予 / 新装配」的来源，不是删除——本批**不提供定义删除**（§36.1 的不做）。
 */
public final class SkillStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private SkillStatuses() {
    }
}
