package com.flyfish.prd.characterability;

/**
 * 角色天赋行的状态码值，对应字典 {@code TALENT_HOLD_STATUS}（批次 18 起使用，批次 30 收口）。
 *
 * 语义（契约 §37.3）：天赋**不可拆装**，所以只有「生效 / 失效」两态——
 * 停用（{@link #INVALID}）是「这条天赋暂时不生效」，不是删除（本批**不提供收回**）。
 * 手动启停只影响状态；刷新同步只会把「来源不在了」的行置失效（§37.4 第 3 条）。
 */
public final class TalentHoldStatuses {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "TALENT_HOLD_STATUS";

    /** 生效。 */
    public static final String EFFECTIVE = "EFFECTIVE";

    /** 失效（不可拆装，故没有「已拆下」这一态）。 */
    public static final String INVALID = "INVALID";

    private TalentHoldStatuses() {
    }
}
