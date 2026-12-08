package com.flyfish.prd.campaignsnapshot;

import com.flyfish.prd.character.CharacterCapService;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterGrowthModels;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterProgressService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.scenario.ContentStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * **战役镜像的唯一写入口 + 数值双轨的唯一分流点**（契约 §72 / 业务规则 §29，D95）。
 *
 * ## assertWritePath（应用层校验第 86 条的唯一实现）
 *
 * 「NPC（有副本的）写副本、玩家卡写实际卡」这条分流**只在这里实现一次**：
 * 所有数值写入路径（{@link #writeHealth} / {@link #applyExperience} /
 * {@link #levelUp} / {@link #allocateAttributes} /
 * {@link #deductStamina} / {@link #refillStamina} / {@link #writeProfessionPoint} /
 * {@link #writeActionPoint} / {@link #refillActionPoint}）
 * 都先 {@link #requireCard} 拿到「卡是 NPC 副本还是玩家实际卡」的判定结果，再落到对应表——
 * 调用方（{@code BattleService} 等）**不许自己再判 {@code character_kind}**，否则两份真源迟早分叉。
 *
 * ## 镜像后的不变量
 *
 * - 镜像一旦落成，实际卡与副本两侧各自变化互不影响：**没有**「从实际同步进副本」或
 *   「从副本回写实际」的入口——谁想做就是 {@link ErrorCode#SNAPSHOT_IMMUTABLE}（40957）；
 * - {@code snapshotCharacterIfNeeded} 只在**拉卡落库后**跑一次（幂等：唯一键命中即跳过），
 *   之后再调**不再刷新**既有镜像（幂等跳过 ≠ 重新复制）；
 * - 批次 84 起 {@link #applyExperience} **只累加经验**（不再自动升级、不重算上限）；
 *   升级 / 加点由 {@link #levelUp} / {@link #allocateAttributes} 手动触发，规则与
 *   {@code CharacterProgressService} 的实际卡实现逐条对应（实际卡侧是正本）。
 *
 * ## 依赖方向
 *
 * 只依赖 {@code CharacterRepository}（读实际卡做镜像源）与本包仓储；**不注入**
 * {@code CampaignService} / {@code BattleService}，避免回边（与 {@code MapCellBuffManager} 同一条纪律）。
 * （批次 96 起另注入 `character` 包的两个**上限公式唯一实现**：{@code CharacterProgressService}
 * （行动点上限）与 {@code CharacterCapService}（生命 / 精神 / 心灵点上限）——方向仍是
 * campaignsnapshot → character **单向**，不会成环。）
 */
@Service
public class CampaignSnapshotManager {

    /** 镜像行初始状态（字典 ENABLE_STATUS）。 */
    /** 副本行 / 章节 / 曲线行的「启用」状态码（字典 ENABLE_STATUS 的同一码值，字典不作为运行时依赖）。 */
    private static final String SNAPSHOT_ENABLED = "ENABLED";

    /** 职业经验曲线里算作启用的状态（与 {@code CharacterProgressService} 的 `STATUS_ENABLED` 同值）。 */
    private static final String PROFESSION_CURVE_STATUS_ENABLED = "ENABLED";

    /** 角色轨每升 1 级发放的未分配属性点（批次 84，用户拍板：每级 5 点；与正本同值）。 */
    private static final int ATTR_POINTS_PER_LEVEL = 5;

    /** 属性上限 = 等级 × 10（业务规则 §4.2；批次 84 起加点入口也要按它拦截）。 */
    private static final int ATTR_CAP_PER_LEVEL = 10;

    /** 点数类型（{@link #pointOf} / {@link #writePoint} 的入参；对外不落库，只是分流键）。 */
    public static final String POINT_PROFESSION = "PROFESSION";
    public static final String POINT_SPIRIT = "SPIRIT";
    public static final String POINT_MIND = "MIND";
    /** 体力点（批次 128 / D159：技能消耗的第五种资源）。 */
    public static final String POINT_STAMINA = "STAMINA";

    /** 生效落位状态：完好（与 PositionService / BattleService 同一口径）。 */
    private static final String PLACEMENT_INTACT = "INTACT";

    /** 生效落位状态：已摧毁（撤下 REMOVED 不进镜像）。 */
    private static final String PLACEMENT_DESTROYED = "DESTROYED";

    private final CampaignCharacterSnapshotRepository snapshotRepository;
    private final CharacterSnapshotLookup characterLookup;
    private final JdbcTemplate jdbc;
    /**
     * **行动点上限的唯一公式实现**（批次 86，契约 §83.2）：本类只调用，不复制公式。
     * 依赖方向 campaignsnapshot → character 单向（它只依赖 CharacterRepository + JdbcTemplate，
     * 不注入本包），不会成环。
     */
    private final CharacterProgressService characterProgressService;

    /**
     * **生命 / 精神上限的唯一公式实现**（批次 96，契约 §89 / 业务规则 §41）：本类只调用，不复制公式。
     * 依赖方向 campaignsnapshot → character 单向（它只依赖 {@code RaceAttrService} +
     * {@code CharacterCapModifierSource}，不注入本包），不会成环。
     */
    private final CharacterCapService characterCapService;

    public CampaignSnapshotManager(CampaignCharacterSnapshotRepository snapshotRepository,
                                   CharacterSnapshotLookup characterLookup,
                                   JdbcTemplate jdbc,
                                   CharacterProgressService characterProgressService,
                                   CharacterCapService characterCapService) {
        this.snapshotRepository = snapshotRepository;
        this.characterLookup = characterLookup;
        this.jdbc = jdbc;
        this.characterProgressService = characterProgressService;
        this.characterCapService = characterCapService;
    }

    // ==================== 剧本 / 地图镜像（jdbc 复制，形制照 MapCellBuffManager.materializeChapter） ====================

    /**
     * **剧本镜像**（建战役时调用）：复制剧本名 + 全部已发布章节行到
     * {@code T_CAMPAIGN_SCENARIO_SNAPSHOT}。
     *
     * 形制与 {@code MapCellBuffManager#materializeChapter} 一致：幂等（唯一键
     * {@code (campaign_id, chapter_id)} 命中即跳过，剧本级行 {@code chapter_id = null} 用
     * {@code count(*) = 0} 判）；空转不报错（剧本没章节只少镜像几行，不该让建团失败）。
     *
     * 每次调用先补剧本级行（{@code chapter_id IS NULL}），再补「有、但库里还没有」的章节行——
     * 剧本后来新增章节时重跑本方法能补上缺失行，但**已镜像的行不刷新**（镜像语义不变）。
     *
     * @return 本次新建的镜像行数（幂等命中与空转都是 0），仅供测试与日志用
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public int snapshotScenarioIfNeeded(String campaignId) {
        List<String> rows = jdbc.queryForList(
                "select c.scenario_id from public.t_campaign c where c.campaign_id = ?",
                String.class, campaignId);
        if (rows.isEmpty() || rows.get(0) == null) {
            return 0;   // 战役不存在 / 没挂剧本：空转（与 MapCellBuffManager 同一取法）
        }
        String scenarioId = rows.get(0);
        LocalDateTime now = LocalDateTime.now();
        int created = 0;

        // ---- 剧本级行（chapter_id IS NULL；幂等判据「本战役还没有剧本级行」）----
        Integer topLevel = jdbc.queryForObject(
                "select count(*) from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id is null",
                Integer.class, campaignId);
        if (topLevel != null && topLevel == 0) {
            List<String> names = jdbc.queryForList(
                    "select scenario_name from public.t_scenario where scenario_id = ?",
                    String.class, scenarioId);
            jdbc.update("insert into public.t_campaign_scenario_snapshot"
                            + " (snapshot_id, campaign_id, scenario_id, scenario_name,"
                            + " chapter_id, chapter_no, chapter_name, chapter_content,"
                            + " current_chapter_no, status, created_at, updated_at)"
                            + " values (?, ?, ?, ?, null, null, null, null,"
                            + " (select current_chapter_no from public.t_campaign"
                            + "   where campaign_id = ?), ?, ?, ?)",
                    UserService.newId(), campaignId, scenarioId,
                    names.isEmpty() ? null : names.get(0),
                    campaignId, SNAPSHOT_ENABLED, now, now);
            created++;
        }

        // ---- 章节行：只镜像**已发布**章节；已镜像过的跳过 ----
        List<ChapterRow> chapters = jdbc.query(
                "select chapter_id, chapter_no, chapter_name, chapter_content"
                        + " from public.t_chapter where scenario_id = ? and status = ?"
                        + " order by chapter_no",
                (rs, rowNum) -> new ChapterRow(rs.getString("chapter_id"),
                        rs.getObject("chapter_no", Integer.class), rs.getString("chapter_name"),
                        rs.getString("chapter_content")),
                scenarioId, ContentStatuses.CHAPTER_PUBLISHED);
        for (ChapterRow chapter : chapters) {
            Integer exists = jdbc.queryForObject(
                    "select count(*) from public.t_campaign_scenario_snapshot"
                            + " where campaign_id = ? and chapter_id = ?",
                    Integer.class, campaignId, chapter.chapterId());
            if (exists != null && exists > 0) {
                continue;   // 幂等：命中即跳过（不刷新）
            }
            // ⚠️ 剧本名镜像时刻取（t_campaign 上没有该列）；占位符共 9 个
            // （snapshot_id / campaign_id 走 select 常量：? 与 s.campaign_id）——
            // current_chapter_no 是列值不是参数，参数序列别多绑。
            jdbc.update("insert into public.t_campaign_scenario_snapshot"
                            + " (snapshot_id, campaign_id, scenario_id, scenario_name,"
                            + " chapter_id, chapter_no, chapter_name, chapter_content,"
                            + " current_chapter_no, status, created_at, updated_at)"
                            + " select ?, s.campaign_id, s.scenario_id, sc.scenario_name,"
                            + " ?, ?, ?, ?, s.current_chapter_no, ?, ?, ?"
                            + " from public.t_campaign s"
                            + " join public.t_scenario sc on sc.scenario_id = s.scenario_id"
                            + " where s.campaign_id = ?",
                    UserService.newId(), chapter.chapterId(), chapter.chapterNo(),
                    chapter.chapterName(), chapter.chapterContent(),
                    SNAPSHOT_ENABLED, now, now, campaignId);
            created++;
        }
        return created;
    }

    /**
     * **地图镜像**（建战役冻结全部章节 / 章节开放时调用）：复制该章地图 + 全部格子 + 生效落位物化格到
     * {@code T_CAMPAIGN_MAP_SNAPSHOT} / {@code T_CAMPAIGN_MAP_CELL_SNAPSHOT}，并把该图生效落位对应的
     * **建筑定义**镜像到 {@code T_CAMPAIGN_BUILDING_SNAPSHOT}（批次 159，契约 §149.2）。
     *
     * 幂等：{@code uq_t_campaign_map_snapshot (campaign_id, chapter_id)} 命中即整章跳过
     * （一战役一章一行快照，Lead 裁定）；格子行随后按
     * {@code uq_t_campaign_map_cell_snapshot (map_snapshot_id, source_map_cell_id)} 逐格补缺。
     *
     * 物化格来源 = 该图**生效落位**（完好 ∪ 已摧毁，与 {@code PositionService} 的
     * {@code INTACT/DESTROYED} 口径一致；撤下不进镜像）的 {@code T_MAP_BUILDING_CELL}：
     * 有落位物化格的坐标以物化格为准（cellType / isEntrance / mapBuildingId 来自落位），
     * 其余坐标镜像底色格 {@code T_MAP_CELL}。没有地图 / 没有格子都是空转（镜像不是业务动作）。
     *
     * @return 本次新建的**地图快照行**数（0 = 已镜像过或空转），仅供测试与日志用
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public int materializeMapIfNeeded(String campaignId, int chapterNo) {
        // 战役 + 章节号的地图（uq_t_map_chapter 保证一章最多一张）
        List<MapRow> maps = jdbc.query(
                "select m.map_id, m.chapter_id, m.map_name, m.row_count, m.col_count,"
                        + " m.map_type, m.effect_desc"
                        + " from public.t_campaign c"
                        + " join public.t_chapter ch on ch.scenario_id = c.scenario_id"
                        + "     and ch.chapter_no = ?"
                        + " join public.t_map m on m.chapter_id = ch.chapter_id"
                        + " where c.campaign_id = ?",
                (rs, rowNum) -> new MapRow(rs.getString("map_id"), rs.getString("chapter_id"),
                        rs.getString("map_name"), rs.getObject("row_count", Integer.class),
                        rs.getObject("col_count", Integer.class), rs.getString("map_type"),
                        rs.getString("effect_desc")),
                chapterNo, campaignId);
        if (maps.isEmpty()) {
            return 0;   // 该章没有地图：空转
        }
        MapRow map = maps.get(0);
        LocalDateTime now = LocalDateTime.now();

        Integer exists = jdbc.queryForObject(
                "select count(*) from public.t_campaign_map_snapshot"
                        + " where campaign_id = ? and chapter_id = ?",
                Integer.class, campaignId, map.chapterId());
        if (exists != null && exists > 0) {
            return 0;   // 幂等：整章已镜像过
        }
        String mapSnapshotId = UserService.newId();
        jdbc.update("insert into public.t_campaign_map_snapshot"
                        + " (map_snapshot_id, campaign_id, source_map_id, chapter_id, map_name,"
                        + " row_count, col_count, map_type, effect_desc, status, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                mapSnapshotId, campaignId, map.mapId(), map.chapterId(), map.mapName(),
                map.rowCount(), map.colCount(), map.mapType(), map.effectDesc(),
                SNAPSHOT_ENABLED, now, now);

        // ---- 生效落位的物化格（覆盖同坐标的底色格）----
        java.util.Map<String, PlacementCell> placements = new java.util.HashMap<>();
        jdbc.query(
                "select b.map_building_id, bc.map_building_cell_id, bc.row_no, bc.col_no, bc.cell_type,"
                        + " bc.is_entrance, bc.passable, bc.move_cost, bc.effect_desc"
                        + " from public.t_map_building b"
                        + " join public.t_map_building_cell bc"
                        + "   on bc.map_building_id = b.map_building_id"
                        + " where b.map_id = ? and b.status in (?, ?)",
                rs -> {
                    placements.put(rs.getInt("row_no") + "," + rs.getInt("col_no"),
                            new PlacementCell(rs.getString("map_building_id"),
                                    rs.getString("map_building_cell_id"), rs.getString("cell_type"),
                                    rs.getObject("is_entrance", Integer.class),
                                    rs.getObject("passable", Integer.class),
                                    rs.getObject("move_cost", Integer.class),
                                    rs.getString("effect_desc")));
                },
                map.mapId(), PLACEMENT_INTACT, PLACEMENT_DESTROYED);

        // ---- 逐格镜像：物化格优先，底色格补位 ----
        List<CellRow> cells = jdbc.query(
                "select map_cell_id, row_no, col_no, cell_type, passable, move_cost, effect_desc"
                        + " from public.t_map_cell where map_id = ? order by row_no, col_no",
                (rs, rowNum) -> new CellRow(rs.getString("map_cell_id"),
                        rs.getObject("row_no", Integer.class), rs.getObject("col_no", Integer.class),
                        rs.getString("cell_type"), rs.getObject("passable", Integer.class),
                        rs.getObject("move_cost", Integer.class), rs.getString("effect_desc")),
                map.mapId());
        java.util.Set<String> mirrored = new java.util.HashSet<>();
        for (CellRow cell : cells) {
            insertCellSnapshot(mapSnapshotId, cell.mapCellId(), cell.rowNo(), cell.colNo(),
                    cell.cellType(), cell.passable(), cell.moveCost(), cell.effectDesc(),
                    null, null, null, placements, now);
            mirrored.add(cell.rowNo() + "," + cell.colNo());
        }
        // 落位物化格里超出底色格清单的坐标（数据不一致的历史库）也镜像，不丢格
        for (java.util.Map.Entry<String, PlacementCell> entry : placements.entrySet()) {
            if (!mirrored.contains(entry.getKey())) {
                String[] xy = entry.getKey().split(",");
                insertCellSnapshot(mapSnapshotId, null, Integer.parseInt(xy[0]), Integer.parseInt(xy[1]),
                        entry.getValue().cellType(), entry.getValue().passable(),
                        entry.getValue().moveCost(), entry.getValue().effectDesc(),
                        entry.getValue().mapBuildingId(), entry.getValue().isEntrance(),
                        entry.getValue().sourceMapBuildingCellId(), null, now);
            }
        }
        // （批次 159 / 契约 §149.2 / 业务规则 §90 R1）：同一时机镜像该图生效落位对应的**建筑定义**
        // （名称 / 说明 / 可摧毁）——之后实际建筑删除 / 改状态都不进战役；形状与物化格已在上面格子快照里。
        insertBuildingSnapshots(campaignId, mapSnapshotId, map.mapId(), now);
        return 1;
    }

    /**
     * 插一行格子镜像。物化格覆盖时 {@code cellType / isEntrance / passable / mapBuildingId}
     * 用落位物化格的值；废墟标记 {@code ruin_flag} 按列注释口径 = {@code cell_type = RUINS}。
     */
    private void insertCellSnapshot(String mapSnapshotId, String sourceMapCellId,
                                    Integer rowNo, Integer colNo, String cellType,
                                    Integer passable, Integer moveCost, String effectDesc,
                                    String mapBuildingId, Integer isEntrance, String sourceMapBuildingCellId,
                                    java.util.Map<String, PlacementCell> placements,
                                    LocalDateTime now) {
        String key = rowNo + "," + colNo;
        PlacementCell placement = placements == null ? null : placements.get(key);
        if (placement != null) {
            // （批次 159 / 契约 §145.1 / §149.3）：物化格是这一格的**生效地形**，
            // 不止通行性——move_cost / effect_desc 也一并覆盖，否则「建筑入口压在 0~2 消耗格上」时
            // 前端按 buildings[].cells[].moveCost 累加体力会算错。
            cellType = placement.cellType();
            passable = placement.passable();
            mapBuildingId = placement.mapBuildingId();
            isEntrance = placement.isEntrance();
            // （批次 159 追加 / 契约 §149.2）：镜像落位格自己的 id —— 战役内读格子加成时
            // 用它在 T_ATTR_VALUE 里按 owner_type = MAP_BUILDING_CELL 取属性（建筑格自己的加成）。
            sourceMapBuildingCellId = placement.sourceMapBuildingCellId();
            if (placement.moveCost() != null) {
                moveCost = placement.moveCost();
            }
            if (placement.effectDesc() != null) {
                effectDesc = placement.effectDesc();
            }
        }
        jdbc.update("insert into public.t_campaign_map_cell_snapshot"
                        + " (cell_snapshot_id, map_snapshot_id, source_map_cell_id, row_no, col_no,"
                        + " cell_type, passable, move_cost, effect_desc, is_entrance,"
                        + " map_building_id, source_map_building_cell_id, ruin_flag, created_at, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UserService.newId(), mapSnapshotId, sourceMapCellId, rowNo, colNo,
                cellType, passable, moveCost, effectDesc, isEntrance,
                mapBuildingId, sourceMapBuildingCellId,
                com.flyfish.prd.map.MapCellTypes.RUINS.equals(cellType) ? 1 : 0,
                now, now);
    }

    /**
     * **建战役一次性冻结全部已发布章节及其地图**（契约 §149.1 / 业务规则 §90 R1，批次 159）：
     * 从 {@code T_CAMPAIGN_SCENARIO_SNAPSHOT} 取本战役的章节镜像行（{@code chapter_id} 非空、
     * {@code status = ENABLED}、按 {@code chapter_no} 升序），逐个 chapter_no 调
     * {@link #materializeMapIfNeeded}（幂等：已镜像过的章跳过）。
     *
     * <p>**只认镜像章节**：实际后来新增 / 修改的章节不在快照里，因此不会进入本战役
     * （「冻结」的直接结果，不是缺陷）。无章节 / 空转返回 0、不报错。
     *
     * <p>（批次 159 冻结口径）**章节开放不再补镜像**：{@code CampaignService} 的章节抬升路径
     * （结束场次 / 推进章节）只改进度数字，不再调用任何 materialize 方法；本方法只在建战役时调用一次。
     *
     * @return 本次新建的**地图快照行**数（0 = 无章节、已全部镜像过或该章没有地图）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public int materializeAllChapterMapsIfNeeded(String campaignId) {
        int created = 0;
        for (Integer chapterNo : mirroredChapterNos(campaignId)) {
            created += materializeMapIfNeeded(campaignId, chapterNo);
        }
        return created;
    }

    /**
     * 本战役**镜像章节**的章节号（{@code T_CAMPAIGN_SCENARIO_SNAPSHOT} 的章节行，启用、升序）。
     *
     * <p>契约 §149.1：建战役一次性冻结全部已发布章节后，「开章物化地格增减益」也要遍历
     * **全部镜像章节**（不再只物化第 1 章）。这里只读快照表，不回查 {@code T_CHAPTER}
     * （业务规则 §90 R2：战役上下文不回查实际物）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public List<Integer> mirroredChapterNos(String campaignId) {
        return jdbc.queryForList(
                "select chapter_no from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id is not null and status = ?"
                        + " and chapter_no is not null order by chapter_no",
                Integer.class, campaignId, SNAPSHOT_ENABLED);
    }

    /**
     * **建筑镜像**（随地图镜像一起写，契约 §149.2 / 业务规则 §90 R1）。
     *
     * <p>来源 = 该图**生效落位**（完好 ∪ 已摧毁；撤下 {@code REMOVED} 不镜像）join
     * {@code T_BUILDING}，取镜像时刻的名称 / 说明 / 可摧毁逐条插入
     * {@code T_CAMPAIGN_BUILDING_SNAPSHOT}。幂等：唯一键
     * {@code (campaign_id, source_map_building_id)} 命中即跳过（不刷新）。
     *
     * @return 本次新建的建筑镜像行数
     */
    private int insertBuildingSnapshots(String campaignId, String mapSnapshotId, String sourceMapId,
                                        LocalDateTime now) {
        List<BuildingRow> buildings = jdbc.query(
                "select b.map_building_id, b.building_id, bd.building_name, bd.building_desc,"
                        + " bd.destructible"
                        + " from public.t_map_building b"
                        + " join public.t_building bd on bd.building_id = b.building_id"
                        + " where b.map_id = ? and b.status in (?, ?)",
                (rs, rowNum) -> new BuildingRow(rs.getString("map_building_id"),
                        rs.getString("building_id"), rs.getString("building_name"),
                        rs.getString("building_desc"), rs.getObject("destructible", Integer.class)),
                sourceMapId, PLACEMENT_INTACT, PLACEMENT_DESTROYED);
        int created = 0;
        for (BuildingRow building : buildings) {
            Integer exists = jdbc.queryForObject(
                    "select count(*) from public.t_campaign_building_snapshot"
                            + " where campaign_id = ? and source_map_building_id = ?",
                    Integer.class, campaignId, building.mapBuildingId());
            if (exists != null && exists > 0) {
                continue;   // 幂等：命中即跳过（不刷新既有镜像行）
            }
            jdbc.update("insert into public.t_campaign_building_snapshot"
                            + " (campaign_building_snapshot_id, campaign_id, map_snapshot_id,"
                            + " source_map_building_id, building_id, building_name, building_desc,"
                            + " destructible, status, created_at, updated_at)"
                            + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), campaignId, mapSnapshotId, building.mapBuildingId(),
                    building.buildingId(), building.buildingName(), building.buildingDesc(),
                    building.destructible(), SNAPSHOT_ENABLED, now, now);
            created++;
        }
        return created;
    }

    /** 剧本章节镜像的取值行。 */
    private record ChapterRow(String chapterId, Integer chapterNo, String chapterName,
                              String chapterContent) {
    }

    /** 章节地图镜像的取值行。 */
    private record MapRow(String mapId, String chapterId, String mapName, Integer rowCount,
                          Integer colCount, String mapType, String effectDesc) {
    }

    /** 底色格镜像的取值行。 */
    private record CellRow(String mapCellId, Integer rowNo, Integer colNo, String cellType,
                           Integer passable, Integer moveCost, String effectDesc) {
    }

    /** 生效落位物化格的取值行（覆盖同坐标底色格用；含生效地形的 move_cost / effect_desc）。 */
    private record PlacementCell(String mapBuildingId, String sourceMapBuildingCellId, String cellType,
                                 Integer isEntrance, Integer passable, Integer moveCost, String effectDesc) {
    }

    /** 建筑镜像的取值行（生效落位 join 建筑定义）。 */
    private record BuildingRow(String mapBuildingId, String buildingId, String buildingName,
                               String buildingDesc, Integer destructible) {
    }

    // ==================== 镜像（写入口） ====================

    /**
     * **拉卡即复制**（判序 ⑧ 落库之后调用）：{@code character_kind = NPC} 才复制身份 + 17 数值到
     * 副本表；玩家卡跳过（返回 {@code false}，不是错误——玩家卡本来就没有副本）。
     *
     * 幂等：唯一键命中（同战役同卡已在，或同 {@code campaignCharacterId} 已有镜像）直接跳过，
     * **不刷新**既有镜像的任何列——「镜像后实际变化不进战役」就是从这里开始成立的。
     *
     * @return 本次**新建**了镜像行才返回 {@code true}（幂等命中与玩家卡都是 {@code false}）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public boolean snapshotCharacterIfNeeded(String campaignId, String campaignCharacterId,
                                             String characterId) {
        if (campaignId == null || campaignCharacterId == null || characterId == null) {
            return false;   // 数据不完整不镜像：调用方（拉卡）在这三个 id 齐全后才落库
        }
        CharacterEntity source = characterLookup.findById(characterId).orElse(null);
        // （D162，契约 §132）：固定物建筑与 NPC 一样要镜像——战役内读它的生命值 / 战斗状态
        // 必须与 NPC 同一套读口（战役镜像不回流实际卡）。玩家卡仍不镜像。
        if (source == null
                || (!CharacterKinds.NPC.equals(source.getCharacterKind())
                    && !CharacterKinds.FIXED_BUILDING.equals(source.getCharacterKind()))) {
            return false;   // 玩家卡 / 卡已被删：不镜像
        }
        if (snapshotRepository.findByCampaignCharacterId(campaignCharacterId).isPresent()
                || snapshotRepository.existsByCampaignIdAndSourceCharacterId(campaignId, characterId)) {
            return false;   // 幂等命中：已有镜像，绝不刷新（见类注释「不变量」）
        }
        CampaignCharacterSnapshotEntity row = CampaignCharacterSnapshotEntity.create(
                UserService.newId(), campaignId, campaignCharacterId, characterId, LocalDateTime.now());
        row.applySnapshotOf(source);
        // （批次 96，契约 §89.2 第 6 条 / 业务规则 §41 R2）：拉卡镜像**必须按上限公式重算**副本的
        // 生命 / 精神上限两列——不再沿用实际卡的 max 列，也不再用「空 / ≤0 才取体质 / 精神」的旧归一。
        // 输入取副本行的体质 / 精神 / 等级 / 职业等级 / raceId（空按 0）；常驻三路修正（天赋 EFFECTIVE /
        // 已装配被动技能 / 已装备物品）不镜像，按 D95「常驻三路仍读实际表」用**实际卡 characterId** 取。
        recomputeSnapshotCaps(row);
        // （批次 95 / 契约 §88.2 第 5 条）其余镜像归一：等级 / 敏捷空按 0 参与体力推导；
        // 当前值仍按既有规则归一——空 / ≤0 → 满值（显式 0 血 / 0 体力的「进战役回满」既有行为保留）；
        // 上限变化**不夹取**当前值（§89.2：上限提高不补满、上限降低不回夹，只在这里做「空 / ≤0」归一）。
        int level = row.getLevel() == null ? 0 : Math.max(0, row.getLevel());
        int agility = row.getAgility() == null ? 0 : row.getAgility();
        if (row.getMaxStamina() == null || row.getMaxStamina() <= 0) {
            row.setMaxStamina(level * 2 + agility);
        }
        if (row.getStamina() == null || row.getStamina() <= 0) {
            row.setStamina(row.getMaxStamina());
        }
        if (row.getHealth() == null || row.getHealth() <= 0) {
            row.setHealth(row.getMaxHealth());
        }
        if (row.getSpirit() == null || row.getSpirit() <= 0) {
            row.setSpirit(row.getMaxSpirit());
        }
        // （批次 86，契约 §83.2）：行动点同「进战役按满值归一」——**一律**写成镜像时刻的行动点上限
        // （等级 / 职业等级取镜像行本身；无职业职业项按 0）。上限是推导值不建列。
        row.setActionPoint(characterProgressService.actionPointCapOf(
                row.getLevel(), row.getProfessionId(), row.getProfessionLevel()));
        snapshotRepository.save(row);
        // （D161，批次 137）：拉卡即镜像 NPC 的**四类能力行**（天赋 / 技能 / 物品 / 角色状态）——
        // 战役内这四类行只读副本（实际卡后续调整不进战役），战役内玩法变化写副本。
        mirrorCharacterAbilities(campaignCharacterId, characterId, LocalDateTime.now());
        return true;
    }

    /**
     * **拉卡时复制 NPC 的四类能力行**到对应副本表（D161 / 契约 §130）：
     * 天赋（`EFFECTIVE`）/ 技能（`EQUIPPED`）/ 物品（`HELD`）/ 角色状态（`ACTIVE`）。
     *
     * 幂等：任一副本表已有该战役角色卡的行 → 直接返回，**绝不刷新**（镜像语义）；
     * 空能力（四类都没有）重复调用也只会空转。玩家卡不调用本方法。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void mirrorCharacterAbilities(String campaignCharacterId, String characterId, LocalDateTime now) {
        if (alreadyMirroredAbilities(campaignCharacterId)) {
            return;
        }
        List<AbilitySnapshotRow> talents = jdbc.query(
                "select character_talent_id, talent_id, source_type, source_id, status"
                        + " from public.t_character_talent where character_id = ? and status = ?",
                (rs, rowNum) -> new AbilitySnapshotRow(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5)),
                characterId, "EFFECTIVE");
        for (AbilitySnapshotRow row : talents) {
            jdbc.update("insert into public.t_campaign_character_talent_snapshot"
                            + " (campaign_character_talent_snapshot_id, campaign_character_id,"
                            + " source_character_talent_id, talent_id, source_type, source_id, status,"
                            + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), campaignCharacterId, row.sourceRowId(), row.definitionId(),
                    row.sourceType(), row.sourceRef(), row.status(), now, now);
        }
        List<AbilitySnapshotRow> skills = jdbc.query(
                "select character_skill_id, skill_id, source_type, source_id, status"
                        + " from public.t_character_skill where character_id = ? and status = ?",
                (rs, rowNum) -> new AbilitySnapshotRow(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5)),
                characterId, "EQUIPPED");
        for (AbilitySnapshotRow row : skills) {
            jdbc.update("insert into public.t_campaign_character_skill_snapshot"
                            + " (campaign_character_skill_snapshot_id, campaign_character_id,"
                            + " source_character_skill_id, skill_id, source_type, source_id, status,"
                            + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), campaignCharacterId, row.sourceRowId(), row.definitionId(),
                    row.sourceType(), row.sourceRef(), row.status(), now, now);
        }
        List<ItemSnapshotRow> items = jdbc.query(
                "select character_item_id, item_id, equip_slot, quantity, status"
                        + " from public.t_character_item where character_id = ? and status = ?",
                (rs, rowNum) -> new ItemSnapshotRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, Integer.class), rs.getString(5)),
                characterId, "HELD");
        for (ItemSnapshotRow row : items) {
            jdbc.update("insert into public.t_campaign_character_item_snapshot"
                            + " (campaign_character_item_snapshot_id, campaign_character_id,"
                            + " source_character_item_id, item_id, equip_slot, quantity, status,"
                            + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), campaignCharacterId, row.sourceRowId(), row.itemId(),
                    row.equipSlot(), row.quantity(), row.status(), now, now);
        }
        List<StateSnapshotRow> states = jdbc.query(
                "select state_id, attr_code, modifier_value, source_type, source_id, remaining_rounds, status"
                        + " from public.t_character_state where character_id = ? and status = ?",
                (rs, rowNum) -> new StateSnapshotRow(rs.getString(1), rs.getString(2),
                        rs.getObject(3, Integer.class), rs.getString(4), rs.getString(5),
                        rs.getObject(6, Integer.class), rs.getString(7)),
                characterId, "ACTIVE");
        for (StateSnapshotRow row : states) {
            jdbc.update("insert into public.t_campaign_character_state_snapshot"
                            + " (campaign_character_state_snapshot_id, campaign_character_id, source_state_id,"
                            + " attr_code, modifier_value, source_type, source_id, remaining_rounds, status,"
                            + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), campaignCharacterId, row.sourceRowId(), row.attrCode(),
                    row.modifierValue(), row.sourceType(), row.sourceRef(), row.remainingRounds(),
                    row.status(), now, now);
        }
    }

    /** 四类副本表里任一行已存在 = 已镜像（幂等开关）。 */
    private boolean alreadyMirroredAbilities(String campaignCharacterId) {
        Integer count = jdbc.queryForObject(
                "select (select count(*) from public.t_campaign_character_talent_snapshot"
                        + " where campaign_character_id = ?)"
                        + " + (select count(*) from public.t_campaign_character_skill_snapshot"
                        + " where campaign_character_id = ?)"
                        + " + (select count(*) from public.t_campaign_character_item_snapshot"
                        + " where campaign_character_id = ?)"
                        + " + (select count(*) from public.t_campaign_character_state_snapshot"
                        + " where campaign_character_id = ?)",
                Integer.class, campaignCharacterId, campaignCharacterId,
                campaignCharacterId, campaignCharacterId);
        return count != null && count > 0;
    }

    /** 一条能力副本来源行（天赋 / 技能共用形状）。 */
    private record AbilitySnapshotRow(String sourceRowId, String definitionId, String sourceType,
                                      String sourceRef, String status) {
    }

    /** 一条物品副本来源行。 */
    private record ItemSnapshotRow(String sourceRowId, String itemId, String equipSlot,
                                   Integer quantity, String status) {
    }

    /** 一条角色状态副本来源行。 */
    private record StateSnapshotRow(String sourceRowId, String attrCode, Integer modifierValue,
                                    String sourceType, String sourceRef, Integer remainingRounds,
                                    String status) {
    }

    // ==================== 生效卡面（双轨判定的唯一出口） ====================

    /**
     * 一份「生效卡面」：NPC → 副本行；玩家 → 实际卡。数值写入路径按 {@link #kind} 分流。
     *
     * @param kind           {@code SNAPSHOT}（NPC 副本）/ {@code ACTUAL}（玩家实际卡）
     * @param snapshot       NPC 时的副本行（玩家恒 {@code null}）
     * @param actual         玩家时的实际卡实体（NPC 恒 {@code null}）
     * @param characterId    实际角色卡 id（两种都有，供日志与回执）
     */
    public record EffectiveCard(Kind kind, CampaignCharacterSnapshotEntity snapshot,
                                CharacterEntity actual, String characterId) {

        public enum Kind { SNAPSHOT, ACTUAL }

        /** 生效等级（两边都可能为 NULL，**空按 0** 归一；批次 95 / 契约 §88.2）。 */
        public int levelOrZero() {
            Integer level = kind == Kind.SNAPSHOT ? snapshot.getLevel() : actual.getLevel();
            return level == null ? 0 : Math.max(0, level);
        }
    }

    /**
     * （D95 双轨）增减益**即时结算**的五列写（NPC 落副本、玩家落实际卡；应用层校验第 86 条）。
     *
     * 调用方（{@code CampaignBuffService#settleInstantEffects}）已按效果求和并算好目标值，
     * 本方法只负责「落到哪张表」：NPC 写副本 {@code health/spirit/stamina/mind/profession_point}
     * （生命 / 精神 / 体力封顶沿用**镜像行**的上限列）；玩家卡写实际卡同名列（封顶沿用实际卡的上限列）。
     * **心灵点没有上限列**：它的上限是推导值（批次 105 起 `floor(等级 / 10)`），本方法按**生效卡面等级**在写入时封顶
     * （批次 96，契约 §89.3 / 业务规则 §41 R3，见 {@link #clampMindPoint}）。
     *
     * @param healthMax / spiritMax / staminaMax 调用方读到的上限值（封顶口径的原料）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void writeInstantPoints(String campaignCharacterId, String characterId,
                                   int health, Integer healthMax,
                                   int spirit, Integer spiritMax,
                                   int stamina, Integer staminaMax,
                                   int mind, int profession, LocalDateTime now) {
        EffectiveCard card = requireCardFor(campaignCharacterId, characterId);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            CampaignCharacterSnapshotEntity mirror = card.snapshot();
            mirror.setHealth(clampPoint(health, mirror.getMaxHealth()));
            mirror.setSpirit(clampPoint(spirit, mirror.getMaxSpirit()));
            mirror.setStamina(clampPoint(stamina, mirror.getMaxStamina()));
            // （批次 96，契约 §89.3 / 业务规则 §41 R3）心灵点增加时封顶上限、扣减不低于 0。
            mirror.setMind(clampMindPoint(mind, mirror.getMind(), card));
            mirror.setProfessionPointInternal(Math.max(0, profession));
            mirror.setUpdatedAt(now);
            snapshotRepository.save(mirror);
        } else {
            // jdbc 五列 update（同 writeProfessionPoint 的注：不用 JPA merge 覆盖别的数值列）
            jdbc.update("update public.t_character set health_point = ?, spirit_point = ?,"
                            + " stamina_point = ?, mind_point = ?, profession_point = ?, updated_at = ?"
                            + " where character_id = ?",
                    clampPoint(health, healthMax), clampPoint(spirit, spiritMax),
                    clampPoint(stamina, staminaMax),
                    clampMindPoint(mind, card.actual().getMindPoint(), card),
                    Math.max(0, profession), now, card.characterId());
        }
    }

    /** 封顶（上限列可空：NULL = 不封顶，与 {@code CampaignBuffService#clamp} 同一口径）。 */
    private static int clampPoint(int value, Integer cap) {
        return cap == null ? Math.max(0, value) : Math.max(0, Math.min(value, cap));
    }

    /** 生效卡面等级（空 / 负按 0）——心灵点上限按它算（契约 §89 / 业务规则 §41 R3）。 */
    private static int levelOf(EffectiveCard card) {
        Integer level = card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getLevel() : card.actual().getLevel();
        return level == null ? 0 : Math.max(0, level);
    }

    /**
     * 心灵点写入封顶（批次 96，契约 §89.3 / 业务规则 §41 R3）：
     * **增加时**封顶 `min(上限, max(0, 新值))`（上限 = {@link CharacterCapService#mindCapOf} 按生效
     * 卡面等级算的值；**0 就是 0**，不是「无上限」）；**扣减 / 不变时只保证不低于 0**。
     *
     * <p>「上限降低不回溯夹取既有当前值」：既有值若已高于（降低后的）上限，增加写入时以**既有值**
     * 为顶（`max(上限, 既有值)`），不会因为一次「增加」反而把当前值往回夹；当前值 ≤ 上限时
     * 这条退化成契约的 `min(上限, 新值)`。读侧一律原样返回（本方法不参与读）。
     *
     * @param oldValue 生效卡面上的既有当前值（NULL 按 0），用于区分「增加」与「扣减」
     */
    private int clampMindPoint(int value, Integer oldValue, EffectiveCard card) {
        int safe = Math.max(0, value);
        int old = oldValue == null ? 0 : Math.max(0, oldValue);
        if (safe <= old) {
            return safe;   // 扣减 / 不变：只保证不低于 0
        }
        int ceiling = Math.max(old, characterCapService.mindCapOf(levelOf(card)));
        return Math.min(safe, ceiling);
    }

    /**
     * （D95 双轨）带**实际卡兜底 id** 的生效卡面判定：副本行存在 → NPC；否则按
     * {@code characterId} 直接读实际卡（调用方已经持有 id，不必再沿战役角色行反查）。
     * 供「写库点已同时握有 campaignCharacterId 与 characterId」的调用方用（如增减益即时结算）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public EffectiveCard requireCardFor(String campaignCharacterId, String characterId) {
        CampaignCharacterSnapshotEntity snapshot =
                snapshotRepository.findByCampaignCharacterId(campaignCharacterId).orElse(null);
        if (snapshot != null && SNAPSHOT_ENABLED.equals(snapshot.getStatus())) {
            return new EffectiveCard(EffectiveCard.Kind.SNAPSHOT, snapshot, null,
                    snapshot.getSourceCharacterId());
        }
        CharacterEntity actual = characterId == null ? null
                : characterLookup.findById(characterId).orElse(null);
        if (actual == null) {
            throw new BizException(ErrorCode.CAMPAIGN_SNAPSHOT_NOT_FOUND,
                    "这份战役角色卡既没有 NPC 镜像，也找不到实际角色卡");
        }
        return new EffectiveCard(EffectiveCard.Kind.ACTUAL, null, actual, actual.getCharacterId());
    }

    /**
     * 按 {@code campaignCharacterId} 取「生效卡面」——**数值双轨判定的唯一出口**。
     *
     * 先查副本行：有 → NPC，走副本；没有 → 查实际卡：是玩家卡 → 走实际卡；
     * 实际卡不存在或也不是玩家卡（数据被外力改坏）→ {@link ErrorCode#CAMPAIGN_SNAPSHOT_NOT_FOUND}（40956）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public EffectiveCard requireCard(String campaignCharacterId) {
        CampaignCharacterSnapshotEntity snapshot =
                snapshotRepository.findByCampaignCharacterId(campaignCharacterId).orElse(null);
        if (snapshot != null && SNAPSHOT_ENABLED.equals(snapshot.getStatus())) {
            return new EffectiveCard(EffectiveCard.Kind.SNAPSHOT, snapshot, null,
                    snapshot.getSourceCharacterId());
        }
        // 没有副本（玩家卡路径）：沿战役角色行反查实际卡（查询实现见 CharacterSnapshotLookup）。
        CharacterEntity actual = characterLookup
                .findByCampaignCharacterId(campaignCharacterId).orElse(null);
        if (actual == null) {
            throw new BizException(ErrorCode.CAMPAIGN_SNAPSHOT_NOT_FOUND,
                    "这份战役角色卡既没有 NPC 镜像，也找不到实际角色卡");
        }
        return new EffectiveCard(EffectiveCard.Kind.ACTUAL, null, actual, actual.getCharacterId());
    }

    // ==================== 数值写（全部走 requireCard 分流） ====================

    /**
     * 写生命值（NPC → 副本 {@code health}；玩家 → 实际卡 {@code health_point}）。
     *
     * <p>（批次 121）**生命值不可为负**：本方法是生命值的唯一写口，写入前统一夹到 `>= 0`
     * （NPC 副本与玩家实际卡两路同一口径）。调用方算出的「伤害后生命」即使为负，落库也只会是 0。
     *
     * @return 实际角色卡 id（调用方写行动流水 / 日志用）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public String writeHealth(String campaignCharacterId, int healthAfter, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        int safeHealth = Math.max(0, healthAfter);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            card.snapshot().setHealth(safeHealth);
            card.snapshot().setUpdatedAt(now);
            snapshotRepository.save(card.snapshot());
        } else {
            // ⚠️ jdbc 单列 update（不用 JPA merge）：同事务里其它数值列可能刚被 jdbc 写过，
            // merge 会用加载时刻的旧值覆盖它们（见 writeProfessionPoint 的注）。
            //
            // （批次 121）同时同步**一级缓存里的实际卡实体**：本方法走 jdbc 绕开 JPA，但同一事务内
            // 后续只要有 JPA flush（例：击杀后自动结算经验 save 玩家卡），就会用加载时刻的旧生命值
            // 把本行覆盖回去（实测：过量击杀 → 自动结算经验后玩家卡生命写回受伤前的值）。
            // 同步实体字段后，后续 flush 写出的也是新值；jdbc 这一条仍保证没有后续 flush 时也落库。
            card.actual().setHealthPoint(safeHealth);
            card.actual().setUpdatedAt(now);
            jdbc.update("update public.t_character set health_point = ?, updated_at = ?"
                            + " where character_id = ?",
                    safeHealth, now, card.characterId());
        }
        return card.characterId();
    }

    /**
     * （批次 86，契约 §83.2 / 业务规则 §39）写**当前行动点**——本列的唯一写口：
     * NPC 落副本 {@code action_point}、玩家卡落实际卡 {@code action_point}
     * （玩家侧走 jdbc 单列 update，理由同 {@link #writeProfessionPoint}：同事务里其它数值列
     * 可能刚被 jdbc 写过，JPA merge 会用加载时刻的旧值覆盖它们）。
     *
     * <p>本批的调用点只有「初始化」与「每战役回合回满」——**没有任何扣减入口**，
     * 也不拦截任何动作（用户拍板「先把字段加上去，怎么消耗之后会再定」）。
     *
     * @param value 目标当前值（调用方一般传 {@link #refillActionPoint} 算出的上限）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void writeActionPoint(String campaignCharacterId, int value, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        writeActionPoint(card, value, now);
    }

    /**
     * 回满行动点：当前值 = **生效卡面**的行动点上限
     * （`floor(生效等级 / 10) + floor(生效职业等级 / 10) + 1`；NPC 取副本行、玩家卡取实际卡，
     * 无职业职业项按 0）。契约 §83.2 第 3 条：与体力 / 职业点**同一时点**回满。
     *
     * <p>本方法把「上限怎么算」与「落到哪张表」都收在镜像包里：调用方（拉卡 / 启用 /
     * 每战役回合推进）只调它一次，不自己算公式、不自己判 {@code character_kind}。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void refillActionPoint(String campaignCharacterId, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        writeActionPoint(card, actionPointCapOf(card), now);
    }

    /** 已持有生效卡面时的写实现（同一次调用已经 {@code requireCard} 过，不重复查询）。 */
    private void writeActionPoint(EffectiveCard card, int value, LocalDateTime now) {
        int safeValue = Math.max(0, value);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            card.snapshot().setActionPoint(safeValue);
            card.snapshot().setUpdatedAt(now);
            snapshotRepository.save(card.snapshot());
        } else {
            // 单列 update（同 writeProfessionPoint 的注：不用 JPA merge）
            jdbc.update("update public.t_character set action_point = ?, updated_at = ?"
                            + " where character_id = ?",
                    safeValue, now, card.characterId());
        }
    }

    /** 生效卡面的行动点上限（公式唯一实现在 {@code CharacterProgressService#actionPointCapOf}）。 */
    private int actionPointCapOf(EffectiveCard card) {
        return card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? characterProgressService.actionPointCapOf(card.snapshot().getLevel(),
                        card.snapshot().getProfessionId(), card.snapshot().getProfessionLevel())
                : characterProgressService.actionPointCapOf(card.actual().getLevel(),
                        card.actual().getProfessionId(), card.actual().getProfessionLevel());
    }

    /**
     * 经验到账：**只累加经验**（批次 84，契约 §81.1）、等级不变、不重算上限、不发放属性点
     * （NPC 落副本表；玩家走原 {@code CharacterProgressService#applyExperience} 唯一实现点）。
     *
     * <p>批次 84 起「经验到账即自动升级」**废止**：本方法与实际卡侧的 `applyExperience` 一样，
     * 只写 `exp` / `profession_exp`；升级改由 {@link #levelUp} 手动触发。
     * 副本侧**两轨都落副本列**：职业轨写副本 {@code profession_exp / profession_level}，
     * 与实际卡同一套「空值按 0」口径（批次 95 / 契约 §88.2；原按 1）；无职业时两个职业字段恒
     * {@code null}（与 {@code ProgressResult} 同形）。
     *
     * @return 两轨前后值（等级前后恒相同、升级级数恒 0；日志 / 回执用）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public SnapshotProgress applyExperience(String campaignCharacterId, int amount, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        if (card.kind() == EffectiveCard.Kind.ACTUAL) {
            // 玩家卡：原路径（唯一实现点），本方法不做任何复制
            return SnapshotProgress.actual(card.characterId());
        }
        CampaignCharacterSnapshotEntity row = card.snapshot();
        int expBefore = row.getExp() == null ? 0 : row.getExp();
        // （批次 95 / 契约 §88.2）等级空按 0（原按 1）。
        int levelBefore = row.getLevel() == null ? 0 : Math.max(0, row.getLevel());

        // 职业轨：无职业 → 两个字段一个都不动（契约 §45.2 第 2 条）
        String professionId = blankToNull(row.getProfessionId());
        Integer professionLevelBefore = professionId == null
                ? null : (row.getProfessionLevel() == null ? 0 : Math.max(0, row.getProfessionLevel()));

        if (amount <= 0) {
            // amount = 0 不写任何字段（连 updated_at 都不碰）
            return new SnapshotProgress(card.characterId(), expBefore, expBefore,
                    levelBefore, levelBefore, 0, professionLevelBefore, professionLevelBefore, 0);
        }

        int expAfter = (int) Math.min(Integer.MAX_VALUE, (long) expBefore + amount);
        row.setExp(expAfter);
        if (professionId != null) {
            int professionExpBefore = row.getProfessionExp() == null ? 0 : row.getProfessionExp();
            row.setProfessionExp(
                    (int) Math.min(Integer.MAX_VALUE, (long) professionExpBefore + amount));
        }
        // 批次 84：等级不动（NULL 也不写）、不重算上限、不发放属性点。
        row.setUpdatedAt(now);
        snapshotRepository.save(row);
        return new SnapshotProgress(card.characterId(), expBefore, expAfter,
                levelBefore, levelBefore, 0,
                professionLevelBefore, professionLevelBefore, professionId == null ? null : 0);
    }

    // ==================== 手动升级 / 属性点加点（副本侧，批次 84） ====================

    /**
     * 手动升级（**副本侧**，契约 §81.1）：只写 `T_CAMPAIGN_CHARACTER_SNAPSHOT`，实际 NPC 卡一字不动。
     *
     * <p>规则逐条镜像 {@code CharacterProgressService#levelUp}（实际卡侧是正本，本方法刻意不调用
     * 那个类——它绑定 JPA 实体 `T_CHARACTER`；改规则时两边要一起对）：
     * 每条**达门槛的轨各 +1 级**；角色轨升级发 5 点未分配属性点、重算三项上限（当前值不动；
     * 生命 / 精神按 §89 公式重算——批次 96，不写第二份公式）；
     * 职业轨升级不发点；两轨都不可升 → `40958`，一个字段都不写。
     *
     * <p>调用方（{@code CharacterGrowthService}）已按 {@link #requireCard} 分流：本方法只接受
     * **有启用副本的 NPC** 战役角色卡。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public CharacterGrowthModels.Change levelUp(String campaignCharacterId, LocalDateTime now) {
        CampaignCharacterSnapshotEntity row = requireSnapshotRow(campaignCharacterId);
        CharacterGrowthModels.State before = stateOf(row);

        String professionId = blankToNull(row.getProfessionId());
        boolean roleAvailable = nonNull(row.getExp())
                >= cumulativeRoleExpToNextLevel(before.level());
        boolean professionAvailable = false;
        if (professionId != null) {
            List<CurveRow> curve = professionCurveOf(professionId);
            if (!curve.isEmpty()) {
                professionAvailable = nonNull(row.getProfessionExp())
                        >= cumulativeProfessionExpToNextLevel(curve, before.professionLevel());
            }
        }
        if (!roleAvailable && !professionAvailable) {
            throw new BizException(ErrorCode.LEVEL_UP_NOT_AVAILABLE);
        }

        if (roleAvailable) {
            int levelAfter = before.level() + 1;
            row.setLevel(levelAfter);
            row.setAttrPoint(nonNull(row.getAttrPoint()) + ATTR_POINTS_PER_LEVEL);
            row.setMaxStamina(levelAfter * 2 + nonNull(row.getAgility()));
        }
        if (professionAvailable) {
            row.setProfessionLevel(before.professionLevel() + 1);
        }
        // （批次 96，契约 §89.2 第 7 条）：升级是上限公式的重算入口——两条上限列按**新**等级 /
        // 职业等级重算（公式唯一实现在 CharacterCapService）；当前值全部保持原样（不补满、不夹取）。
        recomputeSnapshotCaps(row);
        row.setUpdatedAt(now);
        snapshotRepository.save(row);
        return new CharacterGrowthModels.Change(before, stateOf(row));
    }

    /**
     * 属性点加点（**副本侧**，契约 §81.1）：规则逐条镜像
     * {@code CharacterProgressService#allocateAttributes}（五项未初始化 → `40000`；加后超
     * 「等级 × 10」→ `40000`（业务规则 §19.3）；点数不足 → `40959`；通过后属性 += 增量、
     * 点数 -= 合计、重算三项上限且当前值不动；生命 / 精神按 §89 公式，批次 96）。只写副本行，实际 NPC 卡不动。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public CharacterGrowthModels.Change allocateAttributes(String campaignCharacterId,
                                                           CharacterGrowthModels.AttributeDeltas deltas,
                                                           LocalDateTime now) {
        if (deltas == null || deltas.isEmpty()) {
            throw new IllegalArgumentException("属性增量必须至少一项（调用方必须先校验）");
        }
        CampaignCharacterSnapshotEntity row = requireSnapshotRow(campaignCharacterId);
        requireAttributesInitialized(row.getStrength(), row.getConstitution(),
                row.getSpiritAttr(), row.getAgility(), row.getCharm());

        CharacterGrowthModels.State before = stateOf(row);
        int attrCap = attrCapOf(before.level());
        int strengthAfter = addDelta(row.getStrength(), deltas.strength(), "力量", attrCap);
        int constitutionAfter = addDelta(row.getConstitution(), deltas.constitution(), "体质", attrCap);
        int spiritAfter = addDelta(row.getSpiritAttr(), deltas.spirit(), "精神", attrCap);
        int agilityAfter = addDelta(row.getAgility(), deltas.agility(), "敏捷", attrCap);
        int charmAfter = addDelta(row.getCharm(), deltas.charm(), "魅力", attrCap);

        long total = deltas.total();
        if (total > before.attrPoint()) {
            throw new BizException(ErrorCode.ATTRIBUTE_POINT_NOT_ENOUGH,
                    "未分配属性点不足：本次合计 " + total + " 点，当前只有 " + before.attrPoint() + " 点");
        }

        row.setStrength(strengthAfter);
        row.setConstitution(constitutionAfter);
        row.setSpiritAttr(spiritAfter);
        row.setAgility(agilityAfter);
        row.setCharm(charmAfter);
        row.setAttrPoint(before.attrPoint() - (int) total);
        // 加点联动：重算三项上限，当前值一律不动（业务规则 §4.2 / §37 R3）。
        // （批次 96，契约 §89.2 第 7 条）：生命 / 精神两条按 §89 公式用**新属性值**重算
        // （公式唯一实现在 CharacterCapService）；体力仍是等级 × 2 + 敏捷。
        row.setMaxStamina(before.level() * 2 + agilityAfter);
        recomputeSnapshotCaps(row);
        row.setUpdatedAt(now);
        snapshotRepository.save(row);
        return new CharacterGrowthModels.Change(before, stateOf(row));
    }

    /** 副本侧成长写方法的前提：这个战役角色卡必须是**有启用副本的 NPC**（已由调用方分流）。 */
    private CampaignCharacterSnapshotEntity requireSnapshotRow(String campaignCharacterId) {
        EffectiveCard card = requireCard(campaignCharacterId);
        if (card.kind() != EffectiveCard.Kind.SNAPSHOT) {
            throw new IllegalStateException(
                    "副本侧成长方法只接受 NPC 镜像卡（调用方必须先按 requireCard 分流）");
        }
        return card.snapshot();
    }

    /** 副本行的成长字段快照（回执 / 日志前后值；`professionLevel` 无职业时为 null；等级空按 0）。 */
    private static CharacterGrowthModels.State stateOf(CampaignCharacterSnapshotEntity row) {
        String professionId = blankToNull(row.getProfessionId());
        return new CharacterGrowthModels.State(
                row.getLevel() == null ? 0 : Math.max(0, row.getLevel()),
                professionId == null ? null
                        : (row.getProfessionLevel() == null ? 0 : Math.max(0, row.getProfessionLevel())),
                row.getExp(),
                row.getProfessionExp(),
                nonNull(row.getAttrPoint()),
                row.getStrength(), row.getConstitution(), row.getSpiritAttr(),
                row.getAgility(), row.getCharm(),
                row.getMaxHealth(), row.getMaxSpirit(), row.getMaxStamina());
    }

    /**
     * **按 §89 公式重算副本的生命 / 精神上限两列**（契约 §89.2 第 6 / 7 条）。
     *
     * <p>输入取**副本行**（体质 / 精神 / 等级 / 职业 / 职业等级 / raceId；空按 0），常驻三路修正用
     * **来源实际卡** `sourceCharacterId` 取（D95：天赋 EFFECTIVE / 已装配被动技能 / 已装备物品
     * 不镜像，仍读实际表）。公式唯一实现是 {@link CharacterCapService}，这里不写第二份。
     *
     * <p>（批次 100）多传一项 `professionId`：无职业时职业等级项按 0，与行动点上限同一判据
     * （独立验证 P3-2）。副本表本身有 `profession_id` 列，读它即可。
     *
     * <p>只写两列上限；当前值由调用方按各自口径处理（拉卡镜像的「空 / ≤0 → 满值」归一或
     * 升级 / 加点的「当前值不动」）。
     */
    private void recomputeSnapshotCaps(CampaignCharacterSnapshotEntity row) {
        CharacterCapService.Caps caps = characterCapService.capsOf(
                row.getConstitution(), row.getSpiritAttr(),
                row.getLevel(), row.getProfessionId(), row.getProfessionLevel(),
                row.getRaceId(), row.getSourceCharacterId());
        row.setMaxHealth(caps.maxHealthPoint());
        row.setMaxSpirit(caps.maxSpiritPoint());
    }

    /** 五项基础属性必须全部已初始化（与 {@code CharacterProgressService} 同一条口径）。 */
    private static void requireAttributesInitialized(Integer strength, Integer constitution,
                                                     Integer spirit, Integer agility, Integer charm) {
        if (strength == null || constitution == null || spirit == null
                || agility == null || charm == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "该角色卡没有数值，不能加点");
        }
    }

    /**
     * 加一项增量并做**上限**拦截（业务规则 §19.3：写基础属性超限一律 `40000`，不新增错误码）：
     * `加后 > 等级 × 10` → `40000`，message 点名上限与当前值。
     */
    private static int addDelta(Integer current, Integer delta, String label, int attrCap) {
        int base = current == null ? 0 : current;
        int deltaValue = delta == null ? 0 : delta;
        int after = base + deltaValue;
        if (after > attrCap) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "属性超过上限（等级 × 10 = " + attrCap + "）：" + label + " " + after + " > " + attrCap);
        }
        return after;
    }


    /**
     * 扣体力：NPC 扣副本 {@code stamina}、玩家扣实际卡。不足 → {@code false}（一行都不写）。
     * 上限沿用**镜像时刻**的 {@code max_stamina} 列（副本不重算常驻三路——那是实际卡的天赋 / 装备，
     * 镜像后与战役无关）。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public boolean deductStamina(String campaignCharacterId, int cost, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        Integer stored = card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getStamina() : card.actual().getStaminaPoint();
        // 上限：列上有值就用列（镜像 / 历史行可能显式写过），否则按 §4.2 公式推导
        // 等级 × 2 + 敏捷（空按 0）——与 CharacterStaminaStore 的兜底同向。
        Integer capColumn = card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getMaxStamina() : card.actual().getMaxStaminaPoint();
        int cap = capColumn != null ? capColumn : derivedStaminaCap(card);
        // 当前值空按 0（批次 95 / 契约 §88.2：不再「未初始化 = 满值」）。
        int current = stored == null ? 0 : stored;
        if (cost > current) {
            return false;
        }
        int after = current - cost;
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            card.snapshot().setStamina(after);
            card.snapshot().setMaxStamina(cap);
            card.snapshot().setUpdatedAt(now);
            snapshotRepository.save(card.snapshot());
        } else {
            // jdbc 两列 update（同 writeProfessionPoint 的注：不用 JPA merge）
            jdbc.update("update public.t_character set stamina_point = ?, max_stamina_point = ?,"
                            + " updated_at = ? where character_id = ?",
                    after, cap, now, card.characterId());
        }
        return true;
    }

    /** 体力上限推导：等级 × 2 + 敏捷（空按 0；与 §4.2 同一公式，批次 95 / 契约 §88.2）。 */
    private static int derivedStaminaCap(EffectiveCard card) {
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            int agility = card.snapshot().getAgility() == null ? 0 : card.snapshot().getAgility();
            return card.levelOrZero() * 2 + agility;
        }
        int agility = card.actual().getAgility() == null ? 0 : card.actual().getAgility();
        int level = card.actual().getLevel() == null ? 0 : Math.max(0, card.actual().getLevel());
        return level * 2 + agility;
    }

    /** 回满体力：当前值 = 上限（NPC 落副本；玩家落实际卡）。 */
    @Transactional(propagation = Propagation.REQUIRED)
    public void refillStamina(String campaignCharacterId, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            Integer capColumn = card.snapshot().getMaxStamina();
            int cap = capColumn != null ? capColumn : derivedStaminaCap(card);
            card.snapshot().setStamina(cap);
            card.snapshot().setMaxStamina(cap);
            card.snapshot().setUpdatedAt(now);
            snapshotRepository.save(card.snapshot());
        } else {
            Integer capColumn = card.actual().getMaxStaminaPoint();
            int cap = capColumn != null ? capColumn : derivedStaminaCap(card);
            // jdbc 两列 update（同 writeProfessionPoint 的注：不用 JPA merge）
            jdbc.update("update public.t_character set stamina_point = ?, max_stamina_point = ?,"
                            + " updated_at = ? where character_id = ?",
                    cap, cap, now, card.characterId());
        }
    }

    /**
     * 写职业点（回合回满用）：NPC 落副本、玩家落实际卡。
     *
     * ⚠️ 玩家侧**刻意走 jdbc 单列 update** 而不是 {@code saveActual}（JPA merge）：
     * 回合边界同事务里体力刚被 jdbc 写过，merge 托管实体会把体力字段**覆盖回加载时刻的旧值**
     * （同一次回合推进里 refill 在前、职业点在后，覆盖正好发生）——单列 update 只动本列，
     * 与 {@code CharacterStaminaStore}「数值列不在 JPA 实体上写」的既有纪律一致。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void writeProfessionPoint(String campaignCharacterId, int value, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            card.snapshot().setProfessionPointInternal(value);
            card.snapshot().setUpdatedAt(now);
            snapshotRepository.save(card.snapshot());
        } else {
            jdbc.update("update public.t_character set profession_point = ?, updated_at = ?"
                            + " where character_id = ?",
                    value, now, card.characterId());
        }
    }

    /**
     * （D95 双轨）读**生命值上限**：NPC 读副本 `max_health`、玩家读实际卡 `max_health_point`。
     * 物品治疗的「封顶」用它（与 {@link #healthOf} 同一分流点）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public Integer maxHealthOf(String campaignCharacterId) {
        EffectiveCard card = requireCard(campaignCharacterId);
        return card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getMaxHealth() : card.actual().getMaxHealthPoint();
    }

    /**
     * （D95 双轨）读**精神值上限**：NPC 读副本 `max_spirit`、玩家读实际卡 `max_spirit_point`。
     * 技能消耗的「按上限比例」用它（契约 §107），与 {@link #maxHealthOf} 同一分流点。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public Integer maxSpiritOf(String campaignCharacterId) {
        EffectiveCard card = requireCard(campaignCharacterId);
        return card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getMaxSpirit() : card.actual().getMaxSpiritPoint();
    }

    /**
     * （D95 双轨）读一类**点数**（`PROFESSION` / `SPIRIT` / `MIND`）：NPC 读副本、玩家读实际卡。
     *
     * 只有这三类经本方法——它们是「战役内会被扣 / 回满」的资源；基础五项属性不在此列
     * （属性在镜像时刻冻结，战役内没有改属性的入口）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public Integer pointOf(String campaignCharacterId, String pointKind) {
        EffectiveCard card = requireCard(campaignCharacterId);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            return switch (pointKind) {
                case POINT_PROFESSION -> card.snapshot().getProfessionPoint();
                case POINT_SPIRIT -> card.snapshot().getSpirit();
                case POINT_MIND -> card.snapshot().getMind();
                case POINT_STAMINA -> card.snapshot().getStamina();
                default -> throw new IllegalArgumentException("未知点数类型：" + pointKind);
            };
        }
        return switch (pointKind) {
            case POINT_PROFESSION -> card.actual().getProfessionPoint();
            case POINT_SPIRIT -> card.actual().getSpiritPoint();
            case POINT_MIND -> card.actual().getMindPoint();
            case POINT_STAMINA -> card.actual().getStaminaPoint();
            default -> throw new IllegalArgumentException("未知点数类型：" + pointKind);
        };
    }

    /**
     * （D95 双轨）写一类**点数**（§39.5 施放扣点）：NPC 落副本、玩家落实际卡（jdbc 单列 update）。
     *
     * <p>（批次 96，契约 §89.3）心灵点这一列同样走「增加封顶上限、扣减不低于 0」的唯一写法
     * （{@link #clampMindPoint}）；施放扣点走的是扣减分支，只保证不低于 0，不会因既有值
     * 高于（已降低的）上限而被回夹。
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public void writePoint(String campaignCharacterId, String pointKind, int value, LocalDateTime now) {
        EffectiveCard card = requireCard(campaignCharacterId);
        if (card.kind() == EffectiveCard.Kind.SNAPSHOT) {
            CampaignCharacterSnapshotEntity mirror = card.snapshot();
            switch (pointKind) {
                case POINT_PROFESSION -> mirror.setProfessionPointInternal(value);
                case POINT_SPIRIT -> mirror.setSpirit(value);
                case POINT_MIND -> mirror.setMind(clampMindPoint(value, mirror.getMind(), card));
                case POINT_STAMINA -> mirror.setStamina(value);
                default -> throw new IllegalArgumentException("未知点数类型：" + pointKind);
            }
            mirror.setUpdatedAt(now);
            snapshotRepository.save(mirror);
            return;
        }
        String column = switch (pointKind) {
            case POINT_PROFESSION -> "profession_point";
            case POINT_SPIRIT -> "spirit_point";
            case POINT_MIND -> "mind_point";
            case POINT_STAMINA -> "stamina_point";
            default -> throw new IllegalArgumentException("未知点数类型：" + pointKind);
        };
        // 心灵点：与副本路径同一封顶口径（增加封顶 / 扣减只保底 0）
        int stored = POINT_MIND.equals(pointKind)
                ? clampMindPoint(value, card.actual().getMindPoint(), card) : value;
        // 单列 update（同 writeProfessionPoint 的注：不用 JPA merge）
        jdbc.update("update public.t_character set " + column + " = ?, updated_at = ?"
                + " where character_id = ?", stored, now, card.characterId());
    }

    /**
     * （D95 双轨）这行战役角色**有没有启用的镜像行**——站位双轨的判据：
     * 有 → NPC，站位 / 数值按战役隔离；没有 → 玩家卡，全局规则不变。
     * 读侧 {@link CampaignSnapshotReader} 的同一份语义在写侧的轻量版（不抛 40956）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public boolean hasSnapshot(String campaignCharacterId) {
        if (campaignCharacterId == null) {
            return false;
        }
        CampaignCharacterSnapshotEntity snapshot =
                snapshotRepository.findByCampaignCharacterId(campaignCharacterId).orElse(null);
        return snapshot != null && SNAPSHOT_ENABLED.equals(snapshot.getStatus());
    }

    /**
     * （D95 双轨）按**实际角色卡 id** 判「这张卡在任一战役里有没有启用镜像」——
     * 位置旧端点（{@code PUT /characters/{id}/position}）只有 characterId、没有战役上下文，
     * 用它做「NPC 废除 40953」的分流判据。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public boolean hasSnapshotByCharacterId(String characterId) {
        if (characterId == null) {
            return false;
        }
        return snapshotRepository.existsBySourceCharacterIdAndStatus(characterId, SNAPSHOT_ENABLED);
    }

    /**
     * （D95 双轨）战前读「当前生命值」：NPC 读副本、玩家读实际卡；NULL 按 0 读
     * （与 {@code BattleService} 既有口径一致）。
     */
    @Transactional(readOnly = true, propagation = Propagation.SUPPORTS)
    public int healthOf(String campaignCharacterId) {
        EffectiveCard card = requireCard(campaignCharacterId);
        Integer health = card.kind() == EffectiveCard.Kind.SNAPSHOT
                ? card.snapshot().getHealth() : card.actual().getHealthPoint();
        // 历史负值按 0 读（批次 121：生命值不可为负数；旧数据由 LegacyHealthNormalizer 启动时折 0）。
        return health == null ? 0 : Math.max(0, health);
    }

    /**
     * （D95 双轨）镜像后禁止的同步 / 回写操作统一从这里拒：
     * 本批没有调用方（没有做「从实际刷新镜像」或「副本回写实际」的入口），
     * 但码与校验先落在唯一实现点，后续谁想做这件事只能先撞这里。
     */
    public void assertSnapshotImmutable() {
        throw new BizException(ErrorCode.SNAPSHOT_IMMUTABLE);
    }

    /** 角色轨累计门槛（与 {@code CharacterProgressService#cumulativeRoleExpToNextLevel} 同式）。 */
    private static long cumulativeRoleExpToNextLevel(int level) {
        try {
            return Math.multiplyExact(Math.multiplyExact(50L, level), (long) level + 1);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    /** 属性上限 = 等级 × 10（等级空按 0；与 {@code CharacterProgressService#attrCapOf} 同式，批次 95 / §88.2）。 */
    private static int attrCapOf(int level) {
        int levelValue = Math.max(0, level);
        return levelValue > Integer.MAX_VALUE / ATTR_CAP_PER_LEVEL
                ? Integer.MAX_VALUE : levelValue * ATTR_CAP_PER_LEVEL;
    }

    private static int nonNull(Integer value) {
        return value == null ? 0 : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** 副本侧一次到账的结果（玩家卡走原路径时除 {@code characterId} 外全部为 {@code null}）。 */
    public record SnapshotProgress(String characterId, Integer expBefore, Integer expAfter,
                                   Integer levelBefore, Integer levelAfter, Integer levelsGained,
                                   Integer professionLevelBefore, Integer professionLevelAfter,
                                   Integer professionLevelsGained) {

        static SnapshotProgress actual(String characterId) {
            return new SnapshotProgress(characterId, null, null, null, null, null, null, null, null);
        }
    }

    // ---------- 职业轨（副本侧）：与 CharacterProgressService 第 186–244 行同一套口径 ----------

    /** 读某职业的启用曲线（按等级升序；等级为空的行过滤掉）。 */
    private List<CurveRow> professionCurveOf(String professionId) {
        return jdbc.query(
                "select profession_level, required_exp from public.t_profession_level_exp"
                        + " where profession_id = ? and status = ? and profession_level is not null"
                        + " order by profession_level",
                (rs, rowNum) -> new CurveRow(
                        rs.getInt("profession_level"),
                        rs.getObject("required_exp", Integer.class)),
                professionId, PROFESSION_CURVE_STATUS_ENABLED);
    }

    /** 「升到 {@code level + 1} 级所需的累计经验」（职业轨）：逐行累加 1..level 的 `required_exp`。 */
    private static long cumulativeProfessionExpToNextLevel(List<CurveRow> curve, int level) {
        long total = 0;
        for (int current = 1; current <= level; current++) {
            Integer cost = professionCostToNextLevel(curve, current);
            if (cost == null) {
                return Long.MAX_VALUE;   // 曲线在某一级断了：等价于「无法再升」
            }
            total += cost;
        }
        return total;
    }

    /**
     * 「从 {@code level} 升到下一级」所需经验（曲线表口径，契约 §45.5 ③）：
     * 取 `profession_level ≤ level` 的最大行；没有（level 低于最小行）→ 最后一行；
     * 值缺失 / 非正 → {@code null}（无法继续升级，防死循环）。
     */
    private static Integer professionCostToNextLevel(List<CurveRow> curve, int level) {
        Integer cost = null;
        for (CurveRow row : curve) {
            if (row.level() <= level) {
                cost = row.requiredExp();
            } else {
                break;
            }
        }
        if (cost == null) {
            cost = curve.get(curve.size() - 1).requiredExp();
        }
        return cost != null && cost > 0 ? cost : null;
    }

    /** 曲线表的一行（只取判定要用的两列）。 */
    private record CurveRow(int level, Integer requiredExp) {
    }
}
