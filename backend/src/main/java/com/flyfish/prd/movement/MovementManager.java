package com.flyfish.prd.movement;

import com.flyfish.prd.building.BuildingEntranceRules;
import com.flyfish.prd.building.MapBuildingStatuses;
import com.flyfish.prd.campaignbuff.CampaignBuffDtos;
import com.flyfish.prd.campaignbuff.CampaignBuffService;
import com.flyfish.prd.campaignbuff.CampaignBuffTypes;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.map.MapDefaults;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * **移动管理器 —— 批次 77 / D97 契约 §1 的唯一实现**。
 *
 * 只做三件事（权限 / 位置写 / 回合仍在 `BattleService`）：
 *
 * 1. {@link #resolveMove}：解析并**校验**本次移动的路径（前端上送的 `pathCells` 优先；未传则 8 邻 Dijkstra
 *    最短路径），给出「途经格序列 + 体力总消耗」；
 * 2. {@link #triggerCellBuffs}：按**本战役**已物化的 `T_CAMPAIGN_BUFF`（`target_type = MAP_CELL`）实例行，
 *    把路径经过的格子上的增减益挂到移动者身上（同次移动同一增减益去重、取最大剩余回合）；
 * 3. DTO 在 {@link MovementDtos}（`PathCell` / `TriggeredBuffView` / `MoveResolution`）。
 *
 * # （批次 121）新增两条规则
 *
 * - **进出建筑必须经过入口**：逐相邻步校验（外→建筑格只允许入口；内→外只允许从入口出楼；
 *   楼→楼两侧都得是入口，否则 40909 / 40910 / 40911）。判据与 `PositionService` 共用同一份
 *   {@link BuildingEntranceRules}（不改变站位端点既有行为）；未传 `pathCells` 的最短路径在
 *   扩展邻居时**跳过非法转移**，回退路径因此也只能从入口进出。
 * - **最短路径的次级排序**：主口径仍是「体力总消耗最小」；同等总消耗时优先**少斜走**
 *   （四正邻格优先于四斜），再按行 / 列确定性排序。
 *
 * # 为什么要有这个类（而不是塞进 `BattleService`）
 *
 * 「移动 → 踩到格子上的增减益」是一条**独立规则**：它按战役隔离、复用增减益实例的施加语义，
 * 又要能同时服务「战斗内 MOVE」与「战役层 MOVE」两个入口。塞进战斗服务会让战斗代码再背一份
 * 「格增减益怎么读、怎么去重、怎么挂」；这里把它收成一份实现，两个 MOVE 入口只调这两个方法。
 *
 * # 依赖方向（无环）
 *
 * 只依赖 `JdbcTemplate` 与 {@link CampaignBuffService}（增减益实例的**唯一读 / 施加实现**）。
 * `BattleService` 依赖本类；反过来本类**不依赖** `BattleService` / `CampaignService`——所以注入不成环。
 * 本类不判权限、不写位置、不扣体力：这些都留在调用方（`BattleService` 的既有事务里）。
 */
@Service
public class MovementManager {

    /** 地图格的「在图中」位置状态（字典 `POSITION_STATUS`），与 `BattleService#positionOf` 同一口径。 */
    private static final String POSITION_ON_MAP = "ON_MAP";

    /**
     * **8 邻方向**（四正 + 四斜）——与 `BattleService#shortestPathCost` 搬过来之前逐字相同的邻居集合
     * （契约 §60.1 / 业务规则 §21.1）：斜走不额外加价、不判切角。
     */
    private static final int[][] NEIGHBOUR_DIRECTIONS = {
            {-1, 0}, {1, 0}, {0, -1}, {0, 1},        // 四正：上下左右
            {-1, -1}, {-1, 1}, {1, -1}, {1, 1}};    // 四斜：左上 / 右上 / 左下 / 右下

    private final JdbcTemplate jdbc;
    private final CampaignBuffService campaignBuffService;
    /**
     * （D162，契约 §132）：已死亡的固定物建筑所占的格对其它角色可通行、且不再算被占。
     * 只调用，不改 fixedbuilding 包（依赖方向 movement → fixedbuilding 单向）。
     */
    private final com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport;

    public MovementManager(JdbcTemplate jdbc, CampaignBuffService campaignBuffService,
                           com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport) {
        this.jdbc = jdbc;
        this.campaignBuffService = campaignBuffService;
        this.fixedBuildingSupport = fixedBuildingSupport;
    }

    // ==================== 一、解析并校验路径 ====================

    /**
     * 解析本次移动（契约 §1 第 1 小条 / §3 判序）。
     *
     * 两种来源：
     *
     * - `requestedPath` 为 `null` / 空 → 后端用**8 邻 Dijkstra** 求最短路径（占位角色不可穿过、
     *   不可通行格不可进；与改造前的 `BattleService#shortestPathCost` **同口径同数值**），
     *   不可达 → `40000`「目标不可达（没有可通行路径）」；
     * - `requestedPath` 非空 → 按下表逐条校验（**顺序即优先级**，改顺序会让错误码先命中后一关），
     *   合法则**以前端路径为准**（允许比最短路径更长的绕行）；`staminaCost` = 路径每格 `moveCost` 之和。
     *
     * | # | 校验 | 失败码 |
     * |---|---|---|
     * | 1 | `path.size() ≤ 行数 × 列数`（防超长） | `40000` |
     * | 2 | 首格与**行动者当前位置** 8 邻相邻 | `40000` |
     * | 3 | 相邻两项 8 邻相邻 | `40000` |
     * | 4 | 最后一格 = 请求的 `toRowNo/toColNo` | `40000` |
     * | 5 | 路径内不得重复同一格（禁止绕圈刷触发） | `40000` |
     * | 6 | 每格在图内且 `passable = 1` | `40000`（消息点名具体格） |
     * | 6.5 | 逐相邻步遵守进出建筑规则（外→建筑格必须入口 / 内→外出楼必须从入口 / 楼→楼两侧入口） | `40909` / `40910` / `40911` |
     * | 7 | 路径中任一格不得被**其他角色**占用 | `40913` |
     * | 8 | 体力：总消耗由调用方对照剩余体力（不足 → `40915`，消息带总消耗） | `40915` |
     *
     * **起点 = 终点**（原地）：`path = []`、`cost = 0`，**忽略 `requestedPath`**（契约 §1 第 1 小条）。
     *
     * 体力（上表 #8）本方法**只算不判**：剩余体力在 `CharacterStaminaStore` 里，扣减由调用方先判后写
     * （既有口径「先判后写、不扣成负数」不变）；判序上它天然排在 #1~#7 之后。
     *
     * @param movingCharacterId 移动者的 `T_CHARACTER.character_id`（占位判定里排除自己）
     * @throws BizException `40000` 路径非法 / 不可达；`40913` 途经格被别的角色占
     */
    public MovementDtos.MoveResolution resolveMove(String mapId, String movingCharacterId,
                                                   int fromRow, int fromCol,
                                                   int toRow, int toCol,
                                                   List<MovementDtos.PathCell> requestedPath) {
        int[] size = requireMapSize(mapId);
        if (fromRow == toRow && fromCol == toCol) {
            return new MovementDtos.MoveResolution(List.of(), 0);
        }

        Map<Long, CellRef> cells = cellsOf(mapId);
        applyMaterializedTerrain(mapId, cells);   // （批次 154）物化格是这一格的物理地形
        annotateBuildingCells(mapId, cells);      // （批次 121）寻路 / 路径校验都要按建筑身份判转移
        long targetKey = coordKey(toRow, toCol);
        if (!cells.containsKey(targetKey)) {
            // 目标格不在网格里：与改造前 shortestPathCost 返回 -1 被翻成 40000 同一口径
            throw new BizException(ErrorCode.PARAM_INVALID, "目标不可达（没有可通行路径）");
        }

        if (requestedPath == null || requestedPath.isEmpty()) {
            return shortestPath(mapId, cells, movingCharacterId, fromRow, fromCol, targetKey);
        }
        return validateRequestedPath(mapId, cells, size, movingCharacterId, fromRow, fromCol,
                toRow, toCol, requestedPath);
    }

    /**
     * 未传路径：8 邻 Dijkstra（占位角色不可穿过、不可通行格不可进）。
     *
     * <p>（批次 121）主口径「最小体力消耗」不变，新增两处：
     * <ol>
     *   <li>次级键「斜走步数少者优先」（同等总消耗时四正邻格优先），再按行 / 列确定性排序；</li>
     *   <li>建筑进出规则：扩展邻居时跳过非法转移，回退路径也只能从入口进出建筑。</li>
     * </ol>
     */
    private MovementDtos.MoveResolution shortestPath(String mapId, Map<Long, CellRef> cells,
                                                     String movingCharacterId,
                                                     int fromRow, int fromCol, long targetKey) {
        long startKey = coordKey(fromRow, fromCol);
        Set<Long> occupied = occupiedOf(mapId, movingCharacterId);
        // （D162，契约 §132）：已死亡的固定物建筑不再占格，它所在的格子对其它角色可通行。
        Set<Long> deadBuildingCells = fixedBuildingSupport.deadBuildingCells(mapId);
        occupied.removeAll(deadBuildingCells);

        Map<Long, SearchBest> best = new HashMap<>();
        // 路径重建：Dijkstra 只在「找到更优（消耗更低，或同消耗但斜走更少）」时记前驱
        Map<Long, Long> previous = new HashMap<>();
        PriorityQueue<PathStep> queue = new PriorityQueue<>(PathStep.ORDER);
        best.put(startKey, new SearchBest(0, 0));
        queue.add(new PathStep(0, 0, fromRow, fromCol));
        while (!queue.isEmpty()) {
            PathStep current = queue.poll();
            long currentKey = coordKey(current.rowNo(), current.colNo());
            SearchBest known = best.get(currentKey);
            if (known == null || current.cost() > known.cost()
                    || (current.cost() == known.cost() && current.diagonalSteps() > known.diagonalSteps())) {
                continue;   // 已找到更优的走法（同等消耗时斜走更少也算更优）
            }
            if (currentKey == targetKey) {
                return new MovementDtos.MoveResolution(
                        reconstructPath(previous, startKey, targetKey), current.cost());
            }
            CellRef fromCell = cells.get(currentKey);
            for (int[] direction : NEIGHBOUR_DIRECTIONS) {
                int nextRow = current.rowNo() + direction[0];
                int nextCol = current.colNo() + direction[1];
                long nextKey = coordKey(nextRow, nextCol);
                CellRef next = cells.get(nextKey);
                // 已死亡的固定物建筑所在格：不受该格 passable 影响，可以直接通过。
                if (next == null
                        || (next.passable() != 1 && !deadBuildingCells.contains(nextKey))
                        || occupied.contains(nextKey)) {
                    continue;
                }
                // （批次 121）建筑进出规则：非法转移不扩展（回退路径也只能从入口进出）
                if (!BuildingEntranceRules.allowed(
                        fromCell == null ? null : fromCell.buildingId(),
                        fromCell != null && fromCell.entrance(),
                        next.buildingId(), next.entrance())) {
                    continue;
                }
                boolean diagonal = direction[0] != 0 && direction[1] != 0;
                int candidateCost = current.cost() + Math.max(0, next.moveCost());
                int candidateDiagonals = current.diagonalSteps() + (diagonal ? 1 : 0);
                SearchBest before = best.get(nextKey);
                if (before == null || candidateCost < before.cost()
                        || (candidateCost == before.cost() && candidateDiagonals < before.diagonalSteps())) {
                    best.put(nextKey, new SearchBest(candidateCost, candidateDiagonals));
                    previous.put(nextKey, currentKey);
                    queue.add(new PathStep(candidateCost, candidateDiagonals, nextRow, nextCol));
                }
            }
        }
        // 不可达：与改造前 shortestPathCost 返回 -1 被翻成 40000 的原文案一致
        throw new BizException(ErrorCode.PARAM_INVALID, "目标不可达（没有可通行路径）");
    }

    /** 从 Dijkstra 的前驱表还原路径：**不含起点、含终点**（契约 §1 第 1 小条）。 */
    private List<MovementDtos.PathCell> reconstructPath(Map<Long, Long> previous,
                                                        long startKey, long targetKey) {
        List<MovementDtos.PathCell> reversed = new ArrayList<>();
        Long cursor = targetKey;
        while (cursor != null && cursor != startKey) {
            reversed.add(new MovementDtos.PathCell((int) (cursor >>> 32), (int) (cursor & 0xffffffffL)));
            cursor = previous.get(cursor);
        }
        java.util.Collections.reverse(reversed);
        return List.copyOf(reversed);
    }

    /**
     * 传了路径：按契约 §3 判序逐条校验，合法则**以它为准**（不重算最短路径）。
     *
     * 每一关都只判不改：调用方（`BattleService`）在同一事务里，任何失败都让位置 / 体力 / 行动记录 /
     * 增减益全部不变。
     */
    private MovementDtos.MoveResolution validateRequestedPath(
            String mapId, Map<Long, CellRef> cells, int[] size, String movingCharacterId,
            int fromRow, int fromCol, int toRow, int toCol,
            List<MovementDtos.PathCell> requestedPath) {
        // #1 防超长：同一张图内一条不重复路径不可能超过格数
        if (requestedPath.size() > size[0] * size[1]) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "移动路径过长：" + requestedPath.size() + " 格，超过本图 " + size[0] + "×" + size[1]
                            + " = " + (size[0] * size[1]) + " 格的上限");
        }
        // 坐标缺失（请求体里 `rowNo` / `colNo` 为 null）属于参数错误：先归一成数组再逐关判
        List<int[]> path = new ArrayList<>(requestedPath.size());
        for (MovementDtos.PathCell cell : requestedPath) {
            if (cell == null || cell.rowNo() == null || cell.colNo() == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "移动路径包含缺少坐标的格子");
            }
            path.add(new int[] {cell.rowNo(), cell.colNo()});
        }
        // #2 首格与行动者当前位置 8 邻相邻
        int[] first = path.get(0);
        if (!adjacent8(fromRow, fromCol, first[0], first[1])) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "移动路径的第一格 (" + first[0] + "," + first[1] + ") 与当前位置 ("
                            + fromRow + "," + fromCol + ") 不相邻");
        }
        // #3 相邻两项 8 邻相邻
        for (int i = 1; i < path.size(); i++) {
            int[] previous = path.get(i - 1);
            int[] current = path.get(i);
            if (!adjacent8(previous[0], previous[1], current[0], current[1])) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "移动路径在第 " + (i + 1) + " 格 (" + current[0] + "," + current[1]
                                + ") 断开了：与上一格 (" + previous[0] + "," + previous[1] + ") 不相邻");
            }
        }
        // #4 最后一格 = 请求的目标格
        int[] last = path.get(path.size() - 1);
        if (last[0] != toRow || last[1] != toCol) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "移动路径的最后一格 (" + last[0] + "," + last[1] + ") 与目标格 ("
                            + toRow + "," + toCol + ") 不一致");
        }
        // #5 路径内不得重复（否则可以绕圈刷格增减益）
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < path.size(); i++) {
            int[] cell = path.get(i);
            if (!seen.add(coordKey(cell[0], cell[1]))) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "移动路径重复经过同一格 (" + cell[0] + "," + cell[1] + ")");
            }
        }
        // #6 每格在图内且可通行；同时累计体力消耗（契约 §3 #8 的「总和」）
        // （D162，契约 §132）：已死亡的固定物建筑所在格不受 passable 限制。
        Set<Long> deadBuildingCells = fixedBuildingSupport.deadBuildingCells(mapId);
        int staminaCost = 0;
        for (int i = 0; i < path.size(); i++) {
            int[] cell = path.get(i);
            CellRef mapCell = cells.get(coordKey(cell[0], cell[1]));
            if (mapCell == null
                    || (mapCell.passable() != 1 && !deadBuildingCells.contains(coordKey(cell[0], cell[1])))) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "移动路径第 " + (i + 1) + " 格 (" + cell[0] + "," + cell[1] + ") 不可通行");
            }
            staminaCost += Math.max(0, mapCell.moveCost());
        }
        // #6.5 （批次 121）建筑进出规则：逐相邻步校验。判据与 PositionService 共用
        //      BuildingEntranceRules（唯一实现），起点取行动者所在格的建筑身份。
        CellRef buildingFrom = cells.get(coordKey(fromRow, fromCol));
        for (int[] cell : path) {
            CellRef buildingTo = cells.get(coordKey(cell[0], cell[1]));   // #6 已保证非 null 且可通行
            BuildingEntranceRules.requireAllowed(
                    buildingFrom == null ? null : buildingFrom.buildingId(),
                    buildingFrom != null && buildingFrom.entrance(),
                    buildingTo.buildingId(), buildingTo.entrance());
            buildingFrom = buildingTo;
        }
        // #7 途经格（含目标）不得被**其他角色**占用
        // （D162，契约 §132）：已死亡的固定物建筑不再占格。
        Set<Long> occupied = occupiedOf(mapId, movingCharacterId);
        occupied.removeAll(deadBuildingCells);
        for (int i = 0; i < path.size(); i++) {
            int[] cell = path.get(i);
            if (occupied.contains(coordKey(cell[0], cell[1]))) {
                throw new BizException(ErrorCode.CELL_OCCUPIED_BY_CHARACTER,
                        "移动路径第 " + (i + 1) + " 格 (" + cell[0] + "," + cell[1] + ") 已经有别的角色了");
            }
        }
        List<MovementDtos.PathCell> pathCells = new ArrayList<>(path.size());
        for (int[] cell : path) {
            pathCells.add(new MovementDtos.PathCell(cell[0], cell[1]));
        }
        // #8 体力本方法只算不判：调用方用 CharacterStaminaStore 先判后写（40915 消息带这个总消耗）
        return new MovementDtos.MoveResolution(List.copyOf(pathCells), staminaCost);
    }

    // ==================== 二、按途经格触发增减益 ====================

    /**
     * 把**本条路径经过的格子**上的战役增减益挂到角色身上（契约 §1 第 2 小条）。
     *
     * 口径逐条：
     *
     * - 只读**本战役**（`campaign_id`）`target_type = MAP_CELL` 的**已物化实例行**
     *   （{@link CampaignBuffService#list} 是 §70.7 的唯一读实现）；其它战役 / 不在本图的实例行不参与；
     * - 按本图 `T_MAP_CELL` 把「路径坐标 → `map_cell_id`」对上；不在图上的格子跳过（脏行不 500）；
     * - **去重**：同一 `buffId` 在路径多格出现只触发一次，剩余回合取**最大值**，顺序按**首次出现**；
     * - 挂到角色调用 {@link CampaignBuffService#applyFromMove}：复用 `apply` 的即时结算 + §28 R4 upsert；
     *   定义已被停用**不失败**（已物化的实例照常触发）；定义行缺失的脏数据**跳过该条**（applyFromMove 返回 null）；
     * - **格实例不删除**（可反复触发，契约 §5.2 末条 / §7 不做项）。
     *
     * @return 本次触发的增减益（没有则**空数组**，不是 null）；顺序 = 首次出现顺序
     */
    public List<MovementDtos.TriggeredBuffView> triggerCellBuffs(String campaignId,
                                                                 String campaignCharacterId,
                                                                 String mapId,
                                                                 List<MovementDtos.PathCell> path) {
        if (campaignId == null || campaignCharacterId == null || mapId == null
                || path == null || path.isEmpty()) {
            return List.of();
        }
        // 路径坐标 → map_cell_id（本图的格子才可能对上）
        Map<Long, String> cellIds = new HashMap<>();
        jdbc.query("select map_cell_id, row_no, col_no from public.t_map_cell where map_id = ?",
                rs -> {
                    cellIds.put(coordKey(rs.getInt("row_no"), rs.getInt("col_no")),
                            rs.getString("map_cell_id"));
                },
                mapId);
        if (cellIds.isEmpty()) {
            return List.of();
        }
        // 本战役已物化的格增减益，按目标格分组（同一格可挂多条不同定义）
        Map<String, List<CampaignBuffDtos.CampaignBuffView>> instancesByCell = new HashMap<>();
        for (CampaignBuffDtos.CampaignBuffView instance
                : campaignBuffService.list(campaignId, CampaignBuffTypes.MAP_CELL)) {
            if (instance.targetId() != null) {
                instancesByCell.computeIfAbsent(instance.targetId(), key -> new ArrayList<>()).add(instance);
            }
        }
        if (instancesByCell.isEmpty()) {
            return List.of();
        }

        // 同次移动按 buffId 去重：LinkedHashMap 保「首次出现顺序」，值取路径上的最大剩余回合
        Map<String, Integer> maxRoundsByBuff = new LinkedHashMap<>();
        for (MovementDtos.PathCell cell : path) {
            if (cell == null || cell.rowNo() == null || cell.colNo() == null) {
                continue;   // 非 MOVE 来源 / 脏路径：跳过该格（路径已由 resolveMove 校验过）
            }
            String mapCellId = cellIds.get(coordKey(cell.rowNo(), cell.colNo()));
            if (mapCellId == null) {
                continue;   // 不在本图（或本图没有这一格）：不参与触发
            }
            for (CampaignBuffDtos.CampaignBuffView instance
                    : instancesByCell.getOrDefault(mapCellId, List.of())) {
                if (instance.buffId() == null) {
                    continue;
                }
                int rounds = instance.remainingRounds() == null ? 0 : instance.remainingRounds();
                maxRoundsByBuff.merge(instance.buffId(), rounds, Math::max);
            }
        }
        if (maxRoundsByBuff.isEmpty()) {
            return List.of();
        }

        List<MovementDtos.TriggeredBuffView> triggered = new ArrayList<>(maxRoundsByBuff.size());
        for (Map.Entry<String, Integer> entry : maxRoundsByBuff.entrySet()) {
            CampaignBuffDtos.CampaignBuffView applied =
                    campaignBuffService.applyFromMove(campaignId, campaignCharacterId,
                            entry.getKey(), entry.getValue());
            if (applied == null) {
                continue;   // 定义行缺失（脏数据）：跳过该条，不 500（契约 §1 第 2 小条）
            }
            triggered.add(new MovementDtos.TriggeredBuffView(
                    entry.getKey(), applied.buffName(), applied.buffCategory(), entry.getValue()));
        }
        return List.copyOf(triggered);
    }

    // ==================== 三、地图读取（本图一次查清，不逐格 SQL） ====================

    /**
     * 本图全部格子：坐标键 → `CellRef`（`passable` / `move_cost` / `map_cell_id` / 建筑身份）。
     *
     * 一次查回再内存寻路：Dijkstra 每步查库会把一张图变成上百次往返（与旧实现同一手法）。
     * `move_cost` 为空按 {@link MapDefaults#MOVE_COST} 读（历史行，与旧实现一致）。
     *
     * <p>（批次 121）再补一次建筑查询：**只算完好落位（INTACT）的非废墟物化格**——
     * 口径与 {@code PositionService#buildingRefAt}、{@code BattleService} 换章判定一致
     * （已摧毁 / 已撤下 / 废墟格都不算建筑格）。
     */
    private Map<Long, CellRef> cellsOf(String mapId) {
        Map<Long, CellRef> cells = new HashMap<>();
        jdbc.query("select map_cell_id, row_no, col_no, passable, move_cost from public.t_map_cell"
                        + " where map_id = ?",
                rs -> {
                    int rowNo = rs.getInt("row_no");
                    int colNo = rs.getInt("col_no");
                    cells.put(coordKey(rowNo, colNo), new CellRef(
                            rs.getString("map_cell_id"), rs.getInt("passable"),
                            rs.getObject("move_cost", Integer.class) == null
                                    ? MapDefaults.MOVE_COST : rs.getInt("move_cost"),
                            null, false));
                },
                mapId);
        return cells;
    }

    /**
     * （批次 154 / 契约 §145.2）**生效落位（完好 ∪ 已摧毁）的物化格覆盖地形**。
     *
     * <p>与 {@code PositionService#cellTraitsAt} 同一口径：建筑一旦落位，这一格的 `passable` /
     * `move_cost` 就是物化格上的值（撤下才回落地图格）。不覆盖会出现「建筑入口压在不可通行格上 →
     * 任何人都永远进不去」——用户 2026-12-07 报的 (4,2) 入口就是这种数据。
     *
     * <p>与 {@link #annotateBuildingCells} 分开：那个只回答「这一格属于哪栋完好的楼、是不是入口」
     * （废墟格不算建筑格）；这里只覆盖地形，已摧毁的落位照样覆盖。
     */
    private void applyMaterializedTerrain(String mapId, Map<Long, CellRef> cells) {
        jdbc.query("select c.row_no, c.col_no, c.passable, c.move_cost"
                        + " from public.t_map_building b"
                        + " join public.t_map_building_cell c on c.map_building_id = b.map_building_id"
                        + " where b.map_id = ? and b.status in (?, ?)"
                        + " order by b.created_at, b.map_building_id, c.row_no, c.col_no",
                rs -> {
                    long key = coordKey(rs.getInt("row_no"), rs.getInt("col_no"));
                    CellRef base = cells.get(key);
                    if (base == null) {
                        return;   // 没有底色格：寻路本来就不走它，不补
                    }
                    Integer passable = rs.getObject("passable", Integer.class);
                    Integer moveCost = rs.getObject("move_cost", Integer.class);
                    cells.put(key, new CellRef(base.mapCellId(),
                            passable == null ? MapDefaults.PASSABLE : passable,
                            moveCost == null ? MapDefaults.MOVE_COST : moveCost,
                            base.buildingId(), base.entrance()));
                },
                mapId, MapBuildingStatuses.INTACT, MapBuildingStatuses.DESTROYED);
    }

    /**
     * 本图**完好的非废墟建筑格**：坐标键 → 所属建筑 id + 是否出入口。
     *
     * <p>只覆盖 `T_MAP_CELL` 里已存在的坐标（寻路本来就只走那些格）；物化格脏数据里有、
     * 底色格没有的坐标不参与（走不过去）。
     */
    private void annotateBuildingCells(String mapId, Map<Long, CellRef> cells) {
        jdbc.query("select c.row_no, c.col_no, c.is_entrance, c.cell_type, b.map_building_id"
                        + " from public.t_map_building b"
                        + " join public.t_map_building_cell c on c.map_building_id = b.map_building_id"
                        + " where b.map_id = ? and b.status = ?"
                        + " order by b.created_at, b.map_building_id, c.row_no, c.col_no",
                rs -> {
                    if (MapCellTypes.RUINS.equals(rs.getString("cell_type"))) {
                        return;   // 规则 4：废墟格不算建筑格
                    }
                    long key = coordKey(rs.getInt("row_no"), rs.getInt("col_no"));
                    CellRef base = cells.get(key);
                    if (base == null) {
                        return;   // 没有底色格：寻路不走它，不补
                    }
                    cells.put(key, new CellRef(base.mapCellId(), base.passable(), base.moveCost(),
                            rs.getString("map_building_id"),
                            rs.getObject("is_entrance", Integer.class) != null
                                    && rs.getObject("is_entrance", Integer.class) == 1));
                },
                mapId, MapBuildingStatuses.INTACT);
    }

    /** 本图上「在图中」的其它角色坐标（排除移动者自己；起点不算被占，与旧实现一致）。 */
    private Set<Long> occupiedOf(String mapId, String movingCharacterId) {
        Set<Long> occupied = new HashSet<>();
        // 用「块 lambda」而不是返回值的表达式 lambda：否则会同时匹配 ResultSetExtractor 与
        // RowCallbackHandler 两个重载，javac 报「query 的引用不明确」。
        jdbc.query("select row_no, col_no from public.t_character_position"
                        + " where map_id = ? and status = ? and character_id <> ?",
                rs -> {
                    occupied.add(coordKey(rs.getInt("row_no"), rs.getInt("col_no")));
                },
                mapId, POSITION_ON_MAP, movingCharacterId);
        return occupied;
    }

    /**
     * 本图行数 / 列数（只用于「路径长度 ≤ 行×列」的上限与消息）。
     *
     * 地图不存在属于数据被改坏（调用方已先用 40407 校验过），这里给 `40000` 兜底而不是 500。
     */
    private int[] requireMapSize(String mapId) {
        if (mapId == null || mapId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "没有可移动的地图");
        }
        List<int[]> sizes = jdbc.query("select row_count, col_count from public.t_map where map_id = ?",
                (rs, rowNum) -> new int[] {rs.getInt("row_count"), rs.getInt("col_count")},
                mapId);
        if (sizes.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "地图不存在：" + mapId);
        }
        return sizes.get(0);
    }

    // ==================== 四、坐标工具 ====================

    /** 8 邻相邻（含四正与四斜；两格相同不算相邻——起点不能出现在路径里）。 */
    private static boolean adjacent8(int rowA, int colA, int rowB, int colB) {
        int rowDiff = Math.abs(rowA - rowB);
        int colDiff = Math.abs(colA - colB);
        return rowDiff <= 1 && colDiff <= 1 && (rowDiff + colDiff > 0);
    }

    /** 坐标 → 一个可做 Map key 的 long（行在高 32 位、列在低 32 位；行列为非负）。 */
    private static long coordKey(int rowNo, int colNo) {
        return ((long) rowNo << 32) | (colNo & 0xffffffffL);
    }

    /**
     * Dijkstra 队列里的一步：已累计消耗 + **斜走步数** + 所在格（批次 121 起斜走参与次级排序）。
     *
     * <p>排序 = 消耗升序 → 斜走步数升序（同消耗时四正优先）→ 行 / 列（确定性）。
     * 邻居表本来就把四正方向放在四斜前面，这个排序再保证「先发现的不一定更优」时也能纠正。
     */
    private record PathStep(int cost, int diagonalSteps, int rowNo, int colNo) {

        static final Comparator<PathStep> ORDER = Comparator
                .comparingInt(PathStep::cost)
                .thenComparingInt(PathStep::diagonalSteps)
                .thenComparingInt(PathStep::rowNo)
                .thenComparingInt(PathStep::colNo);
    }

    /** Dijkstra 的已知最优（消耗, 斜走步数）——次级键只在消耗相同时比较。 */
    private record SearchBest(int cost, int diagonalSteps) {
    }

    /**
     * 一格的寻路 / 触发所需列（`map_cell_id` 只在触发时用）。
     * 批次 121 起带建筑身份：`buildingId` 非空 = 这一格属于某栋**完好落位的非废墟**建筑；
     * `entrance` = 它是不是那栋楼的出入口格。
     */
    private record CellRef(String mapCellId, int passable, int moveCost,
                           String buildingId, boolean entrance) {
    }
}
