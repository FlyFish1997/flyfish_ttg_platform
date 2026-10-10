package com.flyfish.prd.map;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import jakarta.validation.Valid;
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
 * 地图接口（§6.1 的 6 个端点）。
 *
 * 权限分成两层，别写混：
 * - **写接口一律 {@code Roles.SHOP_OR_ADMIN}**（建图 / 改地图 / 批量写格子）——
 *   玩家账号调写接口是 **40300**，在进服务层之前就被挡下（应用层校验第 1、16 条）；
 * - **读接口只要求登录**，能不能看到由**归属**决定：不是归属方一律 **404（40407）**。
 *   地图本期不对外开放，所以这里没有"已发布就对所有人可见"那种分支（Q-58 定了再说）。
 *
 * PUT `/cells` 是**批量 upsert**，刻意不做逐格 PATCH：一张图几百上千格，
 * 逐格请求会把 HTTP 往返变成主要成本。
 */
@RestController
@RequestMapping("/api/maps")
public class MapController {

    private final MapService mapService;

    public MapController(MapService mapService) {
        this.mapService = mapService;
    }

    /** 建图：`chapterId + 名称 + n×m + 类型` → 一次性生成全部格子。 */
    @PostMapping
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<MapDtos.MapView> create(@Valid @RequestBody MapDtos.CreateMapRequest request) {
        return ApiResponse.ok(MapDtos.MapView.of(mapService.create(
                CurrentUser.id(), request.chapterId(), request.mapName(),
                request.rowCount(), request.colCount(), request.mapType(), request.effectDesc())));
    }

    /** 我名下章节的地图列表（**不含格子**）。 */
    @GetMapping("/mine")
    public ApiResponse<List<MapDtos.MapView>> mine() {
        return ApiResponse.ok(mapService.listMine(CurrentUser.id()).stream()
                .map(MapDtos.MapView::of)
                .toList());
    }

    /** 地图元信息（**不含格子**）。不是我的 → 40407。 */
    @GetMapping("/{mapId}")
    public ApiResponse<MapDtos.MapView> get(@PathVariable String mapId) {
        return ApiResponse.ok(MapDtos.MapView.of(mapService.requireOwnedBy(mapId, CurrentUser.id())));
    }

    /** 全部格子，按行列升序。 */
    @GetMapping("/{mapId}/cells")
    public ApiResponse<List<MapDtos.MapCellView>> cells(@PathVariable String mapId) {
        return ApiResponse.ok(mapService.cellsOf(mapId, CurrentUser.id()).stream()
                .map(MapDtos.MapCellView::of)
                .toList());
    }

    /** 改地图属性：名称 / 类型 / 效果说明（**尺寸不可改**）。 */
    @PutMapping("/{mapId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<MapDtos.MapView> update(@PathVariable String mapId,
                                               @Valid @RequestBody MapDtos.UpdateMapRequest request) {
        return ApiResponse.ok(MapDtos.MapView.of(mapService.update(
                mapId, CurrentUser.id(), request.mapName(), request.mapType(), request.effectDesc())));
    }

    /** 批量 upsert 格子：存在则更新、不存在则建；返回 `{"updated": N}`。 */
    @PutMapping("/{mapId}/cells")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<MapDtos.UpsertCellsResponse> upsertCells(
            @PathVariable String mapId,
            @Valid @RequestBody MapDtos.UpsertCellsRequest request) {
        return ApiResponse.ok(new MapDtos.UpsertCellsResponse(
                mapService.upsertCells(mapId, CurrentUser.id(), request.cells())));
    }
}
