package com.flyfish.prd.map;

/**
 * 「格类型体力」基础数据的传输对象（批次 55 / 契约 §59）。
 *
 * 两个端点形状都很小：`GET` 返回五行 `{cellType, staminaCost}`，`PUT` 收 `{staminaCost}`
 * 并回同一行。刻意不暴露 `cellTypeStaminaId` / 时间戳——这是**基础数据**，前端只按格类型读写。
 */
public final class CellTypeStaminaDtos {

    private CellTypeStaminaDtos() {
    }

    /** 一行：格类型码值 + 默认体力消耗（0~99）。 */
    public record CellTypeStaminaView(String cellType, Integer staminaCost) {
    }

    /**
     * 改一行的请求。
     *
     * 只有 `staminaCost` 一个字段；**不挂 Bean Validation**：缺失 / 越界统一报 `40000`，
     * 而「判定顺序与提示语」由服务层掌握（与物品 / 技能定义同一条纪律）。
     */
    public record SaveCellTypeStaminaRequest(Integer staminaCost) {
    }
}
