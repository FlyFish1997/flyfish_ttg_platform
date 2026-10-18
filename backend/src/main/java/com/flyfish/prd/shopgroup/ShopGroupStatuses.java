package com.flyfish.prd.shopgroup;

/**
 * 店家分组的启用状态码值，对应字典 {@code ENABLE_STATUS}（批次 22，契约 §29.2）。
 *
 * 与 `RaceStatuses` / `ProfessionStatuses` / `ItemStatuses` 共用同一组码值——它们表达的
 * 都是「这条定义还能不能用」。**不新增字典类型**（§29.2：字典种子仍是 103 条）。
 */
public final class ShopGroupStatuses {

    public static final String ENABLED = "ENABLED";
    public static final String DISABLED = "DISABLED";

    private ShopGroupStatuses() {
    }
}
