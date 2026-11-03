package com.flyfish.prd.ability;

/**
 * 待授予行的状态码值，对应字典 {@code ABILITY_GRANT_STATUS}（接口契约 §68.2 / 业务规则 §26 R6）。
 *
 * 这是本批**新增的第 55 个字典类型**，与 {@code ENABLE_STATUS}（启用 / 停用）刻意分开：
 * 「这条凭据用掉没有」是状态机的一件事，不是「这条定义还能不能用」。
 *
 * 真源在 {@code tools/schema/seeds/dict.json}，这里只是代码引用码值时的名字。
 */
public final class AbilityGrantStatuses {

    public static final String DICT_TYPE = "ABILITY_GRANT_STATUS";

    /** 待授予：可以在「我的待授予」里被授予到一张自己的卡。 */
    public static final String PENDING = "PENDING";

    /** 已授予：已经落到某张卡上（`granted_character_id` / `granted_at` 有值），不能再授予。 */
    public static final String GRANTED = "GRANTED";

    private AbilityGrantStatuses() {
    }
}
