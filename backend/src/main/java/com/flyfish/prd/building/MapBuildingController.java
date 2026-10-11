package com.flyfish.prd.building;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 建筑落位接口（`/api/maps/{mapId}/buildings/**`）。
 *
 * 与地图模块的 `/api/maps/**` 按**完整路径**分工：那边管地图与地图格子，
 * 这里管"摆在地图上的建筑"，`/buildings` 这一段不重叠。
 *
 * 四条都要求**调用方是地图归属方**；地图本期只对归属方可见，所以非归属方拿到的是
 * **40407**（不是 403——403 等于承认这张图存在，§7.2 判法总纲「不可见 → 404」）。
 * 写接口额外用 {@code SHOP_OR_ADMIN} 挡住玩家账号（40300）。
 */
@RestController
@RequestMapping("/api/maps")
public class MapBuildingController {

    private final MapBuildingService mapBuildingService;

    public MapBuildingController(MapBuildingService mapBuildingService) {
        this.mapBuildingService = mapBuildingService;
    }

    /** 落位：只传建筑 + 左上角坐标，**格子由服务端物化**。 */
    @PostMapping("/{mapId}/buildings")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.MapBuildingDetailView> place(
            @PathVariable String mapId,
            @Valid @RequestBody BuildingDtos.PlaceBuildingRequest request) {
        return ApiResponse.ok(mapBuildingService.place(mapId, CurrentUser.id(), request));
    }

    /** 该地图的落位列表：**每个落位带它的物化格子 `cells`**（否则物化层没有读出口）。 */
    @GetMapping("/{mapId}/buildings")
    public ApiResponse<List<BuildingDtos.MapBuildingDetailView>> list(@PathVariable String mapId) {
        return ApiResponse.ok(mapBuildingService.list(mapId, CurrentUser.id()));
    }

    /** 摧毁：整栋 → 格子降级为「废墟」（其余列不动）。 */
    @PostMapping("/{mapId}/buildings/{mapBuildingId}/destroy")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.MapBuildingView> destroy(
            @PathVariable String mapId,
            @PathVariable String mapBuildingId) {
        return ApiResponse.ok(mapBuildingService.destroy(mapId, mapBuildingId, CurrentUser.id()));
    }

    /** 撤下：让位、露出地图底色（格子数据不动）。 */
    @PostMapping("/{mapId}/buildings/{mapBuildingId}/remove")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.MapBuildingView> remove(
            @PathVariable String mapId,
            @PathVariable String mapBuildingId) {
        return ApiResponse.ok(mapBuildingService.remove(mapId, mapBuildingId, CurrentUser.id()));
    }

    /**
     * 逐格变废墟：这一格 `cellType = RUINS`，其余属性不动。
     *
     * **不改落位状态**——要整栋变废墟走 `/destroy`。
     */
    @PostMapping("/{mapId}/buildings/{mapBuildingId}/cells/{rowNo}/{colNo}/ruin")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.MapBuildingDetailView> ruinCell(
            @PathVariable String mapId,
            @PathVariable String mapBuildingId,
            @PathVariable int rowNo,
            @PathVariable int colNo) {
        return ApiResponse.ok(mapBuildingService.ruinCell(
                mapId, mapBuildingId, rowNo, colNo, CurrentUser.id()));
    }

    /**
     * 逐格恢复原状：从建筑模板的同局部坐标抄回那一格（§12.3）。
     *
     * 「已摧毁」的落位在**全格**都恢复成非 RUINS 之后，会回到「完好」。
     */
    @PostMapping("/{mapId}/buildings/{mapBuildingId}/cells/{rowNo}/{colNo}/restore")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<BuildingDtos.MapBuildingDetailView> restoreCell(
            @PathVariable String mapId,
            @PathVariable String mapBuildingId,
            @PathVariable int rowNo,
            @PathVariable int colNo) {
        return ApiResponse.ok(mapBuildingService.restoreCell(
                mapId, mapBuildingId, rowNo, colNo, CurrentUser.id()));
    }
}
