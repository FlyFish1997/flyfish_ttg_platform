package com.flyfish.prd.map;

/**
 * 「格类型体力」基础数据的传输对象（批次 55 / 契约 §59；批次 61 / 契约 §62 扩两个字段）。
 *
 * `GET` 返回**字典 `MAP_CELL_TYPE` 的全部码值**（含停用）每行四项：
 * `{cellType, cellTypeLabel, status, staminaCost}`——标签与启停状态来自字典，
 * 消耗来自本表或默认值。`PUT` 收 `{staminaCost}`，回同一形状（改后的那一行）。
 * 刻意不暴露 `cellTypeStaminaId` / 时间戳——这是**基础数据**，前端只按格类型读写。
 */
public final class CellTypeStaminaDtos {

    private CellTypeStaminaDtos() {
    }

    /**
     * 一行：格类型码值 + 中文标签 + 启停状态 + 体力消耗（0~99）。
     *
     * `status` 取字典的 `1 启用 / 0 停用`（与 `DictItemEntity` 同一口径）：
     * **停用类型也返回**（§62.1 第 2 条），前端据此显示状态标签；地图编辑器的类型下拉走字典公开读，
     * 自然不含停用项——那是另一个出口的事。
     */
    public record CellTypeStaminaView(
            String cellType,
            String cellTypeLabel,
            Integer status,
            Integer staminaCost) {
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
