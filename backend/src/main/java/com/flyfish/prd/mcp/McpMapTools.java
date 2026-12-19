package com.flyfish.prd.mcp;

import com.flyfish.prd.building.BuildingDtos;
import com.flyfish.prd.building.MapBuildingService;
import com.flyfish.prd.campaign.FixedBuildingService;
import com.flyfish.prd.campaignbuff.CampaignBuffDtos;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.CellTypeStaminaService;
import com.flyfish.prd.map.MapDtos;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.position.PositionService;
import com.flyfish.prd.security.CurrentUser;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

/**
 * MCP 适配层：**地图域**工具（地图属性 / 格子 / 格增减益 / 建筑落位 / 角色站位 / 格类型体力）。
 *
 * <p>与 {@link McpTools} / {@link McpCreateTools} 同一条纪律：这一层做得很薄，
 * 每个工具只把入参映射成既有 DTO 后直接调用既有 Service——权限、归属、可见性、
 * 状态机与全部校验都不在这里重写。每个工具第一行都过 {@link #assertShopRole()}，
 * 身份一律取 {@link CurrentUser#id()}，异常一律往外抛（没有 try/catch）。
 *
 * <p>返回均为既有 View（或简单动作回执）序列化后的 JSON 字符串，与 REST 的 data 同形。
 */
@Component
public class McpMapTools {

    private static final String OK_JSON = "{\"ok\":true}";

    private final MapService mapService;
    private final MapBuildingService mapBuildingService;
    private final PositionService positionService;
    private final FixedBuildingService fixedBuildingService;
    private final CellTypeStaminaService cellTypeStaminaService;
    private final ObjectMapper objectMapper;

    public McpMapTools(MapService mapService,
                       MapBuildingService mapBuildingService,
                       PositionService positionService,
                       FixedBuildingService fixedBuildingService,
                       CellTypeStaminaService cellTypeStaminaService,
                       ObjectMapper objectMapper) {
        this.mapService = mapService;
        this.mapBuildingService = mapBuildingService;
        this.positionService = positionService;
        this.fixedBuildingService = fixedBuildingService;
        this.cellTypeStaminaService = cellTypeStaminaService;
        this.objectMapper = objectMapper;
    }

    // ---------- 地图属性 ----------

    @McpTool(name = "get_map",
            description = "读取一张**自己名下**地图的元信息（不含格子）：mapId / chapterId / 名称 / 尺寸 / 类型 / 状态。"
                    + "不是自己的图或图不存在 → 40407。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String getMap(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId) {
        assertShopRole();
        return toJson(MapDtos.MapView.of(mapService.requireOwnedBy(mapId, CurrentUser.id())));
    }

    @McpTool(name = "update_map",
            description = "修改地图的名称 / 类型 / 效果说明。**尺寸不可改**（行列数没有对应入参）；"
                    + "可选项不传（null）= 这一项不改，显式空白串由服务端拒绝。返回更新后的地图视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String updateMap(McpMapInputs.UpdateMapInput input) {
        assertShopRole();
        return toJson(MapDtos.MapView.of(mapService.update(
                input.mapId(), CurrentUser.id(), input.mapName(), input.mapType(), input.effectDesc())));
    }

