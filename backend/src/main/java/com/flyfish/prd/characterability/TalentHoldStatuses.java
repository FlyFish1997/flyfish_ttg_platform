package com.flyfish.prd.characterability;

/**
 * 角色天赋行的状态码值，对应字典 {@code TALENT_HOLD_STATUS}（契约 §26 起使用，见契约 §37）。
 *
 * <p>语义（契约 **§94**，2026-11-17 起与技能统一）：**授予即生效**——
 * {@link #EFFECTIVE} = **已授予（生效）**，{@link #INVALID} = **已解除授予**（不再拥有它；
 * 行保留以便重新授予时复用，解除后可重新授予，不再 40934）。
 * 刷新同步把「来源不在了」的行置为 {@link #INVALID}（§37.4 第 3 条 / §94.3）。
 *
 * <p>字典中文仍是「生效 / 失效」，但**面板不再展示状态列**：行存在 = 已授予，行不列出 = 已解除。
 */
public final class TalentHoldStatuses {

    /** 字典类型编码。 */
    public static final String DICT_TYPE = "TALENT_HOLD_STATUS";

    /** 已授予（生效）。 */
    public static final String EFFECTIVE = "EFFECTIVE";

    /** 已解除授予（失效，可重新授予）。 */
    public static final String INVALID = "INVALID";

    private TalentHoldStatuses() {
    }
}
