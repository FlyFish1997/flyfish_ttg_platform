package com.flyfish.prd.buff;

/**
 * 增减益效果目标的码值（字典 {@code BUFF_EFFECT_TARGET}；批次 71 / D74，契约 §70.2 / 业务规则 §28 R2）。
 *
 * ## 六个码值，两类消费路径（这是为什么要写全六个常量）
 *
 * | 码值 | 语义 | 谁消费、落到哪 |
 * |---|---|---|
 * | `HEALTH_POINT` | 生命值 | 即时结算 → `T_CHARACTER.health_point` |
 * | `SPIRIT_POINT` | 精神值 | 即时结算 → `T_CHARACTER.spirit_point` |
 * | `STAMINA_POINT` | 体力点 | 即时结算 → `T_CHARACTER.stamina_point` |
 * | `MIND_POINT` | 心灵点 | 即时结算 → `T_CHARACTER.mind_point` |
 * | `PROFESSION_POINT` | 职业点 | 即时结算 → `T_CHARACTER.profession_point` |
 * | `ATTR` | 五项属性 | **不落列**：按 `attr_code` 并入有效属性，只在战役内生效 |
 *
 * 前五个都是「施加那一刻直接改角色卡当前值、到期不回滚」（业务规则 §28 R2 的第 1 行），
 * 但**写的是五个不同的列**——所以它们必须各有常量：{@code CampaignBuffService} 的即时结算
 * 按目标分流落列，没有常量就只能在那里再抄一份码值字符串，那才是真正的「两个真源」。
 *
 * `ATTR` 是唯一的**持续修正**类目标，也是 {@code T_BUFF_EFFECT.attr_code} 落值与否的开关
 * （契约 §70.4 第 4 条 + Lead 2026-11-04 裁定：非 `ATTR` 目标给了真实 `attrCode` → `40000`；
 * `null` / 空白串仍豁免，归一为 {@code null} 不算错）。
 *
 * 码值的启用状态仍由 {@code DictService#requireCode} 在写入口校验：这里只是代码引用它时的名字，
 * 真源是 {@code tools/schema/seeds/dict.json}。
 */
public final class BuffEffectTargets {

    /** 字典类型编码——校验 {@code effectTarget} 时用。 */
    public static final String DICT_TYPE = "BUFF_EFFECT_TARGET";

    /** 生命值：即时结算，落 {@code T_CHARACTER.health_point}，封顶到 `health_point_max` 且不低于 0。 */
    public static final String HEALTH_POINT = "HEALTH_POINT";

    /** 精神值：即时结算，落 {@code T_CHARACTER.spirit_point}，封顶到对应上限列且不低于 0。 */
    public static final String SPIRIT_POINT = "SPIRIT_POINT";

    /** 体力点：即时结算，落 {@code T_CHARACTER.stamina_point}，封顶到对应上限列且不低于 0。 */
    public static final String STAMINA_POINT = "STAMINA_POINT";

    /** 心灵点：即时结算，落 {@code T_CHARACTER.mind_point}；**没有上限列**，只保证不低于 0。 */
    public static final String MIND_POINT = "MIND_POINT";

    /** 职业点：即时结算，落 {@code T_CHARACTER.profession_point}；**没有上限列**，只保证不低于 0。 */
    public static final String PROFESSION_POINT = "PROFESSION_POINT";

    /**
     * 五项属性：**唯一的持续修正类**目标，不落列，按 {@link BuffEffectEntity#getAttrCode()} 并入
     * 有效属性（只在战役内生效，契约 §70.9）。
     */
    public static final String ATTR = "ATTR";

    private BuffEffectTargets() {
    }
}
