package com.flyfish.prd.item;

/**
 * 物品定义状态码值，对应字典 {@code ENABLE_STATUS}。
 *
 * 真源是 {@code tools/schema/seeds/dict.json}；同一组码值被种族 / 职业 / 物品 / 天赋 / 技能
 * 五张「定义表」共用（它们的状态是同一件事：这条定义还能不能用）。
 *
 * 语义落点（契约 §26.2 / §26.3）：
 * - 列表默认只出 {@link #ENABLED}；管理员可显式查 {@link #DISABLED}；
 * - **加物品时物品必须启用**，停用物品不能再被发到角色身上（已持有的不受影响——
 *   停用是「不再发放」，不是「从背包里收走」）。
 */
public final class ItemStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private ItemStatuses() {
    }
}