    @McpTool(name = "delete_map",
            description = "**物理删除**自己名下的地图，并级联清理该图的落位与物化格、格增减益挂靠、格子、"
                    + "战役探索记忆；位置行只置为离场不删行。删除后同一章节可以重新建图。"
                    + "重复删除 → 40407。返回 {ok:true, deleted:true, mapId}。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String deleteMap(
            @McpToolParam(description = "要删除的地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId) {
        assertShopRole();
        mapService.deleteMap(mapId, CurrentUser.id());
        return toJson(Map.of("ok", true, "deleted", true, "mapId", mapId));
    }

    // ---------- 地图格子 ----------

    @McpTool(name = "list_map_cells",
            description = "列出自己名下地图的全部格子，按行列升序（含 mapCellId / 坐标 / 类型 / 通行性 / 消耗 / 状态）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMapCells(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId) {
        assertShopRole();
        List<MapDtos.MapCellView> views = mapService.cellsOf(mapId, CurrentUser.id()).stream()
                .map(MapDtos.MapCellView::of)
                .toList();
        return toJson(views);
    }

    @McpTool(name = "upsert_map_cells",
            description = "批量 upsert 地图格子：存在则更新、不存在则建。每格除行列号外都可选，"
                    + "未给出的字段对既有格保持不变（新建格由服务端补默认值）。"
                    + "被生效建筑落位占用的格子不能普通写入（整批 40908）；整批全或无。"
                    + "返回 {updated: N}（N = 本次处理的格数）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String upsertMapCells(McpMapInputs.UpsertMapCellsInput input) {
        assertShopRole();
        List<MapDtos.CellUpsert> cells = input.cells() == null ? null : input.cells().stream()
                .map(cell -> new MapDtos.CellUpsert(
                        cell.rowNo(), cell.colNo(), cell.cellType(),
                        cell.passable(), cell.moveCost(), cell.effectDesc()))
                .toList();
        return toJson(new MapDtos.UpsertCellsResponse(
                mapService.upsertCells(input.mapId(), CurrentUser.id(), cells)));
    }

    @McpTool(name = "list_map_characters",
            description = "列出地图上的角色标记（status = ON_MAP 的位置行 + 角色名，地图编辑页画 ◆ 用）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMapCharacters(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId) {
        assertShopRole();
        return toJson(mapService.charactersOn(mapId, CurrentUser.id()));
    }

    // ---------- 地图格增减益挂靠 ----------

    @McpTool(name = "list_map_cell_buffs",
            description = "列出该图全部格增减益挂靠，按 rowNo、colNo、createdAt 升序。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMapCellBuffs(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId) {
        assertShopRole();
        return toJson(mapService.listCellBuffs(mapId, CurrentUser.id()));
    }

    @McpTool(name = "attach_map_cell_buff",
            description = "给地图格挂靠一个增减益（upsert）：同格同 buff 已存在则只改持续回合，不存在则新建。"
                    + "durationRounds 不传 = 取增减益定义上的默认持续回合；给出则须 1~99。"
                    + "增减益必须启用且与地图归属方同组（否则 40000 / 40311）。返回挂靠视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String attachMapCellBuff(McpMapInputs.AttachMapCellBuffInput input) {
        assertShopRole();
        CampaignBuffDtos.AttachCellBuffRequest request =
                new CampaignBuffDtos.AttachCellBuffRequest(input.durationRounds());
        CampaignBuffDtos.MapCellBuffView view = mapService.attachCellBuff(
                input.mapId(), input.mapCellId(), input.buffId(), CurrentUser.id(), request);
        return toJson(view);
    }

    @McpTool(name = "remove_map_cell_buff",
            description = "取消地图格与增减益的挂靠（物理删除模板行）；对不存在的挂靠幂等成功。返回 {ok:true}。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String removeMapCellBuff(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId,
            @McpToolParam(description = "地图格ID（必填，必须属于该地图）", required = true)
            String mapCellId,
            @McpToolParam(description = "增减益定义ID（必填）", required = true)
            String buffId) {
        assertShopRole();
        mapService.removeCellBuff(mapId, mapCellId, buffId, CurrentUser.id());
        return OK_JSON;
    }

    // ---------- 建筑落位 ----------

    @McpTool(name = "list_map_buildings",
            description = "列出该地图的全部建筑落位，每个落位带物化格子的 cells。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listMapBuildings(
            @McpToolParam(description = "地图ID（必填，必须是当前身份名下的地图）", required = true)
            String mapId) {
        assertShopRole();
        return toJson(mapBuildingService.list(mapId, CurrentUser.id()));
    }

    @McpTool(name = "place_map_building",
            description = "把一栋建筑落位到地图上：只传建筑ID + 左上角原点坐标，格子由服务端按模板物化。"
                    + "越界 / 重叠 / 无权使用该建筑由服务端判定（40004 / 40905 / 40302 / 40408）。"
                    + "返回落位详情（含物化格子）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String placeMapBuilding(McpMapInputs.PlaceMapBuildingInput input) {
        assertShopRole();
        BuildingDtos.PlaceBuildingRequest request = new BuildingDtos.PlaceBuildingRequest(
                input.buildingId(), input.originRow(), input.originCol());
        return toJson(mapBuildingService.place(input.mapId(), CurrentUser.id(), request));
    }

    @McpTool(name = "remove_map_building",
            description = "撤下建筑落位：完好或已摧毁都 → REMOVED（让位、露出地图底色，格子数据不动）；"
                    + "重复撤下 → 40902。返回落位视图。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String removeMapBuilding(
            @McpToolParam(description = "地图ID（必填）", required = true) String mapId,
            @McpToolParam(description = "建筑落位ID（必填，必须属于该地图）", required = true)
            String mapBuildingId) {
        assertShopRole();
        return toJson(mapBuildingService.remove(mapId, mapBuildingId, CurrentUser.id()));
    }

    @McpTool(name = "destroy_map_building",
            description = "摧毁整栋建筑落位：INTACT → DESTROYED，并把该落位所有格子改写为废墟；"
                    + "建筑须标记为可摧毁（否则 40906），重复摧毁 → 40902。返回落位视图。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String destroyMapBuilding(
            @McpToolParam(description = "地图ID（必填）", required = true) String mapId,
            @McpToolParam(description = "建筑落位ID（必填，必须属于该地图）", required = true)
            String mapBuildingId) {
        assertShopRole();
        return toJson(mapBuildingService.destroy(mapId, mapBuildingId, CurrentUser.id()));
    }

    @McpTool(name = "ruin_map_building_cell",
            description = "把建筑落位的某一格变成废墟（cellType = RUINS），passable 可选 0/1、缺省 0（不可通行）；"
                    + "不改落位状态。返回落位详情（含物化格子）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String ruinMapBuildingCell(McpMapInputs.RuinMapBuildingCellInput input) {
        assertShopRole();
        return toJson(mapBuildingService.ruinCell(
                input.mapId(), input.mapBuildingId(), input.rowNo(), input.colNo(),
                input.passable(), CurrentUser.id()));
    }

    @McpTool(name = "restore_map_building_cell",
            description = "把建筑落位的某一格按建筑模板的同局部坐标恢复原状；已摧毁的落位在全格都非废墟后自动回完好。"
                    + "返回落位详情（含物化格子）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String restoreMapBuildingCell(McpMapInputs.RestoreMapBuildingCellInput input) {
        assertShopRole();
        return toJson(mapBuildingService.restoreCell(
                input.mapId(), input.mapBuildingId(), input.rowNo(), input.colNo(), CurrentUser.id()));
    }

    @McpTool(name = "restore_map_building",
            description = "整栋复原建筑落位：DESTROYED → INTACT，把全部物化格按模板抄回并写 1 行操作日志；"
                    + "只允许已摧毁的落位（否则 40902）。返回落位详情（含物化格子）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = false, openWorldHint = false))
    public String restoreMapBuilding(
            @McpToolParam(description = "地图ID（必填）", required = true) String mapId,
            @McpToolParam(description = "建筑落位ID（必填，必须属于该地图）", required = true)
            String mapBuildingId) {
        assertShopRole();
        return toJson(mapBuildingService.restoreAll(mapId, mapBuildingId, CurrentUser.id()));
    }

    // ---------- 固定物建筑 / 角色站位 ----------

    @McpTool(name = "place_fixed_building",
            description = "在地图编辑中放置固定物建筑（POST /api/maps/{mapId}/fixed-building-place）："
                    + "每次调用从模板新建一个实例并落位，同一模板可反复放置。"
                    + "characterId 必须是自己的 FIXED_BUILDING 类角色卡模板。返回位置视图（PositionView）。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String placeFixedBuilding(McpMapInputs.PlaceFixedBuildingInput input) {
        assertShopRole();
        return toJson(fixedBuildingService.placeOnMapAsInstance(
                input.mapId(), CurrentUser.id(), input.characterId(), input.rowNo(), input.colNo()));
    }

    @McpTool(name = "place_character_on_map",
            description = "把角色放置到地图上 / 移动到另一格（走既有位置规则：归属、地图归属、越界、通行、同格占用等）。"
                    + "返回位置视图（PositionView）。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String placeCharacterOnMap(McpMapInputs.PlaceCharacterOnMapInput input) {
        assertShopRole();
        return toJson(positionService.place(
                input.characterId(), CurrentUser.id(), input.mapId(), input.rowNo(), input.colNo()));
    }

    @McpTool(name = "leave_map",
            description = "让角色离场（位置行 status → OFF_MAP，行保留）。mapId 不传 = 该角色在所有地图离场；"
                    + "传了只处理那一张图。已离场的行再次离场仍成功（幂等）；根本没有位置行 → 40410。"
                    + "返回被置为离场的位置视图数组。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String leaveMap(
            @McpToolParam(description = "角色ID（必填，必须是当前身份名下的角色卡）", required = true)
            String characterId,
            @McpToolParam(description = "地图ID（可选）；不传 = 该角色在所有地图上离场", required = false)
            String mapId) {
        assertShopRole();
        return toJson(positionService.leave(characterId, CurrentUser.id(), mapId));
    }

    // ---------- 只读辅助：格类型体力 ----------

    @McpTool(name = "list_cell_type_stamina",
            description = "列出字典 MAP_CELL_TYPE 的全部格类型（含停用）及其默认体力消耗："
                    + "cellType / cellTypeLabel / status / staminaCost，顺序按字典 sortNo。"
                    + "地图编辑页用来按格类型显示/带入默认体力。仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listCellTypeStamina() {
        assertShopRole();
        return toJson(cellTypeStaminaService.list());
    }

    // ---------- 内部 ----------

    /** 与 {@link McpTools#assertShopRole()} 同一句判据、同一段文案。 */
    private void assertShopRole() {
        if (!CurrentUser.isShop()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：MCP 工具与 REST 同源，"
                            + "只对店家/管理员开放");
        }
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }
}
