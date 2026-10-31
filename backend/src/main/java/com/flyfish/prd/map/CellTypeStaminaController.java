package com.flyfish.prd.map;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.Roles;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 「格类型体力」基础数据（批次 55 / 契约 §59；批次 61 / 契约 §62 改权限与返回行数，2 个端点）。
 *
 * | 方法 | 路径 | 谁 | 说明 |
 * |---|---|---|---|
 * | GET | `/api/admin/cell-type-stamina` | **店家 / 管理员** | 字典 `MAP_CELL_TYPE` 全部码值（含停用）`{cellType, cellTypeLabel, status, staminaCost}`；库中无行时返回默认值 |
 * | PUT | `/api/admin/cell-type-stamina/{cellType}` | **仅管理员** | upsert 一行；码值必须存在于字典（含停用），否则 `40000` |
 *
 * 为什么读放开到店家（§62.1 第 2 条）：地图编辑器要按格类型**自动带入** `move_cost`，
 * 店家编辑地图时必须能读这张表。**写仍然只有管理员**（权限是两条独立的注解）。
 *
 * 为什么返回行数不再固定 5 行：格类型码值的唯一真源是字典 `MAP_CELL_TYPE`，
 * 管理员在「基础数据维护 → 字典」新增类型后，「格类型体力」页签要自动出现该行（默认 1）。
 * 停用类型也返回——停用只表示「编辑器下拉里不再出现」，不抹掉它的基础数据。
 *
 * 权限写法沿用既有：店家 / 管理员用 {@link Roles#SHOP_OR_ADMIN}（玩家 → `40300`），
 * 管理员用 `hasRole('ADMIN')`；匿名一律 `401`（由安全过滤器链统一翻）。
 * 没有 POST / DELETE：类型的增删改**不在这里**（仍走字典页签），本端点只改数值。
 */
@RestController
@RequestMapping("/api/admin/cell-type-stamina")
public class CellTypeStaminaController {

    private final CellTypeStaminaService cellTypeStaminaService;

    public CellTypeStaminaController(CellTypeStaminaService cellTypeStaminaService) {
        this.cellTypeStaminaService = cellTypeStaminaService;
    }

    /** 字典 `MAP_CELL_TYPE` 的全部码值（含停用），按字典的 `sortNo` 排序。 */
    @GetMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CellTypeStaminaDtos.CellTypeStaminaView>> list() {
        return ApiResponse.ok(cellTypeStaminaService.list());
    }

    /** 改一行的默认体力消耗（0~99），返回改后的行。仅管理员。 */
    @PutMapping("/{cellType}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<CellTypeStaminaDtos.CellTypeStaminaView> update(
            @PathVariable String cellType,
            @RequestBody CellTypeStaminaDtos.SaveCellTypeStaminaRequest request) {
        return ApiResponse.ok(cellTypeStaminaService.update(cellType, request.staminaCost()));
    }
}
