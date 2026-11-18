package com.flyfish.prd.ability;

/**
 * 凭据行的状态码值，对应字典 {@code ABILITY_GRANT_STATUS}（接口契约 §68.2 / §98.2、业务规则 §26 R6）。
 *
 * 这是第 55 个字典类型，与 {@code ENABLE_STATUS}（启用 / 停用）刻意分开：
 * 「这份凭据授予出去没有」是状态机的一件事，不是「这条定义还能不能用」。
 *
 * **语义按批次 106（契约 §98.2）改了，码值没有变**：一份凭据可授予**多张**卡之后，
 * 状态不再是「用完 / 没用完」，而是「授予过至少一张没有」——
 * {@link #PENDING} = 一张都还没授予；{@link #GRANTED} = 已至少授予过一张，**仍可继续授予别的卡**。
 * 因此 `GRANTED` **不再**是拒绝再次授予的理由（旧口径的 `40954` 已停止抛出）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码引用码值时的名字。
 */
public final class AbilityGrantStatuses {

    public static final String DICT_TYPE = "ABILITY_GRANT_STATUS";

    /**
     * 还没授予过任何卡：`granted_character_id` / `granted_at` 为空。
     *
     * 授予**一张**卡之后就离开这个状态；但离开它不代表不能再授予。
     */
    public static final String PENDING = "PENDING";

    /**
     * **已至少授予过一张卡**（仍然可以继续授予别的卡，**不是终态**）。
     *
     * `granted_character_id` / `granted_at` 记的是**最近一次**授予的卡与时间，
     * 不是「唯一一次」——一份凭据先后授予了 A、B 两张卡之后，这两列是 B 与授给 B 的时间。
     * 「已经授予到哪些卡」由 {@code AbilityGrantService#grantedCardsOf} 按角色能力行现算
     * （技能 `EQUIPPED` / 天赋 `EFFECTIVE`），不落在凭据行上。
     */
    public static final String GRANTED = "GRANTED";

    private AbilityGrantStatuses() {
    }
}
