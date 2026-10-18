package com.flyfish.prd.building;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapRepository;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.scenario.ChapterEntity;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 建筑落位（地图侧）：落位、列表、摧毁、撤下、逐格废墟 / 恢复。
 *
 * **权限口径与建筑定义侧是两件事（Q-65）**：这里判的始终是**地图的归属方**——
 * 地图的编辑权 = 章节的归属方（复用 {@link ChapterService#ownerOf}），
 * 与建筑归谁所有无关。所以「我的地图上摆了一栋你的建筑」这种事只能通过
 * **先经授权复制成自己的建筑**再摆来发生（校验第 24 条）。
 *
 * **物化在服务端做**（§7.2）：落位行 INTACT + 逐格 {@code T_MAP_BUILDING_CELL}
 * （绝对坐标 = 原点 + 局部坐标，属性从模板复制）。请求体里根本不收格子。
 *
 * **重叠只看「生效落位」（完好 ∪ 已摧毁，{@link MapBuildingStatuses#isLive}）**（§13.2）：
 * 已摧毁的落位仍占着格子，已撤下的才算让位。
 *
 * **落位视图带上建筑名与说明**（§13.3）：落位归地图方、建筑可被转让，名字只能由这里带出来。
 */
@Service
public class MapBuildingService {

    private final MapRepository mapRepository;
    private final MapBuildingRepository placementRepository;
    private final MapBuildingCellRepository placementCellRepository;
    private final BuildingRepository buildingRepository;
    private final BuildingCellRepository buildingCellRepository;
    private final BuildingService buildingService;
    private final ChapterService chapterService;
    private final OperationLogService operationLogService;

    public MapBuildingService(MapRepository mapRepository,
                              MapBuildingRepository placementRepository,
                              MapBuildingCellRepository placementCellRepository,
                              BuildingRepository buildingRepository,
                              BuildingCellRepository buildingCellRepository,
                              BuildingService buildingService,
                              ChapterService chapterService,
                              OperationLogService operationLogService) {
        this.mapRepository = mapRepository;
        this.placementRepository = placementRepository;
        this.placementCellRepository = placementCellRepository;
        this.buildingRepository = buildingRepository;
        this.buildingCellRepository = buildingCellRepository;
        this.buildingService = buildingService;
        this.chapterService = chapterService;
        this.operationLogService = operationLogService;
    }

    // ---------- 落位 ----------

    /**
     * 落位：校验五条（§7.2）→ 写落位行 + 逐格物化。
     *
     * ```
     * ① 该地图必须对我可见（= 我是归属方）→ 40407
     * ② 建筑必须对我可见                    → 40408；可见但不是我的 → 40302
     * ③ 建筑是启用的                        → 40902
     * ④ 不越界（原点 + 形状尺寸 ≤ 行列数）  → 40004
     * ⑤ 不与同地图上 INTACT 的落位重叠      → 40905
     * ```
     * 判法统一为「**不可见 → 404，可见但无写权 → 403**」（§7.2 的口径冲突裁定）：
     * 地图本期只对归属方可见，所以非归属方拿到的是 40407、不是 403；
     * 建筑对所有者与被授权者可见，所以"拿到了授权却没先复制就直摆"是 40302，
     * 而跟我毫无关系的人拿到的是 40408。
     *
     * 五条全部通过才写第一行——所以「校验失败留下半栋楼」在事务上也不可能。
     */
    @Transactional
    public BuildingDtos.MapBuildingDetailView place(String mapId, String userId,
                                                    BuildingDtos.PlaceBuildingRequest request) {
        MapEntity map = requireOwnedMap(mapId, userId);

        if (request.originRow() == null || request.originCol() == null) {
            // 正常路径走不到（@Valid + @NotNull 挡在前面）；留下这句是为了不产生 500
            throw new BizException(ErrorCode.PARAM_INVALID, "落位原点不能为空");
        }

        BuildingEntity building = buildingRepository.findById(request.buildingId())
                .orElseThrow(() -> new BizException(ErrorCode.BUILDING_NOT_FOUND));
        boolean mine = building.getOwnerId().equals(userId);
        if (!mine && !buildingService.hasEffectiveShare(building, userId)) {
            // 压根看不见这个建筑——403 等于承认它存在
            throw new BizException(ErrorCode.BUILDING_NOT_FOUND,
                    "建筑不存在或对调用方不可见");
        }
        if (!mine) {
            // 看得见（我拿到了复制授权）但不是我名下的：必须先复制成自己的再摆
            throw new BizException(ErrorCode.NOT_OWNER,
                    "只能在地图上摆放自己名下的建筑；别人的建筑要先经授权复制成自己的");
        }
        if (!BuildingStatuses.ENABLED.equals(building.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "建筑当前状态是 " + building.getStatus() + "，停用的建筑不能落位");
        }

        List<BuildingCellEntity> shape = buildingCellRepository
                .findByBuildingIdOrderByRowNoAscColNoAsc(building.getBuildingId());
        if (shape.isEmpty()) {
            // 正常路径走不到：建建筑时就要求形状非空。留下这句是为了不产生"零格落位"这种脏数据
            throw new BizException(ErrorCode.PARAM_INVALID, "建筑没有形状格子，无法落位");
        }

        int originRow = request.originRow();
        int originCol = request.originCol();
        int shapeRows = shape.stream().mapToInt(BuildingCellEntity::getRowNo).max().orElse(0) + 1;
        int shapeCols = shape.stream().mapToInt(BuildingCellEntity::getColNo).max().orElse(0) + 1;
        // 形状尺寸按**包围盒**算：局部坐标是相对左上角的，0..(size-1) 里没被占的格子不占地图位置
        if (originRow < 0 || originCol < 0
                || originRow + shapeRows > map.getRowCount()
                || originCol + shapeCols > map.getColCount()) {
            throw new BizException(ErrorCode.PLACEMENT_OUT_OF_BOUNDS,
                    "建筑落位超出地图范围：地图 " + map.getRowCount() + "×" + map.getColCount()
                            + "，落位原点 " + originRow + "," + originCol
                            + "，形状 " + shapeRows + "×" + shapeCols);
        }

        Set<String> absoluteCoords = new HashSet<>();
        for (BuildingCellEntity cell : shape) {
            absoluteCoords.add((originRow + cell.getRowNo()) + ":" + (originCol + cell.getColNo()));
        }
        assertNoOverlap(mapId, absoluteCoords);

        LocalDateTime now = LocalDateTime.now();
        MapBuildingEntity placement = new MapBuildingEntity();
        placement.setMapBuildingId(UserService.newId());
        placement.setMapId(mapId);
        placement.setBuildingId(building.getBuildingId());
        placement.setOriginRow(originRow);
        placement.setOriginCol(originCol);
        placement.setStatus(MapBuildingStatuses.INTACT);
        placement.setCreatedAt(now);
        placement.setUpdatedAt(now);
        placementRepository.save(placement);

        List<MapBuildingCellEntity> materialized = new ArrayList<>();
        for (BuildingCellEntity cell : shape) {
            materialized.add(MapBuildingCellEntity.materialize(cell, placement.getMapBuildingId(),
                    originRow + cell.getRowNo(), originCol + cell.getColNo()));
        }
        placementCellRepository.saveAll(materialized);

        return BuildingDtos.MapBuildingDetailView.of(placement, building, materialized);
    }

    /**
     * 重叠判定：**与同一张地图上的「生效落位」（完好 ∪ 已摧毁）不得重叠**（§13.2）。
     *
     * 已摧毁的落位**仍然占着格子**——它的物化格还在图上（多半是废墟），在它上面再摆一栋
     * 会叠在一起。只有**已撤下**不算：它已经让位、不再占格子，所以撤下一栋之后同一个位置
     * 可以重新摆（这正是「撤下 = 让位、露出地图底色」在数据上的含义）。
     *
     * 「生效落位」的判据只有 {@link MapBuildingStatuses#isLive} 一份，与删除建筑的 40907 共用。
     */
    private void assertNoOverlap(String mapId, Set<String> absoluteCoords) {
        for (MapBuildingEntity existing : placementRepository.findByMapIdOrderByCreatedAtAsc(mapId)) {
            if (!MapBuildingStatuses.isLive(existing.getStatus())) {
                continue;
            }
            for (MapBuildingCellEntity cell : placementCellRepository
                    .findByMapBuildingIdOrderByRowNoAscColNoAsc(existing.getMapBuildingId())) {
                if (absoluteCoords.contains(cell.getRowNo() + ":" + cell.getColNo())) {
                    throw new BizException(ErrorCode.PLACEMENT_OVERLAPS,
                            "落位与已有的生效落位（" + existing.getStatus() + "）重叠："
                                    + cell.getRowNo() + "," + cell.getColNo());
                }
            }
        }
    }

    // ---------- 读 ----------

    /**
     * 某张地图上的落位列表，**每个落位带着它的物化格子 `cells`**（§7.1），
     * 并带**建筑名与说明**（§13.3——落位归地图方、建筑可被转让，名字只能由后端带出来）。
     *
     * 为什么列表要带格子：{@code T_MAP_BUILDING_CELL} 是**物化层**，摧毁后的 `RUINS`、
     * 出入口 `is_entrance` 都只存在这里。列表不带出来，前端编辑器与验证者就只能直接查库。
     * 一张图上的落位数与格数都很小，一次带出来比让调用方逐个再发请求划算。
     *
     * 列表**不过滤状态**：已摧毁 / 已撤下的照样返回，状态摆在数据里由调用方决定怎么显示
     * （撤下之后「露出地图底色」是读取端按状态合成的，见跨表决策 29）。
     */
    @Transactional(readOnly = true)
    public List<BuildingDtos.MapBuildingDetailView> list(String mapId, String userId) {
        requireOwnedMap(mapId, userId);
        List<MapBuildingEntity> placements = placementRepository.findByMapIdOrderByCreatedAtAsc(mapId);
        // 建筑一次批量取回（不做 N+1）；格子仍按落位逐个取——契约明确"格数都很小"
        Map<String, BuildingEntity> buildings = loadBuildings(placements);
        List<BuildingDtos.MapBuildingDetailView> views = new ArrayList<>();
        for (MapBuildingEntity placement : placements) {
            views.add(BuildingDtos.MapBuildingDetailView.of(placement,
                    requireBuildingFrom(buildings, placement),
                    placementCellRepository.findByMapBuildingIdOrderByRowNoAscColNoAsc(
                            placement.getMapBuildingId())));
        }
        return views;
    }

    /** 这批落位引用的建筑，一次取回；用于落位视图里的 `buildingName` / `buildingDesc`（§13.3）。 */
    private Map<String, BuildingEntity> loadBuildings(List<MapBuildingEntity> placements) {
        Set<String> buildingIds = new HashSet<>();
        for (MapBuildingEntity placement : placements) {
            buildingIds.add(placement.getBuildingId());
        }
        Map<String, BuildingEntity> byId = new HashMap<>();
        for (BuildingEntity building : buildingRepository.findAllById(buildingIds)) {
            byId.put(building.getBuildingId(), building);
        }
        return byId;
    }

    private BuildingEntity requireBuildingFrom(Map<String, BuildingEntity> buildings, MapBuildingEntity placement) {
        BuildingEntity building = buildings.get(placement.getBuildingId());
        if (building == null) {
            // 正常路径走不到：建筑是软删除（DELETED 仍是行），没有物理删行这条路
            throw new BizException(ErrorCode.BUILDING_NOT_FOUND);
        }
        return building;
    }

    /** 取落位引用的建筑（名字 / 说明要用，也保证视图里不会出现空名字）。 */
    private BuildingEntity requireBuildingOf(MapBuildingEntity placement) {
        return buildingRepository.findById(placement.getBuildingId())
                .orElseThrow(() -> new BizException(ErrorCode.BUILDING_NOT_FOUND));
    }

    // ---------- 摧毁 / 撤下 ----------

    /**
     * 摧毁：{@code INTACT → DESTROYED}，并把该落位**所有格子的 `cell_type` 改写为「废墟」**。
     *
     * **其余列（passable / move_cost / effect_desc / is_entrance）一概不动**——
     * 「废墟的通行性与消耗怎么定」是 **Q-62 未定**，这里不猜。
     * 「只有 destructible=1 才能摧毁」按**建筑当前的**那一列判定（否则 40906）。
     */
    @Transactional
    public BuildingDtos.MapBuildingView destroy(String mapId, String mapBuildingId, String userId) {
        requireOwnedMap(mapId, userId);
        MapBuildingEntity placement = requireIntactPlacement(mapId, mapBuildingId);

        BuildingEntity building = requireBuildingOf(placement);
        if (!Integer.valueOf(1).equals(building.getDestructible())) {
            throw new BizException(ErrorCode.BUILDING_NOT_DESTRUCTIBLE,
                    "建筑「" + building.getBuildingName() + "」标记为不可摧毁");
        }

        placement.setStatus(MapBuildingStatuses.DESTROYED);
        placement.setUpdatedAt(LocalDateTime.now());
        for (MapBuildingCellEntity cell : placementCellRepository
                .findByMapBuildingIdOrderByRowNoAscColNoAsc(mapBuildingId)) {
            cell.ruin();
        }
        return BuildingDtos.MapBuildingView.of(placement, building);
    }

    /**
     * 撤下：**完好或已摧毁**都 → {@code REMOVED}，**不动格子数据**（§7.2）。
     *
     * 「撤下 = 把这栋从地图上**让位**」——不论它完好，还是已经成了一片废墟。
     *
     * ⚠️ **2026-10-11 放宽了作用范围**：此前只允许 {@code INTACT}，于是"一栋在地图上被打成
     * 废墟的建筑"**既删不掉**（删除要求没有生效落位，而已摧毁也算生效落位 → 40907）
     * **也撤不掉**（已摧毁 → 40902），只剩"逐格恢复成完好再撤下"这条弯路。
     * 「已撤下」仍拒绝（重复撤下 → 40902）。
     *
     * 格子留着是为了「撤下只是一次让位」——读取时按落位状态决定是否采用（跨表决策 29），
     * 于是地图底色自然露出来；真把格子删掉，就再也说不清这里原本是什么了。
     * 这也正是"已撤下不算占用、不算建筑格"能成立的根据。
     */
    @Transactional
    public BuildingDtos.MapBuildingView remove(String mapId, String mapBuildingId, String userId) {
        requireOwnedMap(mapId, userId);
        MapBuildingEntity placement = requireRemovablePlacement(mapId, mapBuildingId);
        BuildingEntity building = requireBuildingOf(placement);
        placement.setStatus(MapBuildingStatuses.REMOVED);
        placement.setUpdatedAt(LocalDateTime.now());
        return BuildingDtos.MapBuildingView.of(placement, building);
    }

    // ---------- 整栋复原（批次 23 / D33）----------

    /**
     * 整栋复原：{@code DESTROYED → INTACT}，把该落位的**全部物化格**按建筑模板的**同局部坐标**
     * 抄回五项（`cellType / passable / moveCost / effectDesc / isEntrance`），并**在同一事务里**
     * 写 1 行操作日志（§30.3）。
     *
     * 判定顺序（契约 §30.3 写死，全部复用既有错误码）：
     * ```
     * ① 地图不存在 / 不可见          → 40407
     * ② 落位不存在 / 不属于该地图    → 40409
     * ③ 建筑不是 ENABLED（含已删除） → 40902
     * ④ 落位不是 DESTROYED           → 40902（INTACT 与 REMOVED 都不复原）
     * ⑤ 成功：物化格全非 RUINS、状态 INTACT、日志 +1 行
     * ```
     * 与逐格 {@link #restoreCell} 的差别：那条**只动一格**，且「已摧毁的落位全格恢复后自动回完好」；
     * 这条是**一次动作把整栋拉回来**，且日志只在整栋复原写（逐格恢复不写日志）。
     *
     * 日志与复原共用调用方事务（{@link OperationLogService} 不加新事务），
     * 所以**日志写失败 → 整栋复原一起回滚**。
     */
    @Transactional
    public BuildingDtos.MapBuildingDetailView restoreAll(String mapId, String mapBuildingId, String userId) {
        MapEntity map = requireOwnedMap(mapId, userId);                              // ① 40407
        MapBuildingEntity placement = requirePlacementOnMap(mapId, mapBuildingId);   // ② 40409

        BuildingEntity building = requireBuildingOf(placement);
        if (!BuildingStatuses.ENABLED.equals(building.getStatus())) {                // ③ 40902
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "建筑当前状态是 " + building.getStatus() + "，只有启用的建筑能整栋复原");
        }
        if (!MapBuildingStatuses.DESTROYED.equals(placement.getStatus())) {          // ④ 40902
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "落位当前状态是 " + placement.getStatus() + "，只有已摧毁的落位能整栋复原");
        }

        List<MapBuildingCellEntity> cells = placementCellRepository
                .findByMapBuildingIdOrderByRowNoAscColNoAsc(mapBuildingId);
        // 模板一次取回，按局部坐标建索引：N 个格子只查一次模板，不写 N+1。
        Map<String, BuildingCellEntity> templateByLocalCoord = new HashMap<>();
        for (BuildingCellEntity template : buildingCellRepository
                .findByBuildingIdOrderByRowNoAscColNoAsc(building.getBuildingId())) {
            templateByLocalCoord.put(localKey(template.getRowNo(), template.getColNo()), template);
        }
        for (MapBuildingCellEntity cell : cells) {
            int localRow = cell.getRowNo() - placement.getOriginRow();
            int localCol = cell.getColNo() - placement.getOriginCol();
            BuildingCellEntity template = templateByLocalCoord.get(localKey(localRow, localCol));
            if (template == null) {
                // 正常路径走不到：物化格是从模板逐格复制出来的，形状又不可改。
                // 留下这句是为了不产生 500，也不静默把格子改错。
                throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                        "建筑模板里没有局部坐标 " + localRow + "," + localCol + "，无法整栋复原");
            }
            cell.restoreFrom(template);
        }

        placement.setStatus(MapBuildingStatuses.INTACT);
        placement.setUpdatedAt(LocalDateTime.now());

        // 操作日志与复原同一事务；detail 字段名由契约 §30.3 写死。
        Map<String, Object> logDetail = new LinkedHashMap<>();
        logDetail.put("mapId", map.getMapId());
        logDetail.put("mapName", map.getMapName());
        logDetail.put("buildingName", building.getBuildingName());
        operationLogService.record(userId, OperationLogActions.MAP_BUILDING_RESTORE,
                OperationLogActions.TARGET_MAP_BUILDING, mapBuildingId, logDetail);

        return placementDetail(placement);
    }

    /** 局部坐标的 Map 键（`行:列`）——物化格与模板格靠它一一对上。 */
    private static String localKey(Integer rowNo, Integer colNo) {
        return rowNo + ":" + colNo;
    }

    /** 落位必须存在、且属于这张地图——否则 40409（路径参数自洽性）。 */
    private MapBuildingEntity requirePlacementOnMap(String mapId, String mapBuildingId) {
        return placementRepository.findById(mapBuildingId)
                // 路径参数 (mapId, mapBuildingId) 必须自洽：拿别人的地图 id 拼我的落位 id 是矛盾的
                .filter(p -> p.getMapId().equals(mapId))
                .orElseThrow(() -> new BizException(ErrorCode.PLACEMENT_NOT_FOUND));
    }

    /**
     * **摧毁**的前置：必须是 {@code INTACT}。
     *
     * 已摧毁 / 已撤下都不能再摧毁 → 40902（重复摧毁也是一条）。
     */
    private MapBuildingEntity requireIntactPlacement(String mapId, String mapBuildingId) {
        MapBuildingEntity placement = requirePlacementOnMap(mapId, mapBuildingId);
        if (!MapBuildingStatuses.INTACT.equals(placement.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "落位当前状态是 " + placement.getStatus() + "，只有完好的落位能摧毁");
        }
        return placement;
    }

    /**
     * **撤下**的前置：完好或已摧毁都行，**只有"已撤下"拒绝** → 40902。
     *
     * 与 {@link #requireIntactPlacement} 的差别就是 2026-10-11 那次放宽：撤下是"让位"，
     * 废墟也该能从地图上清掉。
     */
    private MapBuildingEntity requireRemovablePlacement(String mapId, String mapBuildingId) {
        MapBuildingEntity placement = requirePlacementOnMap(mapId, mapBuildingId);
        if (MapBuildingStatuses.REMOVED.equals(placement.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "这个落位已经撤下过了，不能重复撤下");
        }
        return placement;
    }

    // ---------- 逐格废墟 / 恢复（§12.3）----------

    /**
     * 把**这一格**变成废墟：`cellType = RUINS`，并按批次 8 的 F1 **落这一格的可通行性**。
     *
     * **不改落位状态**（§12.3 写死的口径）：能改落位状态的只有两个动作——整栋摧毁、撤下。
     * 「已经全格废墟」也不自动变成"已摧毁"：整栋摧毁是一个显式动作，逐格敲不出它来。
     *
     * `passable` 是**可选入参**：`null` = 缺省 = **0（不可通行）**，只收 `0` / `1`，
     * 别的值 → `40000`（§16.4 的最后一行 / §16.5）。判序沿用 §12.5「坐标类先于字段类」：
     * 权限与归属 → 坐标属于这个落位（`40003`）→ `passable` 合法性（`40000`）。
     *
     * ⚠️ 「变废墟」与「能不能走」不是一件事（§16.4）：这里只让这一格不再是建筑格
     * （进出建筑的限制失效），能不能走**仍看 `passable`**——缺省 0 就是"废墟默认不可通行"。
     */
    @Transactional
    public BuildingDtos.MapBuildingDetailView ruinCell(String mapId, String mapBuildingId,
                                                       int rowNo, int colNo, Integer passable, String userId) {
        MapBuildingEntity placement = requireCellOpPlacement(mapId, mapBuildingId, userId);
        MapBuildingCellEntity cell = requirePlacementCell(placement, rowNo, colNo);
        if (passable != null && passable != 0 && passable != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "passable 只接受 0 或 1");
        }
        cell.ruin(passable == null ? 0 : passable);
        return placementDetail(placement);
    }

    /**
     * 恢复这一格的**原状**：从建筑模板 {@code T_BUILDING_CELL} 的**同局部坐标**
     * （绝对坐标 − 落位原点）复制回 `cellType / passable / moveCost / effectDesc / isEntrance`。
     *
     * 「原状」不需要新列：**形状不可改**，所以模板里那一格永远是最初的值（§12.3）。
     *
     * **唯一一处逐格操作会改落位状态的情形**：一个「已摧毁」的落位，当它的**所有**物化格
     * 都被恢复成非 RUINS 之后，状态回到「完好」（§12.3 的例外条款）。非"已摧毁"的落位，
     * 逐格操作一律不动状态。
     */
    @Transactional
    public BuildingDtos.MapBuildingDetailView restoreCell(String mapId, String mapBuildingId,
                                                          int rowNo, int colNo, String userId) {
        MapBuildingEntity placement = requireCellOpPlacement(mapId, mapBuildingId, userId);
        MapBuildingCellEntity cell = requirePlacementCell(placement, rowNo, colNo);

        // 绝对坐标 → 局部坐标，回模板取原状
        BuildingCellEntity template = buildingCellRepository
                .findByBuildingIdAndRowNoAndColNo(placement.getBuildingId(),
                        cell.getRowNo() - placement.getOriginRow(),
                        cell.getColNo() - placement.getOriginCol())
                // 正常路径走不到：落位是从模板逐格物化出来的，形状又不可改。
                // 留下这句是为了不产生 500，也不静默把格子改错。
                .orElseThrow(() -> new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                        "建筑模板里没有这个局部坐标，无法恢复"));
        cell.restoreFrom(template);

        if (MapBuildingStatuses.DESTROYED.equals(placement.getStatus()) && allCellsNonRuins(placement)) {
            placement.setStatus(MapBuildingStatuses.INTACT);
            placement.setUpdatedAt(LocalDateTime.now());
        }
        return placementDetail(placement);
    }

    /**
     * 逐格操作的公共前置：**先地图、后落位**——路径最外层的资源决定 404 给哪个码。
     *
     * ```
     * /api/maps/{mapId}/buildings/{mapBuildingId}/cells/{rowNo}/{colNo}/ruin
     *            ↑ 最外层：地图不可见 / 不存在 → 40407
     *                              ↓ 地图是我的，但这个落位不在其中 → 40409
     * ```
     *
     * 与批次 1 的 destroy / remove 是**同一套判法**（当时已冻结：非归属方拿 40407），
     * 所以四个落位动作在外层不可见时的返回码完全一致（§12.5 把这条写死）。
     */
    private MapBuildingEntity requireCellOpPlacement(String mapId, String mapBuildingId, String userId) {
        requireOwnedMap(mapId, userId);
        return placementRepository.findById(mapBuildingId)
                .filter(p -> p.getMapId().equals(mapId))
                .orElseThrow(() -> new BizException(ErrorCode.PLACEMENT_NOT_FOUND));
    }

    /** 坐标必须属于这个落位（= 是它物化出来的某一格），否则 40003。 */
    private MapBuildingCellEntity requirePlacementCell(MapBuildingEntity placement, int rowNo, int colNo) {
        return placementCellRepository
                .findByMapBuildingIdAndRowNoAndColNo(placement.getMapBuildingId(), rowNo, colNo)
                .orElseThrow(() -> new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                        "坐标 " + rowNo + "," + colNo + " 不属于这个落位"));
    }

    /** 整栋格子是不是都"不再是废墟"了（§12.3 的例外：全恢复了就回到完好）。 */
    private boolean allCellsNonRuins(MapBuildingEntity placement) {
        List<MapBuildingCellEntity> cells = placementCellRepository
                .findByMapBuildingIdOrderByRowNoAscColNoAsc(placement.getMapBuildingId());
        return !cells.isEmpty()
                && cells.stream().noneMatch(cell -> MapCellTypes.RUINS.equals(cell.getCellType()));
    }

    /** 落位详情（落位行 + 建筑名/说明 + 物化格子）——逐格操作的响应，一次拿到状态与整栋。 */
    private BuildingDtos.MapBuildingDetailView placementDetail(MapBuildingEntity placement) {
        return BuildingDtos.MapBuildingDetailView.of(placement, requireBuildingOf(placement),
                placementCellRepository.findByMapBuildingIdOrderByRowNoAscColNoAsc(
                        placement.getMapBuildingId()));
    }

    // ---------- 地图归属（Q-65：编辑权始终归地图归属方）----------

    /**
     * 取地图并断言「调用方是这张图的归属方」；**不是归属方 → 40407**。
     *
     * 地图本期只对归属方可见（§6.2），所以按「不可见 → 404」的统一判法，
     * 非归属方连"这张图存在"都不该知道——这正是 §7.2 口径冲突裁定后的写法
     * （原先的 40302 与 §6.3 的 40407 冲突）。
     *
     * 归属判定复用 {@link ChapterService#ownerOf}：构成剧本时看剧本创建者，独立章节看自己的
     * `creator_id`。**不在这里重写一遍**——地图模块与章节模块已经各有一份，第三份迟早漂移。
     */
    private MapEntity requireOwnedMap(String mapId, String userId) {
        MapEntity map = mapRepository.findById(mapId)
                .orElseThrow(() -> new BizException(ErrorCode.MAP_NOT_FOUND));
        if (!isMapOwner(map, userId)) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND, "地图不存在或不是我的");
        }
        return map;
    }

    /**
     * 「这张图是不是他的」——归属判定**只有这一份实现**，三处入口（落位 / 摧毁撤下 / 逐格操作）
     * 共用；返回码的差别留给各自的调用点（40407 还是 40409）。
     *
     * 复用 {@link ChapterService#ownerOf}：构成剧本时看剧本创建者，独立章节看自己的
     * `creator_id`。**不在这里重写一遍**——地图模块与章节模块已经各有一份，第三份迟早漂移。
     */
    private boolean isMapOwner(MapEntity map, String userId) {
        ChapterEntity chapter = chapterService.requireById(map.getChapterId());
        return chapterService.ownerOf(chapter).equals(userId);
    }
}
