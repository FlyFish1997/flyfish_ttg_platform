package com.flyfish.prd.map;

import com.flyfish.prd.building.MapBuildingCellEntity;
import com.flyfish.prd.building.MapBuildingCellRepository;
import com.flyfish.prd.building.MapBuildingEntity;
import com.flyfish.prd.building.MapBuildingRepository;
import com.flyfish.prd.building.MapBuildingStatuses;
import com.flyfish.prd.buff.BuffEntity;
import com.flyfish.prd.buff.BuffGroupGate;
import com.flyfish.prd.buff.BuffService;
import com.flyfish.prd.campaign.VisionService;
import com.flyfish.prd.campaignbuff.CampaignBuffDtos;
import com.flyfish.prd.campaignbuff.MapCellBuffEntity;
import com.flyfish.prd.campaignbuff.MapCellBuffRepository;
import com.flyfish.prd.campaignsnapshot.CampaignMapMirrorLookup;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterRepository;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.position.PositionEntity;
import com.flyfish.prd.position.PositionRepository;
import com.flyfish.prd.position.PositionStatuses;
import com.flyfish.prd.scenario.ChapterRepository;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 地图与格子。
 *
 * **归属口径**：地图的编辑权 = **章节的归属方**（构成剧本时看剧本创建者、独立章节看自己的
 * `creator_id`）——直接复用 {@link ChapterService#ownerOf}，不在这里再写一遍判定。
 * 本期地图**不对外开放**：只有归属方看得到，其他人一律 **404（40407）而不是 403**——
 * 403 等于承认"这东西存在"，而"地图存不存在"本身就不该告诉外人。
 *
 * 两处错误码刻意不同，别写混：
 * - **建图**时校验章节归属 → 走 `ChapterService.requireOwnedBy`，给 **40402 / 40302**（章节是主角）；
 * - **已存在的地图**做任何读写 → 不是我的给 **40407**（地图是主角）。
 *
 * 本类落地的口径（§6.2）：
 * - 建图一次性生成 n×m 行 {@code T_MAP_CELL}，默认值全部来自 {@link MapDefaults}；
 * - 尺寸 `1..200` 且 `n×m ≤ 40000`，越界 → 40005；
 * - 格子批量 upsert：按 `(map_id,row_no,col_no)` 存在则更新、不存在则建；坐标越界 → 40003；
 *   `passable` 只收 0/1、`move_cost ≥ 0`，否则 40000。
 *
 * 契约 §12 追加一条（§12.3 第一行）：**被建筑占用的格子不许普通写入**——
 * 坐标若落在该地图上「生效落位」的物化格上 → 整批 **40908**（这类格子只能走
 * 「逐格变废墟」或「恢复原状」两个动作，接口在 building 模块）。占用口径见
 * {@link #occupiedCoords}。
 *
 * ⚠️ **`T_ATTR_VALUE` 本期不开放接口**（Q-60 / Q-67）：地图与格子的战斗数值**没有写入口**，
 * 所以这里既没有属性实体、也没有属性读写——是"没做"，不是"忘了"。
 */
@Service
public class MapService {

    /** 挂在格上的持续回合区间（契约 §70.6：1..99，与 `T_BUFF.duration_rounds` 同一区间）。 */
    private static final int MIN_BUFF_DURATION_ROUNDS = 1;
    private static final int MAX_BUFF_DURATION_ROUNDS = 99;

    private final MapRepository mapRepository;
    private final MapCellRepository cellRepository;
    private final ChapterService chapterService;
    private final ChapterRepository chapterRepository;
    private final ScenarioRepository scenarioRepository;
    /**
     * 「格类型 → 默认体力消耗」的唯一读取入口（契约 §59）：建图 / 补建格子时
     * `move_cost` 的默认值来自它，不在本类里再写一份默认值表。
     */
    private final CellTypeStaminaService cellTypeStaminaService;

    /**
     * （契约 §70.6）：地图格增减益挂靠的模板行仓储 + 定义读取 + 组闸。
     *
     * 只注入 buff 包的**服务与组闸**（不注入它的实体 / 仓储）：一条增减益"存在吗 / 启用吗 /
     * 创建者是谁"的判定与读取只有 `buff` 包一份实现（契约 §70.5 末条），地图模块不复制。
     * 方向是 map → buff（buff 不依赖 map），不会成环。
     */
    private final MapCellBuffRepository mapCellBuffRepository;
    private final BuffService buffService;
    private final BuffGroupGate buffGroupGate;

    /**
     * 落位相关的两个仓储**跨包只读**：占用判定要问 building 模块「这格被谁占着」。
     *
     * 沿用本项目的既有做法——直接注入别的模块的仓储，而不为"读一下"再包一层服务
     * （{@code BookshelfService} 注入 {@code ScenarioRepository} 也是这个模式）。
     * 本类对这两个仓储**只调查询，一行都不写**：落位的物化/摧毁/撤下全部归 building 模块。
     */
    private final MapBuildingRepository mapBuildingRepository;
    private final MapBuildingCellRepository mapBuildingCellRepository;

    /**
     * （批次 74 / D94）图上角色读源：`T_CHARACTER_POSITION`（只调查询，一行不写）+
     * `T_CHARACTER`（取角色名）。沿用「跨包注入仓储只读」的既有做法——
     * 位置写判定只有 {@code PositionService} 一份实现，本类不复制任何规则。
     */
    private final PositionRepository positionRepository;
    private final CharacterRepository characterRepository;

    /**
     * （批次 158）删除地图要清理**战役探索记忆**（`T_CAMPAIGN_VISION_EXPLORED`）。
     * 这张表没有实体 / 仓储（读写一直是 {@code VisionService} 里的裸 SQL），所以按图删除也
     * 归它——表知识的唯一出口，地图模块不另写一份 SQL。方向 map → campaign 单向。
     */
    private final VisionService visionService;

    /**
     * （批次 159 / 契约 §149.4 / 业务规则 §90 R3）删除地图时判「这张图是否已被任一战役镜像」的
     * **只读**组件：命中 → 图上位置行保持原样（战役继续可玩）；未命中 → 维持批次 158 的离场清理。
     *
     * 做成 campaignsnapshot 包里的只读组件（只依赖 JdbcTemplate），而不是注入
     * {@code CampaignSnapshotManager}——后者承担数值双轨写入，且方向 campaignsnapshot → map
     * 已经存在，反着注入业务服务容易绕出 Spring bean 环。方向 map → campaignsnapshot 只对这一个
     * 无业务依赖的组件成立。
     */
    private final CampaignMapMirrorLookup campaignMapMirrorLookup;

    public MapService(MapRepository mapRepository,
                      MapCellRepository cellRepository,
                      ChapterService chapterService,
                      ChapterRepository chapterRepository,
                      ScenarioRepository scenarioRepository,
                      MapBuildingRepository mapBuildingRepository,
                      MapBuildingCellRepository mapBuildingCellRepository,
                      CellTypeStaminaService cellTypeStaminaService,
                      MapCellBuffRepository mapCellBuffRepository,
                      BuffService buffService,
                      BuffGroupGate buffGroupGate,
                      PositionRepository positionRepository,
                      CharacterRepository characterRepository,
                      VisionService visionService,
                      CampaignMapMirrorLookup campaignMapMirrorLookup) {
        this.mapRepository = mapRepository;
        this.cellRepository = cellRepository;
        this.chapterService = chapterService;
        this.chapterRepository = chapterRepository;
        this.scenarioRepository = scenarioRepository;
        this.mapBuildingRepository = mapBuildingRepository;
        this.mapBuildingCellRepository = mapBuildingCellRepository;
        this.cellTypeStaminaService = cellTypeStaminaService;
        this.mapCellBuffRepository = mapCellBuffRepository;
        this.buffService = buffService;
        this.buffGroupGate = buffGroupGate;
        this.positionRepository = positionRepository;
        this.characterRepository = characterRepository;
        this.visionService = visionService;
        this.campaignMapMirrorLookup = campaignMapMirrorLookup;
    }

    // ---------- 建图 ----------

    /**
     * 建图：校验章节归属 → 一章一张 → 尺寸 → 落库 + **一次性生成 n×m 个格子**。
     *
     * 顺序是有讲究的：先认领主角（章节），再判状态冲突（409），最后判参数（400）。
     * 这样"给别人的章节建图"永远给 40302，而不是因为尺寸写错先给 40005——
     * 权限判定不该被参数校验盖过去。
     */
    @Transactional
    public MapEntity create(String userId, String chapterId, String mapName,
                            Integer rowCount, Integer colCount, String mapType, String effectDesc) {
        // 40402 章节不存在 / 40302 不是该章节的归属方
        chapterService.requireOwnedBy(chapterId, userId);

        // 一章一张图：先查是给人话的错误码，唯一约束 uq_t_map_chapter 才是并发下的最终防线
        if (mapRepository.findByChapterId(chapterId).isPresent()) {
            throw new BizException(ErrorCode.CHAPTER_MAP_EXISTS);
        }

        assertDimensions(rowCount, colCount);
        assertTextWithinLimit(mapName, MapDefaults.MAX_NAME_LENGTH, "地图名");
        assertTextWithinLimit(mapType, MapDefaults.MAX_TYPE_LENGTH, "地图类型");
        assertTextWithinLimit(effectDesc, MapDefaults.MAX_EFFECT_DESC_LENGTH, "地图效果说明");

        LocalDateTime now = LocalDateTime.now();
        MapEntity map = new MapEntity();
        map.setMapId(UserService.newId());
        map.setChapterId(chapterId);
        map.setMapName(mapName);
        map.setRowCount(rowCount);
        map.setColCount(colCount);
        map.setMapType(mapType);
        map.setEffectDesc(effectDesc);
        map.setStatus(MapDefaults.MAP_STATUS);
        map.setCreatedAt(now);
        map.setUpdatedAt(now);

        try {
            // saveAndFlush：把唯一约束违例**当场**变成异常，好在下面翻成 40904，
            // 而不是等到事务提交时才炸出一句看不懂的 500
            mapRepository.saveAndFlush(map);
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(ErrorCode.CHAPTER_MAP_EXISTS);
        }

        // 「一次性生成 n×m 行」：一次 saveAll，不做逐格插入
        cellRepository.saveAll(generateCells(map.getMapId(), rowCount, colCount, now));
        return map;
    }

    /**
     * 生成整张图的默认格。默认值集中在 {@link MapDefaults}（类型 / 通行 / 状态），
     * **体力消耗**取该格类型在「格类型体力」基础数据里的值（契约 §59）。
     */
    private List<MapCellEntity> generateCells(String mapId, int rowCount, int colCount, LocalDateTime now) {
        List<MapCellEntity> cells = new ArrayList<>(rowCount * colCount);
        for (int rowNo = 0; rowNo < rowCount; rowNo++) {
            for (int colNo = 0; colNo < colCount; colNo++) {
                cells.add(defaultCell(mapId, rowNo, colNo, MapDefaults.CELL_TYPE, now));
            }
        }
        return cells;
    }

    /**
     * 一个默认格。批量 upsert 里"不存在则建"也走这里，保证两条路径的默认值只有一份。
     *
     * `cellType` 由调用方给：建图恒 {@link MapDefaults#CELL_TYPE}；批量 upsert 补建缺格时
     * 用**请求里的格类型**（没给才回默认类型）。`move_cost` 取该格类型的默认体力消耗。
     */
    private MapCellEntity defaultCell(String mapId, int rowNo, int colNo, String cellType, LocalDateTime now) {
        MapCellEntity cell = new MapCellEntity();
        cell.setMapCellId(UserService.newId());
        cell.setMapId(mapId);
        cell.setRowNo(rowNo);
        cell.setColNo(colNo);
        cell.setCellType(cellType);
        // 通行性默认值随类型走（WATER / OBSTACLE 不可通行，其余可通行）；
        // 逐格显式 passable 仍以请求体为准（upsertCells 的第二段覆盖）。
        cell.setPassable(MapCellTypes.defaultPassable(cellType));
        cell.setMoveCost(cellTypeStaminaService.costOf(cellType));
        cell.setStatus(MapDefaults.CELL_STATUS);
        cell.setCreatedAt(now);
        cell.setUpdatedAt(now);
        return cell;
    }

    // ---------- 读 ----------

    /**
     * 取出来并断言「当前用户是这张图的归属方」——**地图读写接口的统一入口**。
     *
     * 地图不存在、或存在但不是我的，**都给 40407**：两者对外应当是同一个答案，
     * 否则 404 与 403 的差别就成了一条"这个 mapId 存不存在"的探测通道。
     */
    @Transactional(readOnly = true)
    public MapEntity requireOwnedBy(String mapId, String userId) {
        MapEntity map = mapRepository.findById(mapId)
                .orElseThrow(() -> new BizException(ErrorCode.MAP_NOT_FOUND));
        if (!isOwnedBy(map, userId)) {
            throw new BizException(ErrorCode.MAP_NOT_FOUND);
        }
        return map;
    }

    /** 地图的归属看它的章节（构成剧本时看剧本创建者，独立章节看自己的 creator_id）。 */
    private boolean isOwnedBy(MapEntity map, String userId) {
        String ownerId = ownerOfMap(map);
        return ownerId != null && ownerId.equals(userId);
    }

    /**
     * **地图归属方的 `user_id`**（契约 §70.5）。
     *
     * 来源与 {@link #isOwnedBy} 完全相同（章节 → {@link ChapterService#ownerOf}），
     * 这里只是把「求归属方」与「比对某个人」拆成两步：增减益的组闸要的是**归属方是谁**
     * （拿他的 `group_id` 去比），而不是「是不是我」。契约 §70.5 明写「与
     * `MapService#isOwnedBy` 同一个来源，**不许**在这里另写一份」，所以两处共用本方法。
     *
     * **返回 `null` 的语义**（调用方必须按它处理，别当成"没有归属"）：章节行不存在、
     * 或章节的剧本已经不在了（数据被外力改坏）——两种情况归属**无从判定**。
     * `isOwnedBy` 因此对外一致地回答"看不到"（40407），而组闸那边
     * `BuffGroupGate#assertCellAttachable` 对 `mapOwnerId = null` 的口径是「按无组处理」，
     * 于是「归属方未知 + 增减益有归属」会判成不同组 —— 这是**保守**的方向：
     * 宁可拒绝一次挂靠，也不把别组的增减益挂到可能不属于自己的图上。
     * 走到 `null` 时 `requireOwnedBy` 已经先给了 40407，所以组闸实际见不到这个分支。
     */
    @Transactional(readOnly = true)
    public String ownerOfMap(String mapId) {
        return mapRepository.findById(mapId).map(this::ownerOfMap).orElse(null);
    }

    /** {@link #ownerOfMap(String)} 的实体版（组闸路径上已经取过实体，不再查一次）。 */
    @Transactional(readOnly = true)
    public String ownerOfMap(MapEntity map) {
        return chapterRepository.findById(map.getChapterId())
                .map(chapter -> {
                    try {
                        return chapterService.ownerOf(chapter);
                    } catch (BizException ex) {
                        // 章节的剧本已经不在了（数据被外力改坏）：归属无从判定 → null（见方法注释）
                        return null;
                    }
                })
                .orElse(null);
    }

    /**
     * 「我名下章节的地图」：先算我名下的章节（我建的剧本下的章节 ∪ 我建的独立章节），
     * 再按章节取地图。**不含格子**。
     *
     * 不用"把全表地图捞出来逐个判归属"的写法：那既慢又把别人的数据读进了内存。
     */
    @Transactional(readOnly = true)
    public List<MapEntity> listMine(String userId) {
        List<String> chapterIds = new ArrayList<>();

        for (ScenarioEntity scenario : scenarioRepository.findByCreatorIdOrderByCreatedAtDesc(userId)) {
            chapterRepository.findByScenarioIdOrderByChapterNoAsc(scenario.getScenarioId())
                    .forEach(chapter -> chapterIds.add(chapter.getChapterId()));
        }
        chapterRepository.findByScenarioIdIsNullAndCreatorIdOrderByUpdatedAtDesc(userId)
                .forEach(chapter -> chapterIds.add(chapter.getChapterId()));

        if (chapterIds.isEmpty()) {
            return List.of();
        }
        return mapRepository.findByChapterIdInOrderByCreatedAtDesc(chapterIds);
    }

    /** 整张图的格子，按行列升序。 */
    @Transactional(readOnly = true)
    public List<MapCellEntity> cellsOf(String mapId, String userId) {
        requireOwnedBy(mapId, userId);
        return cellRepository.findByMapIdOrderByRowNoAscColNoAsc(mapId);
    }

    // ---------- 删除地图（批次 158，用户口径：物理删除 + 自动清理级联）----------
    //
    // 「删除」就是**物理删除**：地图行没了，同一章节才能重新建图（`uq_t_map_chapter` 不再撞 40904）。
    // 级联只清**这张图自己的**数据；`T_CAMPAIGN_MAP_SNAPSHOT` / 快照格是**副本**，涉及 `source_map_id`
    // 只是溯源，一律不动（删模板不影响已建战役的副本，与增减益模板 / 实例同一条纪律）。
    // 唯一不删的是位置行：既有约定「离场不删行」，所以按**离场**处理（`OFF_MAP` + 坐标清空）。
    // （批次 159 / 契约 §149.4）例外：这张图**已被任一战役镜像**时，位置行保持原样（战役读镜像地图
    // 继续可玩）；是否镜像按 `T_CAMPAIGN_MAP_SNAPSHOT.source_map_id` 判定（CampaignMapMirrorLookup）。

    /**
     * 删除一张地图，并**按表逐张显式级联**（同一事务；本项目不用 JPA 关联，没有级联映射）。
     *
     * <p>顺序（每一步只依赖已成立的前一步，不依赖数据库约束——表之间**没有外键**）：
     * <ol>
     *   <li>`T_CHARACTER_POSITION`：本图的位置行 → **离场**（`OFF_MAP`，坐标 / 落位 / `enteredAt` 清空）；
     *       **不删行**（既有约定 2：离场不删行，"他来过这张图"的历史还留着）；
     *       **例外（批次 159 / 契约 §149.4 / 业务规则 §90 R3）**：该图已被任一战役镜像时，
     *       位置行**保持原样**（`ON_MAP`、坐标 / 落位 / `enteredAt` 都不清）——战役继续可玩；</li>
     *   <li>`T_MAP_BUILDING_CELL` → `T_MAP_BUILDING`：本图全部落位（完好 / 已摧毁 / 已撤下都算）与物化格；</li>
     *   <li>`T_MAP_CELL_BUFF`：本图的格增减益**模板行**（战役里的实例行是副本，不动）；</li>
     *   <li>`T_MAP_CELL`：本图的全部格子；</li>
     *   <li>`T_CAMPAIGN_VISION_EXPLORED`：本图的战役探索记忆；</li>
     *   <li>`T_MAP`：地图行本身。</li>
     * </ol>
     *
     * <p>权限与其它地图写口同一口径：玩家 40300 由控制器 `SHOP_OR_ADMIN` 兜住；不是这张图的归属方
     * → **40407**（与"不存在"同一个答案）。**删除没有"部分成功"**：判过归属之后总是成功，
     * 重复删除只是退化成"图已不存在"→ 40407（不新增错误码）。
     */
    @Transactional
    public void deleteMap(String mapId, String userId) {
        MapEntity map = requireOwnedBy(mapId, userId);                       // 40407
        LocalDateTime now = LocalDateTime.now();

        // 1) 位置行（约定 2）：默认按"离场"处理、不删行。
        // （批次 159 / 契约 §149.4 / 业务规则 §90 R3）**该图已被任一战役镜像时保持原样**：
        // 战役读镜像地图继续可玩；地图行 / 格子 / 落位仍物理删除，战役快照一行不动。
        // 判定只认 `T_CAMPAIGN_MAP_SNAPSHOT.source_map_id`（不新增错误码、不改快照）。
        if (!campaignMapMirrorLookup.isMapMirrored(mapId)) {
            List<PositionEntity> positions = positionRepository.findByMapId(mapId);
            for (PositionEntity position : positions) {
                position.setStatus(PositionStatuses.OFF_MAP);
                position.setRowNo(null);
                position.setColNo(null);
                position.setMapBuildingId(null);
                position.setEnteredAt(null);
                position.setUpdatedAt(now);
            }
            if (!positions.isEmpty()) {
                positionRepository.saveAll(positions);
            }
        }

        // 2) 落位与物化格：三种状态（完好 / 已摧毁 / 已撤下）全删，不做部分保留
        List<MapBuildingEntity> placements = mapBuildingRepository.findByMapIdOrderByCreatedAtAsc(mapId);
        for (MapBuildingEntity placement : placements) {
            mapBuildingCellRepository.deleteByMapBuildingId(placement.getMapBuildingId());
        }
        mapBuildingRepository.deleteAll(placements);

        // 3) 格增减益挂靠（模板行）
        mapCellBuffRepository.deleteByMapId(mapId);

        // 4) 地图格子
        cellRepository.deleteByMapId(mapId);

        // 5) 战役探索记忆（按战役隔离的历史视野，图没了就没有意义了）
        visionService.deleteExploredOfMap(mapId);

        // 6) 地图行本身
        mapRepository.delete(map);
    }

    // ---------- 改地图属性 ----------

    /**
     * 改名称 / 类型 / 效果说明。`null` = 不改；显式空白串 → 40000（而不是静默忽略，
     * 那会让调用方以为改成功了）。
     *
     * **尺寸不可改**：改尺寸要增删格子，而"删掉的格子上原来有落位建筑怎么办"没有口径。
     */
    @Transactional
    public MapEntity update(String mapId, String userId, String mapName, String mapType, String effectDesc) {
        MapEntity map = requireOwnedBy(mapId, userId);

        if (mapName != null) {
            assertNotBlank(mapName, "地图名");
            assertTextWithinLimit(mapName, MapDefaults.MAX_NAME_LENGTH, "地图名");
            map.setMapName(mapName);
        }
        if (mapType != null) {
            assertNotBlank(mapType, "地图类型");
            assertTextWithinLimit(mapType, MapDefaults.MAX_TYPE_LENGTH, "地图类型");
            map.setMapType(mapType);
        }
        if (effectDesc != null) {
            assertTextWithinLimit(effectDesc, MapDefaults.MAX_EFFECT_DESC_LENGTH, "地图效果说明");
            map.setEffectDesc(effectDesc);
        }

        map.setUpdatedAt(LocalDateTime.now());
        return map;
    }

    // ---------- 格子批量 upsert ----------

    /**
     * 批量 upsert 格子。
     *
     * 按 `(map_id, row_no, col_no)` 定位：**存在则更新、不存在则建**。
     * 正常流程下建图已经把 n×m 格铺满了，所以"不存在则建"是**兜底**——
     * 数据被别的手段改过（少了一行）时，这条路径保证接口仍然自洽。
     *
     * 返回值 = **本次处理的条数**（新建的也算）。响应体是 `{"updated": N}`。
     *
     * **全或无**：校验与写入刻意分成两段（{@link #assertCellEntry} 只判不写，第二段才落值）。
     * 任何一格不合法都在**尚未改动任何一格**时就整批拒绝，"先写一半再报错"在结构上不可能发生；
     * 事务回滚只是第二道保险。
     *
     * **被建筑占用的格子不许普通写入**（§12.3）：坐标落在生效落位的物化格上 → 整批 40908，
     * 这类格子只能走 building 模块的「逐格变废墟 / 恢复原状」。
     */
    @Transactional
    public int upsertCells(String mapId, String userId, List<MapDtos.CellUpsert> cells) {
        MapEntity map = requireOwnedBy(mapId, userId);
        if (cells.isEmpty()) {
            return 0;
        }
        int rowCount = map.getRowCount();
        int colCount = map.getColCount();

        // 生效落位占用的绝对坐标（完好 / 已摧毁；已撤下不算）。整批只需要算一次。
        Set<String> occupied = occupiedCoords(mapId);

        // ---- 第一段：整批校验，一格都不写 ----
        for (MapDtos.CellUpsert entry : cells) {
            assertCellEntry(entry, rowCount, colCount, occupied);
        }

        // ---- 第二段：落值 ----
        // 一次把整张图读进来定位，避免每条一次查询（N+1）；
        // 事务内取出的都是受管实体，改完由脏检查落库，只有新建的才需要 saveAll。
        Map<String, MapCellEntity> byCoord = new HashMap<>();
        for (MapCellEntity cell : cellRepository.findByMapIdOrderByRowNoAscColNoAsc(mapId)) {
            byCoord.put(coordKey(cell.getRowNo(), cell.getColNo()), cell);
        }

        List<MapCellEntity> created = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();

        for (MapDtos.CellUpsert entry : cells) {
            int rowNo = entry.rowNo();
            int colNo = entry.colNo();
            String key = coordKey(rowNo, colNo);

            MapCellEntity cell = byCoord.get(key);
            if (cell == null) {
                // 兜底补建：格类型没给就回默认类型；move_cost 仍以请求体为准（没给才用该类型的默认值）
                String cellType = entry.cellType() == null ? MapDefaults.CELL_TYPE : entry.cellType();
                cell = defaultCell(mapId, rowNo, colNo, cellType, now);
                byCoord.put(key, cell);
                created.add(cell);
            }

            if (entry.cellType() != null) {
                cell.setCellType(entry.cellType());
            }
            if (entry.passable() != null) {
                cell.setPassable(entry.passable());
            }
            if (entry.moveCost() != null) {
                cell.setMoveCost(entry.moveCost());
            }
            if (entry.effectDesc() != null) {
                cell.setEffectDesc(entry.effectDesc());
            }
            cell.setUpdatedAt(now);
        }

        if (!created.isEmpty()) {
            cellRepository.saveAll(created);
        }
        return cells.size();
    }

    /**
     * 一个格子的写入意图是否合法（**只判不写**）。
     *
     * 判定顺序：坐标（必填 → 越界 → 被占用）先于字段（passable → moveCost → cellType → 长度）。
     * 这是有意的：坐标是"这一格是谁的"，字段是"要把它改成什么"——连格子都指不明白时，
     * 报字段错误会把人引到错的方向。三条坐标错误码也各有分工：
     * 缺坐标 40000 / 越界 40003 / 被建筑占用 40908。
     */
    private void assertCellEntry(MapDtos.CellUpsert entry, int rowCount, int colCount, Set<String> occupied) {
        if (entry.rowNo() == null || entry.colNo() == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "格子的 rowNo / colNo 必填");
        }
        int rowNo = entry.rowNo();
        int colNo = entry.colNo();

        // 坐标必须落在 0..n-1 / 0..m-1
        if (rowNo < 0 || rowNo >= rowCount || colNo < 0 || colNo >= colCount) {
            throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                    "坐标 (" + rowNo + "," + colNo + ") 超出地图范围 "
                            + rowCount + "×" + colCount);
        }
        // 被生效落位物化的格子：只能逐格变废墟 / 恢复原状，普通写入整批拒绝
        if (occupied.contains(coordKey(rowNo, colNo))) {
            throw new BizException(ErrorCode.CELL_OCCUPIED_BY_BUILDING,
                    "坐标 (" + rowNo + "," + colNo + ") 被建筑占用，只能逐格变废墟或恢复原状");
        }
        if (entry.passable() != null && entry.passable() != 0 && entry.passable() != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "passable 只接受 0 或 1");
        }
        if (entry.moveCost() != null && entry.moveCost() < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "moveCost 不能为负");
        }
        // 显式给空白格类型是"字段非法"（漏传 null 才是"不改"）——避免调用方以为改成功了
        if (entry.cellType() != null && entry.cellType().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "cellType 不能为空串");
        }
        assertTextWithinLimit(entry.cellType(), MapDefaults.MAX_TYPE_LENGTH, "格子类型");
        assertTextWithinLimit(entry.effectDesc(), MapDefaults.MAX_EFFECT_DESC_LENGTH, "格子效果说明");
    }

    /**
     * 这张地图上**被生效落位占用的格子**（绝对坐标键集合）。
     *
     * 占用口径（§12.3，用户验收时定的）：
     * - **完好（INTACT）与已摧毁（DESTROYED）都算占用**——已摧毁的整栋虽已降级为废墟，
     *   格子仍然是"建筑的格子"，只能逐格恢复，不能被地图编辑顺手改掉；
     * - **已撤下（REMOVED）不算**——撤下就是让位、对地图零影响，地图底色该露出来就该露出来。
     *
     * 用**显式允许清单**而不是"非 REMOVED 即占用"：将来若多出别的落位状态，
     * "算不算占用"必须是一次显式决定，不能靠一个否定式顺手带上。
     *
     * 两步查询是刻意的：`T_MAP_BUILDING_CELL` 上**没有 map_id**（只有 map_building_id +
     * 绝对坐标），所以必须经 `T_MAP_BUILDING` 拿到这张图上的落位，再取它们的物化格。
     */
    private Set<String> occupiedCoords(String mapId) {
        Set<String> occupied = new HashSet<>();
        for (MapBuildingEntity placement : mapBuildingRepository.findByMapIdOrderByCreatedAtAsc(mapId)) {
            if (!isEffectivePlacement(placement.getStatus())) {
                continue;
            }
            for (MapBuildingCellEntity cell : mapBuildingCellRepository
                    .findByMapBuildingIdOrderByRowNoAscColNoAsc(placement.getMapBuildingId())) {
                occupied.add(coordKey(cell.getRowNo(), cell.getColNo()));
            }
        }
        return occupied;
    }

    private static boolean isEffectivePlacement(String status) {
        return MapBuildingStatuses.INTACT.equals(status) || MapBuildingStatuses.DESTROYED.equals(status);
    }

    private static String coordKey(Integer rowNo, Integer colNo) {
        return rowNo + ":" + colNo;
    }

    // ---------- 地图格增减益挂靠（契约 §70.6）----------
    //
    // 三件事都在这里而不是在 campaignbuff 包：它们是**地图编辑期**的写读口，
    // 权限/归属全部来自地图（`requireOwnedBy` → 40407），与增减益实例、战役无关。
    // 增减益定义的读与组闸都**调用** buff 包（`BuffService` / `BuffGroupGate`），不重写一份。

    // ---------- 图上角色（批次 74 / D94：地图编辑里放 / 移 NPC 的读侧） ----------
    //
    // 只有**一个只读端点**（`GET /api/maps/{mapId}/characters`，接口 248 → 249）：
    // 「放 / 移 / 离场」仍然走既有位置端点（`PUT /api/characters/{id}/position` 等），
    // 判定只有 PositionService 一份实现——本方法只回答「这张图上现在站着谁」。

    /**
     * 图上的角色标记（`status = ON_MAP` 的位置行 × 角色名）。
     *
     * 权限与其它地图读口同一张表：地图归属（`requireOwnedBy` → 40407）；玩家 40300 由控制器
     * 的 `SHOP_OR_ADMIN` 兜住。位置行指向的角色卡查不到（脏数据，无外键）→ 跳过该行，
     * 不让一条脏数据把整张图的标记读挂（与 {@link #listCellBuffs} 对挂靠脏行同一手法）。
     * 排序照位置仓储的返回顺序即可——画布按坐标索引，顺序无语义。
     */
    @Transactional(readOnly = true)
    public List<MapDtos.MapCharacterView> charactersOn(String mapId, String userId) {
        requireOwnedBy(mapId, userId);                                                  // 40407
        List<MapDtos.MapCharacterView> views = new ArrayList<>();
        for (PositionEntity row : positionRepository.findByMapId(mapId)) {
            if (!PositionStatuses.ON_MAP.equals(row.getStatus())) {
                continue;
            }
            CharacterEntity character = characterRepository.findById(row.getCharacterId()).orElse(null);
            if (character == null) {
                continue;
            }
            // （批次 172）立绘：与战役桌面同一份三态判定（CharacterPortraits），
            // 但地图编辑期没有「战役生效值」，按**角色卡自身**生命值 / 上限判状态。
            com.flyfish.prd.character.CharacterPortraits.State portraitState =
                    com.flyfish.prd.character.CharacterPortraits.stateOf(
                            character.getHealthPoint(), character.getMaxHealthPoint());
            // 种族名不在这里查（MapService 不依赖种族仓储）：`resolve` 在 NORMAL 且无自定义立绘时，
            // 传 null 会退回 `DefaultAssets.defaultPortraitUrl()` 的通用默认图，不会报错；
            // 自定义立绘与残血 / 死亡默认图都不受种族名影响。
            String portraitUrl = com.flyfish.prd.character.CharacterPortraits.resolve(
                    portraitState,
                    character.getPortraitUrl(),
                    character.getPortraitLowUrl(),
                    character.getPortraitDeadUrl(),
                    null,
                    character.getGender());
            views.add(new MapDtos.MapCharacterView(
                    character.getCharacterId(), character.getCharacterName(),
                    row.getRowNo(), row.getColNo(), row.getStatus(), portraitUrl));
        }
        return views;
    }

    /**
     * 该图全部格挂靠（契约 §70.6 第 1 行）。
     *
     * 排序口径「`row_no, col_no, created_at` 升序」：**坐标不在本表**（在 `T_MAP_CELL` 上），
     * 所以 SQL 排不出来——先按 `map_id` 取挂靠行，再从整张图的格子建 `map_cell_id → (row, col)` 映射，
     * 最后在服务层显式排序（不交给数据库方言，与全库其它列表同一纪律）。
     *
     * 挂靠行指向一张**已经不存在的格子**（脏数据，无外键）时排到最后而不是抛错：
     * 一条历史脏行不该让整张列表读不出来。
     */
    @Transactional(readOnly = true)
    public List<CampaignBuffDtos.MapCellBuffView> listCellBuffs(String mapId, String userId) {
        requireOwnedBy(mapId, userId);                                                  // 40407
        List<MapCellBuffEntity> rows = mapCellBuffRepository.findByMapId(mapId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, MapCellEntity> cells = new HashMap<>();
        for (MapCellEntity cell : cellRepository.findByMapIdOrderByRowNoAscColNoAsc(mapId)) {
            cells.put(cell.getMapCellId(), cell);
        }

        List<MapCellBuffEntity> sorted = new ArrayList<>(rows);
        sorted.sort(Comparator
                .comparingInt((MapCellBuffEntity row) -> rowNoOf(cells.get(row.getMapCellId()), Integer.MAX_VALUE))
                .thenComparingInt(row -> colNoOf(cells.get(row.getMapCellId()), Integer.MAX_VALUE))
                .thenComparing(row -> row.getCreatedAt() == null ? LocalDateTime.MIN : row.getCreatedAt())
                .thenComparing(MapCellBuffEntity::getMapCellBuffId));

        List<CampaignBuffDtos.MapCellBuffView> views = new ArrayList<>(sorted.size());
        // 定义按 id 缓存：同一格 / 相邻格常挂同一个增减益，逐行查会变成 N+1。
        // 用 `findOrNull`（**不过滤可见范围、不判状态**）：已挂着的行即使定义停用也要显示得出来
        // （契约 §70.4 第 6 条：已存在的行照原回合数走完）。
        Map<String, BuffEntity> buffs = new HashMap<>();
        for (MapCellBuffEntity row : sorted) {
            MapCellEntity cell = cells.get(row.getMapCellId());
            BuffEntity buff = row.getBuffId() == null ? null
                    : buffs.computeIfAbsent(row.getBuffId(), buffService::findOrNull);
            views.add(new CampaignBuffDtos.MapCellBuffView(
                    row.getMapCellBuffId(), row.getMapId(), row.getMapCellId(),
                    rowNoOf(cell, null), colNoOf(cell, null),
                    row.getBuffId(),
                    buff == null ? null : buff.getBuffName(),
                    buff == null ? null : buff.getBuffCategory(),
                    row.getDurationRounds(),
                    buff == null ? null : buff.getStatus(),
                    row.getCreatedAt(), row.getUpdatedAt()));
        }
        return views;
    }

    /**
     * **upsert 挂靠**（契约 §70.6 第 2 行）：存在则只改持续回合，不存在则新建。
     *
     * 判序**就是优先级**（契约 §70.6 明写，改顺序会让前端提示与测试一起偏）：
     * 地图归属（`40407`）→ 格子属于该图（`40407`）→ 增减益存在（`40432`）→
     * 增减益启用（`40000`）→ **组闸（`40311`）** → `durationRounds` 1..99（`40000`）。
     *
     * 组闸放在「参数校验」之前是刻意的：一条别组的增减益**根本不能挂**，
     * 这时候先抱怨"回合数写错了"会把人引到错的方向（先认领对象、再判参数，与建图同一手法）。
     *
     * `durationRounds` 缺省取 `T_BUFF.duration_rounds`（定义值，历史行为空时按 1 读）。
     */
    @Transactional
    public CampaignBuffDtos.MapCellBuffView attachCellBuff(String mapId, String mapCellId, String buffId,
                                                           String userId,
                                                           CampaignBuffDtos.AttachCellBuffRequest request) {
        MapEntity map = requireOwnedBy(mapId, userId);                                  // 40407
        MapCellEntity cell = requireCellOfMap(mapId, mapCellId);                        // 40407
        BuffEntity buff = buffService.requireEnabled(buffId);                           // 40432 / 40000
        // 组闸：增减益创建者必须与**地图归属方**同组（应用层校验第 85 条，唯一实现在 buff 包）
        buffGroupGate.assertCellAttachable(buff.getCreatorId(), ownerOfMap(map));       // 40311
        Integer requested = request == null ? null : request.durationRounds();
        int durationRounds = resolveCellBuffDuration(requested, buff);                  // 40000

        LocalDateTime now = LocalDateTime.now();
        Optional<MapCellBuffEntity> existing =
                mapCellBuffRepository.findByMapCellIdAndBuffId(cell.getMapCellId(), buffId);
        MapCellBuffEntity row;
        if (existing.isPresent()) {
            row = existing.get();
            row.setDurationRounds(durationRounds);      // 重复挂靠 = 刷新持续回合（业务规则 §28 R4）
            row.setUpdatedAt(now);
        } else {
            row = MapCellBuffEntity.create(UserService.newId(), cell.getMapCellId(), mapId,
                    buffId, durationRounds, now);
        }
        mapCellBuffRepository.saveAndFlush(row);
        // 回显复用列表的装配（12 项派生字段只定义一次）
        MapCellEntity cellOfRow = cellRepository.findById(row.getMapCellId()).orElse(null);
        BuffEntity saved = buffService.findOrNull(row.getBuffId());
        return new CampaignBuffDtos.MapCellBuffView(
                row.getMapCellBuffId(), row.getMapId(), row.getMapCellId(),
                rowNoOf(cellOfRow, null), colNoOf(cellOfRow, null),
                row.getBuffId(),
                saved == null ? null : saved.getBuffName(),
                saved == null ? null : saved.getBuffCategory(),
                row.getDurationRounds(),
                saved == null ? null : saved.getStatus(),
                row.getCreatedAt(), row.getUpdatedAt());
    }

    /**
     * **取消挂靠**（契约 §70.6 第 3 行）：物理删除模板行。
     *
     * 判序只到「格子属于该图」为止——不再判增减益存不存在 / 启用 / 组闸：
     * 取消一个已经停用的增减益挂靠**必须能成功**，否则定义一停用，
     * 那条挂靠就永远删不掉了（§70.6 的幂等语义是"以这张图这个格子为准"）。
     *
     * 对不存在的挂靠行**幂等成功**（不新增错误码）：前端「取消挂靠」重复点不该报错。
     */
    @Transactional
    public void removeCellBuff(String mapId, String mapCellId, String buffId, String userId) {
        requireOwnedBy(mapId, userId);                                                  // 40407
        MapCellEntity cell = requireCellOfMap(mapId, mapCellId);                        // 40407
        mapCellBuffRepository.deleteByMapCellIdAndBuffId(cell.getMapCellId(), buffId);   // 幂等
    }

    /**
     * 格子必须属于这张图，否则 **40407**（与"地图不是我的"同一个码）。
     *
     * 为什么不是 40003 / 40400：对调用方而言「这张图上没有这个格子」与「没有这张图」
     * 是同一类答案——他要的东西不在这儿。给不同的码反而成了一条"某个 mapCellId 存不存在"的探测通道。
     */
    private MapCellEntity requireCellOfMap(String mapId, String mapCellId) {
        if (mapCellId == null || mapCellId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "mapCellId 必填");
        }
        return cellRepository.findById(mapCellId)
                .filter(cell -> mapId.equals(cell.getMapId()))
                .orElseThrow(() -> new BizException(ErrorCode.MAP_NOT_FOUND));
    }

    /**
     * 挂在格上的持续回合：缺省取定义值（历史行为空按 1 读），给值必须 1..99 —— 否则 `40000`。
     *
     * 定义值也要过一遍区间：定义层已校验，但历史行的 `NULL` 拿来做持续回合会让
     * 物化出来的实例行一建出来就"到期"（业务规则 §28 R6 会当场删掉它）。
     */
    private int resolveCellBuffDuration(Integer requested, BuffEntity buff) {
        if (requested == null) {
            Integer defined = buff.getDurationRounds();
            return defined == null ? MIN_BUFF_DURATION_ROUNDS
                    : Math.max(MIN_BUFF_DURATION_ROUNDS, Math.min(MAX_BUFF_DURATION_ROUNDS, defined));
        }
        if (requested < MIN_BUFF_DURATION_ROUNDS || requested > MAX_BUFF_DURATION_ROUNDS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "durationRounds 必须在 " + MIN_BUFF_DURATION_ROUNDS + " ~ " + MAX_BUFF_DURATION_ROUNDS + " 之间");
        }
        return requested;
    }

    private static int rowNoOf(MapCellEntity cell, Integer fallback) {
        return cell == null || cell.getRowNo() == null ? (fallback == null ? 0 : fallback) : cell.getRowNo();
    }

    private static int colNoOf(MapCellEntity cell, Integer fallback) {
        return cell == null || cell.getColNo() == null ? (fallback == null ? 0 : fallback) : cell.getColNo();
    }

    // ---------- 校验 ----------

    /** 尺寸 `1..200` 且 `n×m ≤ 40000`；任何越界都归 40005（尺寸问题的统一出口）。 */
    private void assertDimensions(Integer rowCount, Integer colCount) {
        if (rowCount == null || colCount == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "行数与列数必填");
        }
        if (rowCount < MapDefaults.MIN_DIMENSION || rowCount > MapDefaults.MAX_DIMENSION
                || colCount < MapDefaults.MIN_DIMENSION || colCount > MapDefaults.MAX_DIMENSION) {
            throw new BizException(ErrorCode.MAP_TOO_LARGE,
                    "行数与列数必须在 " + MapDefaults.MIN_DIMENSION + ".." + MapDefaults.MAX_DIMENSION + " 之间");
        }
        // 先转 long 再乘：虽然是 Integer 相乘不会溢出，但"尺寸相乘"这个动作本身就该防溢出
        if ((long) rowCount * colCount > MapDefaults.MAX_CELLS) {
            throw new BizException(ErrorCode.MAP_TOO_LARGE,
                    "格子总数不能超过 " + MapDefaults.MAX_CELLS + "，当前 " + ((long) rowCount * colCount));
        }
    }

    private void assertNotBlank(String value, String field) {
        if (value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + "不能为空");
        }
    }

    /**
     * 文本长度上限。
     *
     * **数据库那一层才是真防线**（列长度），这里判一次是为了给 40000 而不是让 H2 抛出
     * 一句 500——与章节正文长度校验同一条道理。
     */
    private void assertTextWithinLimit(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    field + "最长 " + max + " 字，当前 " + value.length() + " 字");
        }
    }
}
