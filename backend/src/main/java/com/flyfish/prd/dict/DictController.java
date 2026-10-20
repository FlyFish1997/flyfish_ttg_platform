package com.flyfish.prd.dict;

import com.flyfish.prd.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 字典接口。7 个端点（批次 28 加 5 个管理员维护入口，契约 §35.2）：
 *
 * | 方法 | 路径 | 谁 | 说明 |
 * |---|---|---|---|
 * | GET | `/api/dicts` | 登录 | 全量，按 `dictType` 分组，只含启用项 |
 * | GET | `/api/dicts/{dictType}` | 登录 | 单个类型；类型不存在 → **空数组**（不是 404） |
 * | GET | `/api/admin/dicts` | **管理员** | 全量（**含停用**），排序同公开读 |
 * | POST | `/api/dicts/{dictType}` | **管理员** | 新增码值（恒启用） |
 * | PUT | `/api/dicts/{dictType}/items/{dictId}` | **管理员** | 改名称 / 排序 / 颜色（整体替换） |
 * | POST | `/api/dicts/{dictType}/items/{dictId}/enable` `/disable` | **管理员** | 启停（幂等） |
 *
 * **公开读两个端点一行不改**（批次 2 冻结）：任何登录用户可读，刻意不挂 `@PreAuthorize`——
 * 它们对角色没有要求，挂上只会多一层无用判定。批次 28 只**新增**管理员写侧，
 * 停用后从公开读消失、再启用恢复是既有"只出启用项"的直接结果，没有改读侧逻辑。
 *
 * ⚠️ 也**刻意不把公开读加进 SecurityConfig 的 permitAll**：字典是内部码表，
 * 匿名不该能枚举出系统里有哪些枚举值。
 *
 * 管理员判定用 `hasRole('ADMIN')` 的既有写法（与 {@code ItemController} /
 * {@code RaceController} 一致）：{@code Roles.ADMIN} 是裸字符串 {@code "ADMIN"}，
 * 直接写进注解不是 SpEL，会启动即报错。
 *
 * **无删除路由**：删掉一个码值等于让历史数据变成"未知码"，所以只提供停用（§35.2）。
 */
@RestController
@RequestMapping("/api")
public class DictController {

    private final DictService dictService;
    private final DictAdminService dictAdminService;

    public DictController(DictService dictService, DictAdminService dictAdminService) {
        this.dictService = dictService;
        this.dictAdminService = dictAdminService;
    }

    // ---------- 公开读（批次 2 冻结，一行不改）----------

    @GetMapping("/dicts")
    public ApiResponse<List<DictDtos.DictGroupView>> all() {
        return ApiResponse.ok(dictService.listGrouped());
    }

    @GetMapping("/dicts/{dictType}")
    public ApiResponse<List<DictDtos.DictItemView>> byType(@PathVariable String dictType) {
        return ApiResponse.ok(dictService.listByType(dictType));
    }

    // ---------- 管理员维护（批次 28，契约 §35.2）----------

    /** 全量（**含停用**），维护页用；字段与公开读同一 `DictItemView`（11 字段形状不变）。 */
    @GetMapping("/admin/dicts")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<DictDtos.DictGroupView>> adminAll() {
        return ApiResponse.ok(dictAdminService.listAllGrouped());
    }

    /** 新增码值：未知类型 / 字段非法 → `40000`；同类型码值重复（含停用项）→ `40932`。 */
    @PostMapping("/dicts/{dictType}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DictDtos.DictItemView> create(
            @PathVariable String dictType,
            @RequestBody DictDtos.CreateDictItemRequest request) {
        return ApiResponse.ok(dictAdminService.create(dictType, request));
    }

    /** 改名称 / 排序 / 颜色（整体替换）；`dictId` 不存在或不属于该 `dictType` → `40421`。 */
    @PutMapping("/dicts/{dictType}/items/{dictId}")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DictDtos.DictItemView> update(
            @PathVariable String dictType,
            @PathVariable String dictId,
            @RequestBody DictDtos.UpdateDictItemRequest request) {
        return ApiResponse.ok(dictAdminService.update(dictType, dictId, request));
    }

    /** 启用（幂等）；不存在 / 跨类型 → `40421`。 */
    @PostMapping("/dicts/{dictType}/items/{dictId}/enable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DictDtos.DictItemView> enable(
            @PathVariable String dictType,
            @PathVariable String dictId) {
        return ApiResponse.ok(dictAdminService.enable(dictType, dictId));
    }

    /** 停用（幂等）；不存在 / 跨类型 → `40421`。停用项仍占码值名，也立刻从公开读消失。 */
    @PostMapping("/dicts/{dictType}/items/{dictId}/disable")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<DictDtos.DictItemView> disable(
            @PathVariable String dictType,
            @PathVariable String dictId) {
        return ApiResponse.ok(dictAdminService.disable(dictType, dictId));
    }
}
