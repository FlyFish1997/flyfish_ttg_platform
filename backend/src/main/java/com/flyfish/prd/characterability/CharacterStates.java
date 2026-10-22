package com.flyfish.prd.characterability;

/**
 * 角色状态（`T_CHARACTER_STATE`）用到的码值（批次 34 / D56，契约 §41.2；应用层校验第 60 条）。
 *
 * 真源仍是 {@code tools/schema/seeds/dict.json}，这里只是代码引用它时的名字：
 * - 行状态取字典 {@code CHARACTER_STATE_STATUS}：{@link #ACTIVE} / {@link #EXPIRED}；
 * - 行上的 `source_type` **复用字典 `BATTLE_BUFF_SOURCE`**（`SKILL` / `ITEM`），本类不重复定义；
 * - 有效属性视图里的 `sourceType` 用 {@link #VIEW_SOURCE_STATE}（`STATE`）与另外三路区分——
 *   它是**视图层**的展示码值，不是 `T_CHARACTER_STATE.source_type` 的落库值
 *   （落库值仍是技能 / 物品，来源名由它查定义表）。
 */
public final class CharacterStates {

    /** 行状态所属字典（契约 §41.2）。 */
    public static final String DICT_TYPE = "CHARACTER_STATE_STATUS";

    /** 生效中：只有它且 `remaining_rounds > 0` 才并入有效属性。 */
    public static final String ACTIVE = "ACTIVE";

    /** 已失效：回合递减到 0 时置它，**行保留不物理删除**（约定 2）。 */
    public static final String EXPIRED = "EXPIRED";

    /**
     * 有效属性视图 `EffectiveAttrModifierView.sourceType` 的「状态」码值（契约 §41.3）。
     *
     * 只出现在视图里：`T_CHARACTER_STATE.source_type` 落的是 `SKILL` / `ITEM`，
     * 视图要把它与天赋 / 被动技能 / 物品三路并列，所以统一显示成 `STATE` 并带剩余回合。
     */
    public static final String VIEW_SOURCE_STATE = "STATE";

    private CharacterStates() {
    }
}
