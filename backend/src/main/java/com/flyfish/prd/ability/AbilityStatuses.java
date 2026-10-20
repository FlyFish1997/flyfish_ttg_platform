package com.flyfish.prd.ability;

/**
 * 自带能力清单行的状态码值，对应字典 {@code ENABLE_STATUS}（批次 29，契约 §36.2）。
 *
 * 与定义表的状态是**同一组码值**，但语义不同：这里管的是「这一行还算不算自带来源」。
 * 停用行**不物理删除**（约定 2）：从清单里移除一个能力 = 把行置 {@link #DISABLED}，
 * 重新加入时复用同一行（唯一键 `(owner_id, ability_type, ability_id)` 兜底）。
 */
public final class AbilityStatuses {

    /** 该行是自带来源（GET 只出这个状态）。 */
    public static final String ENABLED = "ENABLED";

    /** 该行不再作为自带来源（行保留，可被重新启用）。 */
    public static final String DISABLED = "DISABLED";

    private AbilityStatuses() {
    }
}
