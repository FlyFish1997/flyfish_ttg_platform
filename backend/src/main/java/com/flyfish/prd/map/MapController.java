package com.flyfish.prd.map;

import com.flyfish.prd.campaignbuff.CampaignBuffDtos;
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
 * 权限分两层，别写混：
 * - **读写接口都要求 {@code Roles.SHOP_OR_ADMIN}**：写是应用层校验第 1、16 条；
 *   读是 2026-10-11 用户要求「**玩家不能有这些权限**」后收紧的（原来只要求登录）；
 * - **在"是店家"之上还有归属**：不是归属方一律 **404（40407）**。
 *   地图本期不对外开放，所以这里没有"已发布就对所有人可见"那种分支（Q-58 定了再说）。
 *
 * ⚠️ 玩家调这些接口是 **40300**（连"图存不存在"都不告诉他）——与"店家调别人的图是 40407"
 * 分得开：40300 说的是"你这个角色不许碰地图"，40407 说的是"这张图不是你的"。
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

    /** 我名下章节的地图列表（**不含格子**）。玩家 → 40300。 */
    @GetMapping("/mine")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<MapDtos.MapView>> mine() {
        return ApiResponse.ok(mapService.listMine(CurrentUser.id()).stream()
                .map(MapDtos.MapView::of)
                .toList());
    }

    /** 地图元信息（**不含格子**）。玩家 → 40300；店家不是我的 → 40407。 */
    @GetMapping("/{mapId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<MapDtos.MapView> get(@PathVariable String mapId) {
        return ApiResponse.ok(MapDtos.MapView.of(mapService.requireOwnedBy(mapId, CurrentUser.id())));
    }

    /** 全部格子，按行列升序。玩家 → 40300。 */
    @GetMapping("/{mapId}/cells")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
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

    // ---------- 删除地图（批次 158，用户口径：物理删除 + 自动清理级联）----------

    /**
     * 删除地图（**物理删除**地图行，并级联清理这张图自己的数据）。
     *
     * <p>路径用 `POST /{mapId}/delete` 而不是 `DELETE`：与既有「删除是动作端点」的惯例一致
     * （例如 `POST /api/buildings/{buildingId}/delete`）。
     *
     * <p>权限沿既有地图写口 `SHOP_OR_ADMIN`：玩家 → **40300**（连"图存不存在"都不告诉他）；
     * 不是这张图的归属方 / 图不存在 → **40407**。级联清单见 `MapService#deleteMap`
     * （位置行**离场不删行**；落位 + 物化格、格增减益挂靠、格子、战役探索记忆物理删除；
     * 战役快照副本不动）。删除**总是成功**，重复删除退化成 40407（不新增错误码）。
     * 删除后同一章节可以重新建图（`uq_t_map_chapter` 不再撞 40904）。
     */
    @PostMapping("/{mapId}/delete")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<Void> delete(@PathVariable String mapId) {
        mapService.deleteMap(mapId, CurrentUser.id());
        return ApiResponse.ok();
    }

    // ---------- 地图格增减益挂靠（契约 §70.6，接口 245 → 248）----------
    // 三个端点都挂 SHOP_OR_ADMIN（玩家调 → 40300），**地图归属走 requireOwnedBy**（不是我的图 → 40407）。
    // 增减益定义的校验与组闸在地图服务里调用 buff 包，不在控制器里做任何判定。

    /** 该图全部格挂靠，按 `row_no, col_no, created_at` 升序（契约 §70.6 第 1 行）。 */
    @GetMapping("/{mapId}/cell-buffs")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<CampaignBuffDtos.MapCellBuffView>> cellBuffs(@PathVariable String mapId) {
        return ApiResponse.ok(mapService.listCellBuffs(mapId, CurrentUser.id()));
    }

    /**
     * upsert 挂靠（契约 §70.6 第 2 行）：`{durationRounds?}`，存在则只改持续回合。
     *
     * 请求体**可缺省**（`required = false`）：只挂一条默认持续回合的增减益时，
     * 前端不必为了一个空 body 多写一行——缺省就取定义上的默认值。
     */
    @PutMapping("/{mapId}/cells/{mapCellId}/buffs/{buffId}")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<CampaignBuffDtos.MapCellBuffView> attachCellBuff(
            @PathVariable String mapId,
            @PathVariable String mapCellId,
            @PathVariable String buffId,
            @RequestBody(required = false) CampaignBuffDtos.AttachCellBuffRequest request) {
        return ApiResponse.ok(mapService.attachCellBuff(mapId, mapCellId, buffId, CurrentUser.id(), request));
    }

    /**
     * （批次 74 / D94）图上角色标记：`status = ON_MAP` 的位置行 + 角色名，
     * 地图编辑页画 ◆ 用。权限照地图读口（玩家 40300、别人的图 40407）；
     * 「放 / 移 / 离场」不在这里——那仍是既有位置端点（判定只有一份实现）。
     */
    @GetMapping("/{mapId}/characters")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<List<MapDtos.MapCharacterView>> characters(@PathVariable String mapId) {
        return ApiResponse.ok(mapService.charactersOn(mapId, CurrentUser.id()));
    }

    /** 取消挂靠（契约 §70.6 第 3 行）：物理删除模板行，**对不存在的挂靠幂等成功**。 */
    @PostMapping("/{mapId}/cells/{mapCellId}/buffs/{buffId}/remove")
    @PreAuthorize(Roles.SHOP_OR_ADMIN)
    public ApiResponse<Void> removeCellBuff(@PathVariable String mapId,
                                            @PathVariable String mapCellId,
                                            @PathVariable String buffId) {
        mapService.removeCellBuff(mapId, mapCellId, buffId, CurrentUser.id());
        return ApiResponse.ok();
    }
}
