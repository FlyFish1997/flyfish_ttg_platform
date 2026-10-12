package com.flyfish.prd.position;

import com.flyfish.prd.building.MapBuildingCellEntity;
import com.flyfish.prd.building.MapBuildingCellRepository;
import com.flyfish.prd.building.MapBuildingEntity;
import com.flyfish.prd.building.MapBuildingRepository;
import com.flyfish.prd.building.MapBuildingStatuses;
import com.flyfish.prd.campaign.CampaignEntity;
import com.flyfish.prd.campaign.CampaignMemberEntity;
import com.flyfish.prd.campaign.CampaignMemberRepository;
import com.flyfish.prd.campaign.CampaignRepository;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.campaign.MemberStatuses;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapRepository;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.scenario.ChapterRepository;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 角色位置与「建筑内外行动」（契约 §12.4，应用层校验第 33 条）。
 *
 * # 核心概念：两个"建筑身份"
 *
 * 移动判定只需要两件事——**我现在在哪栋楼里**、**目标格属于哪栋楼**。两者都由一个帮手算出来，
 * 口径完全一致：
 *
 * - **建筑格** = 某栋状态为 {@link MapBuildingStatuses#INTACT}（完好）的落位**物化格**，
 *   且该物化格 `cellType != RUINS`；
 * - **出入口格** = 建筑格中 `is_entrance = 1` 的那些。
 *
 * 三条推论（都是规则原文的直接结果，不是额外发明的）：
 * 1. **`REMOVED`（已撤下）的落位不算建筑格**——规则说的是"完好落位"。撤下不动格子数据，
 *    所以只看格子本身是看不出来的，必须看落位状态；
 * 2. **`RUINS` 格不是建筑格**（规则 4）——整栋被摧毁后它的格子会全变 RUINS，于是"这栋楼"
 *    对移动规则整体消失，站在里面的人自然不再受限（"被摧毁就不受限"就是这个意思）；
 * 3. **"在建筑内"也是派生的**：光看 `map_building_id` 非空不够——那栋楼可能已经被摧毁/撤下，
 *    或者脚下那一格已经变废墟。派生的口径与目标格的判定同一套，所以不会自相矛盾。
 *
 * # 移动判定表（规则 1/2/3/5）
 *
 * | 当前 | 目标 | 结果 |
 * |---|---|---|
 * | 建筑外 | 建筑外 | 允许 |
 * | 建筑外 | **出入口格** | 允许，**进入**（规则 3） |
 * | 建筑外 | 非出入口的建筑格 | **40909**（规则 1） |
 * | 建筑内（A） | A 的任意建筑格 | 允许（规则 2） |
 * | 建筑内（A） | 建筑外 | 当前格是出入口 → 允许**离开**；否则 **40910**（规则 3） |
 * | 建筑内（A） | 另一栋 B 的格 | A、B 都站在出入口 → 允许（规则 5）；否则 **40911** |
 *
 * ⚠️ **40909 与 40911 在契约里原本是重叠的**（"建筑外 → 非出入口建筑格"同时违反规则 1 与规则 3）。
 * 这里按**错误码文案**做了唯一化分配：40909 给"还没进门就想踩进楼里"（文案正是这句），
 * 40911 留给"楼到楼没走两侧门口"这个规则 5 的反面——**已由 Lead 拍板并写入契约 §12.5**。
 *
 * # 权限与"能在哪些图上用"（批次 7 起，契约 §15）
 *
 * 本类只做两件事的判定，**玩法判定不掺进来**：
 *
 * 1. **谁能调**（§15.1）：**角色卡的归属方**——不再要求卡是 NPC（玩家卡同规则）。
 *    错误码照旧：读不可见（不存在 / **类别非法** / 不是我的）→ `40406`；写非卡主 → `40302`；
 * 2. **能在哪些图上调**（§15.2）：
 *    - 店家 / 管理员 → **自己的图**（`MapService.requireOwnedBy`，批次 4 的判法；管理员不特殊）；
 *    - **玩家** → 自己**在团**（`MemberStatuses.ACTIVE`）且战役**未结束**（`CampaignStatuses.OPEN`）
 *      的战役所挂剧本的章节下的地图（链路见 {@link #campaignChapterIdsOf}）。
 *
 * 两者任一不成立都是 **`40407`**（"图不存在 / 不是你的 / 不在你参战剧本下"对外同一个答案）。
 * ⚠️ §15.3：**玩法判定（`40909`–`40911`、进出建筑、废墟不受限）玩家与 NPC 完全同规则**，
 * 本批一个字都没改——判定表就在上面。
 *
 * # 不做什么
 *
 * - **不扣体力**（应用层校验第 27 条 = Q-67）：本类没有任何数值写入，实体上也没有那些列；
 * - **不判通行性**（`passable` / `move_cost`）：契约没有这条，本批不发明；
 * - **不判断"路径"**：接口是"目标坐标"，没有多步寻路，所以规则 4 的"穿过"只体现在
 *   "踩上去不触发规则"（见判定表）。
 */
@Service
public class PositionService {

    private final PositionRepository repository;
    private final CharacterService characterService;
    private final MapService mapService;
    /** 只为分派"店家 / 管理员"还是"玩家"（§15.2 的表格是按调用者类型分的）。 */
    private final UserRepository userRepository;
    private final MapRepository mapRepository;
    private final CampaignMemberRepository memberRepository;
    private final CampaignRepository campaignRepository;
    private final ChapterRepository chapterRepository;
    private final MapBuildingRepository placementRepository;
    private final MapBuildingCellRepository placementCellRepository;

    public PositionService(PositionRepository repository,
                           CharacterService characterService,
                           MapService mapService,
                           UserRepository userRepository,
                           MapRepository mapRepository,
                           CampaignMemberRepository memberRepository,
                           CampaignRepository campaignRepository,
                           ChapterRepository chapterRepository,
                           MapBuildingRepository placementRepository,
                           MapBuildingCellRepository placementCellRepository) {
        this.repository = repository;
        this.characterService = characterService;
        this.mapService = mapService;
        this.userRepository = userRepository;
        this.mapRepository = mapRepository;
        this.memberRepository = memberRepository;
        this.campaignRepository = campaignRepository;
        this.chapterRepository = chapterRepository;
        this.placementRepository = placementRepository;
        this.placementCellRepository = placementCellRepository;
    }

    // ---------- 查位置 ----------

    /**
     * 查某个角色在某张图上的位置。**没有位置记录 → 40410**（不是返回一个空壳）。
     *
     * 权限两道门，顺序有讲究：**先角色后地图**——否则"这个 mapId 存不存在"就能被
     * 一个不拥有任何角色卡的人探测到。
     */
    @Transactional(readOnly = true)
    public PositionDtos.PositionView view(String characterId, String viewerId, String mapId) {
        requireCardVisible(characterId, viewerId);   // 40406（§15.1：归属方即可，不限类别）
        MapEntity map = requireMap(mapId, viewerId);                 // 40407
        PositionEntity position = repository.findByCharacterIdAndMapId(characterId, mapId)
                .orElseThrow(() -> new BizException(ErrorCode.POSITION_NOT_FOUND));   // 40410
        return PositionDtos.PositionView.of(position, insideRef(position, map) != null);
    }

    // ---------- 放置 / 移动 ----------

    /**
     * 放置或移动。服务端按 8 条规则校验，并**自动判定进出建筑**（没有任何"进入/离开"入参）。
     *
     * 顺序：权限 → 地图 → 参数 → 规则。权限在最前面是刻意的：不该被参数错误盖过去
     * （与 {@code MapService.create} 同一条道理）。
     */
    @Transactional
    public PositionDtos.PositionView place(String characterId, String userId,
                                           String mapId, Integer rowNo, Integer colNo) {
        requireCardOwned(characterId, userId);   // 40406 / 40302（§15.1：归属方即可，不限类别）
        MapEntity map = requireMap(mapId, userId);              // 40407
        assertInBounds(map, rowNo, colNo);                      // 40000 / 40003

        PositionEntity position = repository.findByCharacterIdAndMapId(characterId, mapId).orElse(null);
        if (position == null) {
            position = new PositionEntity();
            position.setPositionId(UserService.newId());
            position.setCharacterId(characterId);
            position.setMapId(mapId);
            position.setCreatedAt(LocalDateTime.now());
        }

        PlacementRef current = insideRef(position, map);
        PlacementRef target = buildingRefAt(map, rowNo, colNo);
        applyRules(position, current, target);

        position.setRowNo(rowNo);
        position.setColNo(colNo);
        position.setStatus(PositionStatuses.ON_MAP);
        position.setUpdatedAt(LocalDateTime.now());

        return PositionDtos.PositionView.of(repository.save(position), position.getMapBuildingId() != null);
    }

    /**
     * 判定表本身。只改 `mapBuildingId` / `enteredAt` 两个字段——行列号与状态由调用方统一落。
     */
    private void applyRules(PositionEntity position, PlacementRef current, PlacementRef target) {
        if (current == null) {
            // ---- 现在在建筑外 ----
            if (target == null) {
                leaveBuildingFields(position);          // 建筑外 → 建筑外：允许
                return;
            }
            if (target.entrance()) {
                enterBuilding(position, target);        // 规则 3：从门口进去
                return;
            }
            // 规则 1：还没进门就想踩在建筑格上
            throw new BizException(ErrorCode.OUTSIDE_CANNOT_WALK_BUILDING,
                    "目标格属于一栋完好的建筑，而角色不在建筑内（要从出入口格进入）");
        }

        // ---- 现在在建筑内 ----
        if (target != null && target.placementId().equals(current.placementId())) {
            // 规则 2：同一栋楼里自由走
            position.setMapBuildingId(current.placementId());
            if (position.getEnteredAt() == null) {
                position.setEnteredAt(LocalDateTime.now());
            }
            return;
        }
        if (target == null) {
            if (current.entrance()) {
                leaveBuildingFields(position);          // 规则 3：从自己这栋的出入口走出去
                return;
            }
            throw new BizException(ErrorCode.INSIDE_CANNOT_LEAVE_BUILDING,
                    "角色在建筑内且不在出入口格上，不能直接走到建筑外");
        }
        // 规则 5：楼与楼之间——两边的门对着门才让走
        if (current.entrance() && target.entrance()) {
            enterBuilding(position, target);
            return;
        }
        throw new BizException(ErrorCode.MUST_USE_ENTRANCE,
                "从建筑内换到另一栋建筑，必须两边的出入口格都对得上");
    }

    private void enterBuilding(PositionEntity position, PlacementRef target) {
        position.setMapBuildingId(target.placementId());
        position.setEnteredAt(LocalDateTime.now());
    }

    private void leaveBuildingFields(PositionEntity position) {
        position.setMapBuildingId(null);
        position.setEnteredAt(null);
    }

    // ---------- 离场 ----------

    /**
     * 离场：`status → OFF_MAP`，**行保留**（约定 2）。
     *
     * ⚠️ 契约给的路径里**没有 mapId**，而位置是按 `(character, map)` 存的——一个角色可能在
     * 多张图上各有一行（卡是跨战役复用的全局资产）。所以这里：
     * - **不传 mapId**：把该角色的所有位置行都置为离场；
     * - **传了 mapId**（可选参数）：只处理那一行。
     * 这条语义（含可选 `mapId`）**已由 Lead 拍板并写入契约 §12.5**；契约给的路径本身没有变。
     *
     * 幂等：已经是 OFF_MAP 的行再离场一次照样成功（行还在，就不该给 404）。
     * 只有"这个角色在这张图上**根本没有行**"才是 40410。
     */
    @Transactional
    public List<PositionDtos.PositionView> leave(String characterId, String userId, String mapId) {
        requireCardOwned(characterId, userId);   // 40406 / 40302（§15.1：归属方即可，不限类别）

        List<PositionEntity> rows;
        if (mapId != null && !mapId.isBlank()) {
            requireMap(mapId, userId);                          // 40407
            rows = List.of(repository.findByCharacterIdAndMapId(characterId, mapId)
                    .orElseThrow(() -> new BizException(ErrorCode.POSITION_NOT_FOUND)));   // 40410
        } else {
            rows = repository.findByCharacterIdOrderByUpdatedAtDesc(characterId);
            if (rows.isEmpty()) {
                throw new BizException(ErrorCode.POSITION_NOT_FOUND);   // 40410
            }
        }

        LocalDateTime now = LocalDateTime.now();
        for (PositionEntity row : rows) {
            row.setStatus(PositionStatuses.OFF_MAP);
            // 离场之后"在建筑内"不成立 —— 列注释要求 map_building_id 非空时必须指向生效落位，
            // 所以这里一并清掉，避免留下"已离场却还在楼里"这种自相矛盾的行。
            row.setMapBuildingId(null);
            row.setEnteredAt(null);
            row.setUpdatedAt(now);
        }
        return rows.stream()
                .map(row -> PositionDtos.PositionView.of(row, false))
                .toList();
    }

    // ---------- 建筑身份 ----------

    /** 一个落位引用：哪栋楼 + 这一格是不是它的出入口。 */
    private record PlacementRef(String placementId, boolean entrance) {
    }

    /**
     * **我现在在哪栋楼里**：`map_building_id` 指向的落位必须仍然完好，且脚下这一格仍是它
     * 非废墟的物化格。任一条件不成立就返回 `null`（= 建筑外）。
     */
    private PlacementRef insideRef(PositionEntity position, MapEntity map) {
        if (!PositionStatuses.ON_MAP.equals(position.getStatus())) {
            return null;   // 已离场 = 不在这张图上，更谈不上在楼里
        }
        String placementId = position.getMapBuildingId();
        if (placementId == null || position.getRowNo() == null || position.getColNo() == null) {
            return null;
        }
        MapBuildingEntity placement = placementRepository.findById(placementId).orElse(null);
        if (placement == null
                || !map.getMapId().equals(placement.getMapId())
                || !MapBuildingStatuses.INTACT.equals(placement.getStatus())) {
            return null;
        }
        for (MapBuildingCellEntity cell : placementCellRepository
                .findByMapBuildingIdOrderByRowNoAscColNoAsc(placementId)) {
            if (position.getRowNo().equals(cell.getRowNo()) && position.getColNo().equals(cell.getColNo())) {
                // 脚下变废墟 → 按规则 4 不再算"在建筑内"
                return isBuildingCell(cell) ? new PlacementRef(placementId, isEntrance(cell)) : null;
            }
        }
        // 记录与物化格对不上（数据被外力改坏）：按"不在建筑内"处理——这是更宽松的一侧，
        // 不会把人锁死在一栋说不清的楼里。
        return null;
    }

    /**
     * **目标格属于哪栋楼**：完好落位的非废墟物化格；否则 `null`（= 普通地面/废墟）。
     *
     * ⚠️ 每次移动都会遍历该图上所有完好落位及其物化格。这是**已裁定的已知边界**
     * （契约 §12.5：本批不做索引优化；要根治需 building 模块提供"按坐标查物化格"）。
     * 将来优化就改这一处，**判定口径（INTACT + 非 RUINS）不要跟着动**。
     */
    private PlacementRef buildingRefAt(MapEntity map, int rowNo, int colNo) {
        // 同一格不会被两栋完好落位覆盖（落位有 40905 不重叠约束），所以命中即唯一
        for (MapBuildingEntity placement : placementRepository.findByMapIdOrderByCreatedAtAsc(map.getMapId())) {
            if (!MapBuildingStatuses.INTACT.equals(placement.getStatus())) {
                continue;
            }
            for (MapBuildingCellEntity cell : placementCellRepository
                    .findByMapBuildingIdOrderByRowNoAscColNoAsc(placement.getMapBuildingId())) {
                if (Integer.valueOf(rowNo).equals(cell.getRowNo())
                        && Integer.valueOf(colNo).equals(cell.getColNo())
                        && isBuildingCell(cell)) {
                    return new PlacementRef(placement.getMapBuildingId(), isEntrance(cell));
                }
            }
        }
        return null;
    }

    /** 规则 4：`RUINS` 的物化格**不算建筑格**。 */
    private boolean isBuildingCell(MapBuildingCellEntity cell) {
        return !MapCellTypes.RUINS.equals(cell.getCellType());
    }

    private boolean isEntrance(MapBuildingCellEntity cell) {
        return cell.getIsEntrance() != null && cell.getIsEntrance() == 1;
    }

    // ---------- 取卡（§15.1：归属方即可，不限卡类别）----------
    //
    // 两个入口都直接走 CharacterService 的 `*AnyKind`：**类别不再是门槛，但也不是不看**
    // （白名单 `NPC` / `PLAYER` 由那边一处判），**归属判定也只有那一份实现**——
    // 本模块因此不需要注入 CharacterRepository，也不该把同一行卡在一个请求里读两次。

    /** **读**入口：卡不存在 / 类别不在白名单 / 不是我的 → 40406（不可见即 404）。 */
    private void requireCardVisible(String characterId, String viewerId) {
        characterService.requireVisibleToAnyKind(characterId, viewerId);
    }

    /** **写**入口：卡不存在 / 类别不在白名单 → 40406；卡存在但不是调用者的 → 40302。 */
    private void requireCardOwned(String characterId, String userId) {
        characterService.requireOwnedByAnyKind(characterId, userId);
    }

    // ---------- 取图（§15.2：店家看自己的图，玩家看参战剧本下的图）----------

    /**
     * 取图并断言"这张图**对调用者可用**"（§15.2 的表格）：
     *
     * | 调用者 | 允许的图 |
     * |---|---|
     * | 店家 / 管理员 | **自己的图**（`MapService.requireOwnedBy`，批次 4 的判法） |
     * | **玩家** | 自己**在团**且战役**未结束**的战役所挂剧本的章节下的地图 |
     *
     * 分派按**库里的 `user_type`** 而不是令牌里的 claim：这里的答案决定"你能动哪张图"，
     * 用账号的权威值更稳（令牌只是登录那一刻的投影）。管理员落在店家一侧——§15.2 明确"管理员不特殊"。
     *
     * 三种否定（图不存在 / 不是我的 / 不在参战剧本下）**统一 40407**：不可见即 404。
     */
    private MapEntity requireMap(String mapId, String userId) {
        if (mapId == null || mapId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "mapId 必填");
        }
        if (isPlayer(userId)) {
            return requireCampaignMap(mapId, userId);
        }
        return mapService.requireOwnedBy(mapId, userId);
    }

    /**
     * 调用者是不是**玩家**——§15.2 那张表的分派依据。
     *
     * **账号查不到就按"不是玩家"处理**（落到店家那一侧 → 最终 40407），而不是让
     * `UserService.requireById` 的 40400 冒出去：这样"地图对外只有 40407 一种否定答案"这条
     * 不变式不会被捅破（与 {@code MapService} 处理"章节已经不在"时是同一个手法）。
     */
    private boolean isPlayer(String userId) {
        return userRepository.findById(userId)
                .map(user -> Roles.PLAYER.equals(user.getUserType()))
                .orElse(false);
    }

    /** 玩家：目标图必须落在"我在团且未结束"的战役所挂剧本的章节下，否则 40407。 */
    private MapEntity requireCampaignMap(String mapId, String userId) {
        MapEntity map = mapRepository.findById(mapId)
                .orElseThrow(() -> new BizException(ErrorCode.MAP_NOT_FOUND));
        if (campaignChapterIdsOf(userId).contains(map.getChapterId())) {
            return map;
        }
        throw new BizException(ErrorCode.MAP_NOT_FOUND);
    }

    /**
     * 我在团战役所挂剧本的**全部章节 id**——链路照 §15.2 原样：
     * `T_CAMPAIGN_MEMBER(在团)` → `T_CAMPAIGN.scenario_id`（且战役未结束）→ `T_CHAPTER.scenario_id`。
     *
     * 两个"算不算"的口径**都复用 campaign 包的常量**，不在本模块重新定义：
     * - 在团 = {@link MemberStatuses#ACTIVE}（与批次 6 的 D5b 同口径）；
     * - 未结束 = {@link CampaignStatuses#OPEN}（筹备中 / 进行中）——**已完结 / 已取消不授予图上权限**
     *   （保守取法），与 {@code CampaignService.listJoined} 的判法完全一致。
     */
    private Set<String> campaignChapterIdsOf(String userId) {
        List<String> campaignIds = memberRepository
                .findByUserIdAndStatusOrderByCreatedAtDesc(userId, MemberStatuses.ACTIVE).stream()
                .map(CampaignMemberEntity::getCampaignId)
                .distinct()
                .toList();
        if (campaignIds.isEmpty()) {
            return Set.of();
        }

        Set<String> chapterIds = new HashSet<>();
        for (CampaignEntity campaign : campaignRepository.findByCampaignIdIn(campaignIds)) {
            if (!CampaignStatuses.OPEN.contains(campaign.getStatus())) {
                continue;
            }
            chapterRepository.findByScenarioIdOrderByChapterNoAsc(campaign.getScenarioId())
                    .forEach(chapter -> chapterIds.add(chapter.getChapterId()));
        }
        return chapterIds;
    }

    // ---------- 参数校验 ----------

    /** 坐标必须落在 `0..n-1 / 0..m-1`；越界（含负数）→ 40003。 */
    private void assertInBounds(MapEntity map, Integer rowNo, Integer colNo) {
        if (rowNo == null || colNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "rowNo / colNo 必填");
        }
        int rowCount = map.getRowCount();
        int colCount = map.getColCount();
        if (rowNo < 0 || rowNo >= rowCount || colNo < 0 || colNo >= colCount) {
            throw new BizException(ErrorCode.CELL_COORD_OUT_OF_RANGE,
                    "坐标 (" + rowNo + "," + colNo + ") 超出地图范围 " + rowCount + "×" + colCount);
        }
    }
}
