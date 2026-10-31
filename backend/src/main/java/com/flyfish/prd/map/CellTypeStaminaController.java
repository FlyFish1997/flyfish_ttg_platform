package com.flyfish.prd.map;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 「格类型体力」基础数据维护（批次 55 / 契约 §59，2 个端点，**仅管理员**）。
 *
 * | 方法 | 路径 | 说明 |
 * |---|---|---|
 * | GET | `/api/admin/cell-type-stamina` | 五行 `{cellType, staminaCost}`；库中无行时返回默认值 |
 * | PUT | `/api/admin/cell-type-stamina/{cellType}` | upsert 一行；未知 `cellType` → `40000` |
 *
 * 权限用 `hasRole('ADMIN')` 的既有写法（与 {@code DictController} / {@code ItemController} 一致）：
 * 非管理员 → `40300`（由 {@code GlobalExceptionHandler} 统一翻）。
 *
 * 没有 POST / DELETE：五个格类型是字典码值，集合固定；维护动作只有「改这五行的数值」。
 */
@RestController
@RequestMapping("/api/admin/cell-type-stamina")
public class CellTypeStaminaController {

    private final CellTypeStaminaService cellTypeStaminaService;

    public CellTypeStaminaController(CellTypeStaminaService cellTypeStaminaService) {
        this.cellTypeStaminaService = cellTypeStaminaService;
    }

    /** 五行，固定顺序 FLOOR / WALL / OBSTACLE / WATER / RUINS。 */
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<CellTypeStaminaDtos.CellTypeStaminaView>> list() {
        return ApiResponse.ok(cellTypeStaminaService.list());
    }

    /** 改一行的默认体力消耗（0~99），返回改后的行。 */
    @PutMapping("/{cellType}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<CellTypeStaminaDtos.CellTypeStaminaView> update(
            @PathVariable String cellType,
            @RequestBody CellTypeStaminaDtos.SaveCellTypeStaminaRequest request) {
        return ApiResponse.ok(cellTypeStaminaService.update(cellType, request.staminaCost()));
    }
}
