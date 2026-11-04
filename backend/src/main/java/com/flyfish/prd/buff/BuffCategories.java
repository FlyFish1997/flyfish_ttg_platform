package com.flyfish.prd.buff;

/**
 * 增减益类别码值（字典 {@code BUFF_CATEGORY}；批次 71 / D74，契约 §70.1 第 1 条、业务规则 §28 R3）。
 *
 * **这是展示分类，不参与任何计算**：效果方向由 {@code T_BUFF_EFFECT.effect_value} 的正负表达，
 * 一个 {@code DEBUFF} 也可以带正值效果。别在这里加 {@code isBeneficial()} 之类的推导——
 * 那会把「方向」偷偷绑回类别上，与用户口径正面冲突（业务规则 §28 R3 写清了理由）。
 */
public final class BuffCategories {

    /** 字典类型编码——校验 {@code buffCategory} 时用（码值真源是字典，不在这份常量里）。 */
    public static final String DICT_TYPE = "BUFF_CATEGORY";

    /** 增益。 */
    public static final String BUFF = "BUFF";

    /** 减益。 */
    public static final String DEBUFF = "DEBUFF";

    private BuffCategories() {
    }
}
