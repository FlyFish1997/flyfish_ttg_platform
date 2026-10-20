package com.flyfish.prd.characterability;

/**
 * 角色能力行的来源类型码值，对应字典 {@code ABILITY_SOURCE}（批次 30，契约 §37.2）。
 *
 * 为什么要有这一列：`T_CHARACTER_TALENT` / `T_CHARACTER_SKILL` 的行有两种来路——
 * 「种族 / 职业自带」与「商家手动授予」。刷新同步只该动前者：手动授予的行如果也被
 * 自动失效，商家给的奖励会在一次刷新后凭空消失（§37.4 第 4 条）。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码引用码值时的名字。
 */
public final class AbilitySources {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "ABILITY_SOURCE";

    /** 种族自带：`source_id` 记 `race_id`。 */
    public static final String RACE = "RACE";

    /** 职业自带：`source_id` 记 `profession_id`。 */
    public static final String PROFESSION = "PROFESSION";

    /** 手动授予：`source_id` 留空，**刷新同步永不动它**。 */
    public static final String MANUAL = "MANUAL";

    private AbilitySources() {
    }
}
