package com.flyfish.prd.position;

import com.flyfish.prd.ai.AiPendingGuard;
import com.flyfish.prd.building.BuildingEntity;
import com.flyfish.prd.building.BuildingRepository;
import com.flyfish.prd.building.BuildingEntranceRules;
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
import com.flyfish.prd.map.MapCellRepository;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.map.MapDefaults;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapRepository;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.scenario.ChapterEntity;
import com.flyfish.prd.scenario.ChapterRepository;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioRepository;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 角色位置与「建筑内外行动」（契约 §12.4，应用层校验第 33 条）。
 * 契约 §16 起同一个端点上追加「按格扣体力 / 通行性 / 同格占位唯一」（契约 §16.4，
 * 应用层校验第 27、35、37 条）——见下面的「（契约 §16）追加的三道关」。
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
 * # 权限与"能在哪些图上用"（契约 §15 起，契约 §15）
 *
 * 本类只做两件事的判定，**玩法判定不掺进来**：
 *
 * 1. **谁能调**（§15.1）：**角色卡的归属方**——不再要求卡是 NPC（玩家卡同规则）。
 *    错误码照旧：读不可见（不存在 / **类别非法** / 不是我的）→ `40406`；写非卡主 → `40302`；
 * 2. **能在哪些图上调**（§15.2）：
 *    - 店家 / 管理员 → **自己的图**（`MapService.requireOwnedBy`，契约 §12 的判法；管理员不特殊）；
 *    - **玩家** → 自己**在团**（`MemberStatuses.ACTIVE`）且战役**未结束**（`CampaignStatuses.OPEN`）
 *      的战役所挂剧本的章节下的地图（链路见 {@link #campaignChapterIdsOf}）。
 *
 * 两者任一不成立都是 **`40407`**（"图不存在 / 不是你的 / 不在你参战剧本下"对外同一个答案）。
 * ⚠️ §15.3：**玩法判定的其余部分（通行性 / 同格 / 废墟不受限）玩家与 NPC 完全同规则**。
 * **（批次 158）出入口校验（`40909` / `40910` / `40911`）已从本类的位置端点移除**：
 * 地图编辑的「放 / 移」不存在"怎么走进去"这回事，只如实记录站进去后的建筑归属；
 * 该判定保留在**战役层 `MOVE`** 与**新角色落位**（{@link #placeForCampaignWithoutStamina}）上。
 *
 * # 不做什么
 *
 * - **不判断"路径"**：接口是"目标坐标"，没有多步寻路，所以规则 4 的"穿过"只体现在
 *   "踩上去不触发规则"（见判定表）；
 * - **不回满体力**：「回满」只在**战役回合推进**时发生
 *   （{@code BattleService#advanceCampaignRound}，回合是战役层的统一机制、不区分战斗与非战斗），
 *   本类**一行回满代码都没有**；
 * - **（批次 158，用户 2026-12-08 口径）本类的位置端点不再扣体力**：{@link #place} 是
 *   **地图编辑的「放 / 移」动线**，按格扣体力（`40915`）已收归战役层 `MOVE`
 *   （{@code MovementManager} / {@code CharacterStaminaStore}）；体力两列在本类只剩**读出**；
 * - **不做「例外失效后的同格排斥」结算**：例外只能由物品 / 技能 / 天赋声明，那三个模块本批
 *   不做，所以排斥（默认按敏捷顺序分配邻格 / 由店家指定）**本批不产出**——`40914` 先定义、
 *   暂不产出（§16.5、表设计总览第 36 条）。本类只做"同格已有别人 → 拒绝"这一半：
 *   **拒绝时必须报错，不得静默丢人**。
 *
 * # 契约 §16 追加的三道关（§16.4，落在同一个端点上）
 *
 * | 关 | 判什么 | 错误码 |
 * |---|---|---|
 * | ① 通行性 | 目标格这一格的 `passable` 必须是 1 | `40009` |
 * | ② 同格唯一 | 同一张图上 `ON_MAP` 且坐标相同的**别的**角色 | `40913` |
 * | ③ 体力 | （批次 158 起**本端点不判、不扣**；按格扣体力只在战役层 `MOVE`） | `40915`（战役层） |
 *
 * 顺序是 ① → ② → ③（坐标越界 `40003` 在 ① 之前）：与 §16.2 里 `MOVE` 行动的字段说明
 * 逐字一致（"越界 → `40003`；`passable = 0` → `40009`；已被别的角色占着 → `40913`；
 * 体力不足 → `40915`"）。三条都通过之后才轮到既有的建筑内外判定（`40909` / `40910` / `40911`）。
 *
 * ⚠️ **「不算建筑格」与「能不能走」是两件事，刻意分开判**（§16.4 的最后一句话）：
 * - 建筑身份 = {@link #buildingRefAt}，只看 `INTACT` 落位的**非 RUINS** 物化格；
 * - 能不能走 = {@link #cellTraitsAt}，只看这一格的 `passable`，**一行都不看 `cellType`**。
 *
 * 于是"废墟格"自然落在两件事之间：它不再是建筑格（进出限制失效），但可不可走仍由它自己的
 * `passable` 决定（`ruin` 缺省写 0 = 不可通行，F1）。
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
    /** 地图地形（普通格）——（契约 §16）起移动要读它的 `passable` / `move_cost`。 */
    private final MapCellRepository cellRepository;
    /** 角色体力（`T_CHARACTER` 的两个数值列），见 {@link CharacterStaminaStore}。 */
    private final CharacterStaminaStore staminaStore;
    /**
     * 契约 §33（D16）只读面板要显示建筑名：落位只存 `building_id`，名称在 `T_BUILDING`。
     * 与 `MapService` 注入 building 模块仓储同一条做法——**只读，不写**。
     */
    private final BuildingRepository buildingRepository;
    /** （契约 §33）：可选地图列表要显示剧本名（玩家视角的图来自战役所挂剧本）。 */
    private final ScenarioRepository scenarioRepository;
    /**
     * （契约 §47.2）：**待审窗口闸门**——位置写接口会改变在团角色的现场状态，
     * 所以与战斗行动同一口径，先过 {@code AiPendingGuard}。只调用，不改 ai 包。
     */
    private final AiPendingGuard aiPendingGuard;
    /**
     * （D95 双轨）：镜像语义出口——位置判定用它区分「NPC（有镜像）/ 玩家（无镜像）」。
     * 只调用，不改镜像包；依赖方向 position → campaignsnapshot 单向，无回边。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;
    /**
     * （D162，契约 §132）：固定物建筑「不受地图格通行属性影响」，死亡后别人可以通行它所占的格。
     * 只调用，不改 fixedbuilding 包。
     */
    private final com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport;

    public PositionService(PositionRepository repository,
                           CharacterService characterService,
                           MapService mapService,
                           UserRepository userRepository,
                           MapRepository mapRepository,
                           CampaignMemberRepository memberRepository,
                           CampaignRepository campaignRepository,
                           ChapterRepository chapterRepository,
                           MapBuildingRepository placementRepository,
                           MapBuildingCellRepository placementCellRepository,
                           MapCellRepository cellRepository,
                           CharacterStaminaStore staminaStore,
                           BuildingRepository buildingRepository,
                           ScenarioRepository scenarioRepository,
                           AiPendingGuard aiPendingGuard,
                           com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager,
                           com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport) {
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
        this.cellRepository = cellRepository;
        this.staminaStore = staminaStore;
        this.buildingRepository = buildingRepository;
        this.scenarioRepository = scenarioRepository;
        this.aiPendingGuard = aiPendingGuard;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.fixedBuildingSupport = fixedBuildingSupport;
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
        return viewOf(position, insideRef(position, map) != null);
    }

    // ---------- 放置 / 移动 ----------

    /**
     * 放置或移动（**地图编辑的「放 / 移」动线**：放 NPC / 点邻格移动）。服务端按既有规则校验
     * （**不含建筑出入口那三条**），并**自动判定落位后的建筑归属**（没有任何"进入/离开"入参）。
     *
     * 顺序：权限 → 地图 → **待审闸门（契约 §47.2）** → 参数 → **两道关
     * （通行性 / 同格唯一）** → 建筑归属落值（只写 `mapBuildingId` / `enteredAt`，不判能不能这样进出）。
     * 权限在最前面是刻意的：不该被参数错误盖过去（与 {@code MapService.create} 同一条道理）；
     * 闸门也放在**归属 / 权限之后、其余业务校验之前**（§47.2 第 3 条），这样「不是你的卡」不会被
     * `40942` 掩盖。
     *
     * **（批次 158，用户 2026-12-08 口径）本入口不按格扣体力、也不校验建筑出入口**：
     * 地图编辑里的「放 / 移」是排版动作，不是角色「走进」这一格——
     * ① 体力 0 也能放位，放完体力不变，不再产出 `40915`；
     * ② **直接放进建筑内非入口格 / 直接从建筑内放到建筑外都允许**，不再产出
     *   `40909` / `40910` / `40911`。
     * 但**建筑归属仍然如实落库**：目标格在完好的落位物化格里 → 写 `mapBuildingId` + `enteredAt`，
     * 否则清空（见 {@link #applyRules}）——「不判怎么走进去，但如实记录站进去之后在不在楼里」。
     * 按格扣体力与出入口判定只保留在**战役层 `MOVE`**（`MovementManager`）与
     * **新角色落位**（{@link #placeForCampaignWithoutStamina}）。
     *
     * 全部校验通过之后才落一处写：位置行（`T_CHARACTER_POSITION`）。任何一个"拒绝"都在
     * **尚未改动任何一行**时就抛出，所以"拒绝却不留痕"是结构上的结果，不是靠记得回滚。
     */
    @Transactional
    public PositionDtos.PositionView place(String characterId, String userId,
                                           String mapId, Integer rowNo, Integer colNo) {
        requireCardOwned(characterId, userId);   // 40406 / 40302（§15.1：归属方即可，不限类别）
        MapEntity map = requireMap(mapId, userId);              // 40407
        // 批次 158：地图编辑的「放 / 移」不扣体力、也不校验建筑出入口
        // （chargeStamina = false，checkEntranceRules = false）
        return placeInto(characterId, map, rowNo, colNo, false, null, false);
    }

    /**
     * **战役级放置**（D164 / 契约 §134）：地图归属由调用方（战役服务）按「本战役所挂剧本」判定，
     * 这里只复用位置规则的其余部分（待审闸门 / 越界 / 通行 / 同格 / 体力 / 建筑内外）。
     *
     * <p>为什么不让战役服务直接调 {@link #place}：那个入口的地图权限是「店家自己的图」，
     * 而战役可能挂的是别人分享的剧本——两条判据不是同一条，混用会把合法的放置拒掉。
     */
    @Transactional
    public PositionDtos.PositionView placeForCampaign(String characterId, String mapId,
                                                      Integer rowNo, Integer colNo) {
        MapEntity map = mapRepository.findById(mapId)
                .orElseThrow(() -> new BizException(ErrorCode.MAP_NOT_FOUND));   // 40407
        return placeInto(characterId, map, rowNo, colNo, true, null, true);
    }

    /**
     * **战役级「新角色落位」**（批次 153 / 契约 §144.2）：主持人把**还没上过图**的角色第一次放上地图。
     *
     * <p>与 {@link #placeForCampaign} 的唯一差别：**不按格扣体力**。落位是主持人的安排，
     * 不是角色「走进」这一格——玩家卡建卡时体力常常是 0（演示库就是这样），
     * 扣体力会让「刚加入战役的玩家卡永远放不上图」。
     *
     * <p>其余判定（待审闸门 / 越界 / 通行 / 同格 / 建筑内外 / 跨图唯一）与移动同一份实现，
     * 不在这里另写一遍。
     */
    @Transactional
    public PositionDtos.PositionView placeForCampaignWithoutStamina(String characterId, String mapId,
                                                                    Integer rowNo, Integer colNo) {
        return placeForCampaignWithoutStamina(characterId, mapId, rowNo, colNo, null);
    }

    /**
     * 同上，并指定**战役剧本**：NPC（有镜像）只清理该剧本章节图上的旧 `ON_MAP` 行。
     *
     * <p>（批次 156 / 契约 §147）用户口径：「一个战役里面怎么能显示另一个战役的信息呢」。
     * NPC 的站位按**剧本**隔离（D95）：在灰港落位不得删掉它在「验收剧本」图上的位置；
     * 玩家卡没有镜像，保持全局唯一（一张卡同一时刻只站一张图）。
     */
    @Transactional
    public PositionDtos.PositionView placeForCampaignWithoutStamina(String characterId, String mapId,
                                                                    Integer rowNo, Integer colNo,
                                                                    String cleanupScenarioId) {
        MapEntity map = mapRepository.findById(mapId)
                .orElseThrow(() -> new BizException(ErrorCode.MAP_NOT_FOUND));   // 40407
        return placeInto(characterId, map, rowNo, colNo, false, cleanupScenarioId, true);
    }

    /**
     * {@link #place} / {@link #placeForCampaign} / {@link #placeForCampaignWithoutStamina} 的共同实现
     * （地图已解析、权限已判完）。两个开关决定"这次落位算不算角色走进这一格"：
     *
     * @param chargeStamina    {@code true} = 战役级放置 / 移动（{@link #placeForCampaign}）：按目标格
     *                         `move_cost` 扣体力，可能 `40915`；
     *                         {@code false} = 地图编辑的「放 / 移」（{@link #place}，批次 158）与主持人的搬运
     *                         （新角色落位 / 换章落位口径）——不扣体力、不判 `40915`
     * @param cleanupScenarioId 旧 `ON_MAP` 行的清理范围（空 = 全局；非空 = 只清该剧本的章节图，给 NPC 用）
     * @param checkEntranceRules {@code true} = 校验建筑出入口（`40909` / `40910` / `40911`，战役级放置 /
     *                         移动与新角色落位）；{@code false} = **跳过该判定但仍如实落建筑归属**
     *                         （地图编辑的「放 / 移」，{@link #place}，批次 158）
     */
    private PositionDtos.PositionView placeInto(String characterId, MapEntity map,
                                                Integer rowNo, Integer colNo, boolean chargeStamina,
                                                String cleanupScenarioId, boolean checkEntranceRules) {
        String mapId = map.getMapId();
        // （契约 §47.2）：待审窗口内不得改变在团角色的现场状态。
        requireNoPendingAiDecisionsOf(List.of(map));
        // （D95 双轨）：这张卡有没有 NPC 镜像（站位判定分流 + 体力双轨都看它）。
        boolean npcDualTrack = campaignSnapshotManager.hasSnapshotByCharacterId(characterId);

        PositionEntity position = repository.findByCharacterIdAndMapId(characterId, mapId).orElse(null);
        // ---- （契约 §64.3 / ③.3 第 2 条）：全局站位唯一，旧端点只允许**同图移动** ----
        // 一个角色卡在任一时刻只能有一行生效落位（ON_MAP）。跨图换位要消耗该角色本回合
        // （写 END_TURN），只能走主持人的 `POST /campaigns/{id}/actions/transfer-chapter`；
        // 这个端点不再提供"另放一张图"的能力（用户选①：换章删掉旧行，不保留历史）。
        // 「首次落位」不受限：本来就没有任何 ON_MAP 行时，放哪张图都可以、也不消耗回合。
        //
        // （D95 双轨 / 业务规则 §29 R4）：NPC（有战役镜像的卡）**废除 40953**——
        // 它的站位按战役隔离，跨战役互不影响；本端点没有战役上下文，只能保留玩家卡（无镜像）
        // 的全局判定。判定走 CampaignSnapshotManager#hasSnapshot（镜像语义的唯一出口）。
        boolean onMapHere = position != null && PositionStatuses.ON_MAP.equals(position.getStatus());
        PositionEntity onMapOnOtherMap = npcDualTrack ? null
                : repository.findByCharacterIdOrderByUpdatedAtDesc(characterId).stream()
                .filter(row -> PositionStatuses.ON_MAP.equals(row.getStatus()))
                .filter(row -> !mapId.equals(row.getMapId()))
                .findFirst()
                .orElse(null);
        if (onMapOnOtherMap != null && !onMapHere) {
            throw new BizException(ErrorCode.CROSS_CHAPTER_PLACE_FORBIDDEN,
                    "这个角色已经站在另一张地图上，跨章节换位要用「换章」操作（地图 "
                            + onMapOnOtherMap.getMapId() + "）");
        }

        assertInBounds(map, rowNo, colNo);                      // 40000 / 40003

        // ---- （契约 §16）①：目标格这一格能不能走（40009）。只看 passable，不看 cellType ----
        // （D162，契约 §132）：固定物建筑不受地图格通行属性影响——它允许落在 passable = 0 的格上。
        CellTraits traits = cellTraitsAt(map.getMapId(), rowNo, colNo);
        if (!fixedBuildingSupport.isFixedBuildingCharacter(characterId)) {
            assertTargetPassable(traits, rowNo, colNo);
        }

        // ---- （契约 §16）②：同格占位唯一（40913，应用层校验第 35 条）----
        assertCellNotOccupied(map.getMapId(), rowNo, colNo, characterId);

        // ---- （契约 §16）③：体力（40915）。"进入目标格"才扣：原地重放同一格不算进入 ----
        // （批次 158）这一关只对 chargeStamina = true 的战役级放置生效：地图编辑的「放 / 移」
        // 与主持人搬运 chargeStamina = false，traits / stamina 都不参与判定，也不写体力列。
        // （D162，契约 §132）：固定物建筑不受地图格属性影响，也就不按格扣体力（它不是"走进去"的）。
        boolean fixedBuilding = fixedBuildingSupport.isFixedBuildingCharacter(characterId);
        boolean entersCell = chargeStamina && isEntering(position, rowNo, colNo) && !fixedBuilding;
        CharacterStaminaStore.Stamina stamina = entersCell ? staminaStore.of(characterId) : null;
        assertStaminaEnough(stamina, traits, rowNo, colNo);

        if (position == null) {
            position = new PositionEntity();
            position.setPositionId(UserService.newId());
            position.setCharacterId(characterId);
            position.setMapId(mapId);
            position.setCreatedAt(LocalDateTime.now());
        }

        // 建筑归属照旧算（current = 现在在不在楼里、target = 目标格属不属于完好的落位），
        // 但"能不能这样进出"（40909 / 40910 / 40911）只在 checkEntranceRules = true 时判。
        PlacementRef current = insideRef(position, map);
        PlacementRef target = buildingRefAt(map, rowNo, colNo);
        applyRules(position, current, target, checkEntranceRules);

        position.setRowNo(rowNo);
        position.setColNo(colNo);
        position.setStatus(PositionStatuses.ON_MAP);
        position.setUpdatedAt(LocalDateTime.now());

        PositionEntity saved = repository.save(position);

        // （契约 §64.2 / ③.1）：**全局站位唯一**——写完新行后，删掉该角色在其它地图上的
        // `ON_MAP` 行（用户选①：删旧行；不写 LEFT、不保留历史，行动流水足够追溯）。
        // 正常路径走不到这里（跨图已经被上面的 40953 挡掉，同图移动只动一行）；但**历史库**里
        // 确实可能同时存在多行 ON_MAP（旧版本 + 直接落库的夹具），这里顺手把状态收敛成一行，
        // 免得「服务层单点约束」只在写入路径成立、读完却还是两张图上都有人。
        boolean scenarioScoped = cleanupScenarioId != null
                && campaignSnapshotManager.hasSnapshotByCharacterId(characterId);
        for (PositionEntity row : repository.findByCharacterIdOrderByUpdatedAtDesc(characterId)) {
            if (mapId.equals(row.getMapId()) || !PositionStatuses.ON_MAP.equals(row.getStatus())) {
                continue;
            }
            // （批次 156 / 契约 §147）：NPC 只清理本次落位所属剧本的图——跨剧本 / 跨战役互不影响。
            if (scenarioScoped && !mapBelongsToScenario(row.getMapId(), cleanupScenarioId)) {
                continue;
            }
            repository.delete(row);
        }

        // 扣体力放在"这步移动已经被接受"之后：拒绝的路径一行都不写，不用靠回滚兜底。
        // 它仍在同一个事务里，落库失败会一起回滚。扣减本身由 CharacterStaminaStore 负责
        // （体力读写的唯一实现：当前值与上限两列一起写）。
        if (stamina != null && traits.moveCost() > 0) {
            staminaStore.deduct(characterId, traits.moveCost());
        }

        return viewOf(saved, saved.getMapBuildingId() != null);
    }

    /** 这张图是不是该剧本某章的图（NPC 落位清理范围判定用；查不到当「不是」）。 */
    private boolean mapBelongsToScenario(String targetMapId, String scenarioId) {
        if (targetMapId == null || scenarioId == null) {
            return false;
        }
        MapEntity target = mapRepository.findById(targetMapId).orElse(null);
        if (target == null || target.getChapterId() == null) {
            return false;
        }
        return chapterRepository.findById(target.getChapterId())
                .map(chapter -> scenarioId.equals(chapter.getScenarioId()))
                .orElse(false);
    }

    /** 这次 PUT 是不是"进入"一个格子：没有位置行 / 已离场 / 坐标与当前不同 都算。 */
    private boolean isEntering(PositionEntity position, int rowNo, int colNo) {
        return position == null
                || !PositionStatuses.ON_MAP.equals(position.getStatus())
                || !Integer.valueOf(rowNo).equals(position.getRowNo())
                || !Integer.valueOf(colNo).equals(position.getColNo());
    }

    /** 出参：把体力两列（`T_CHARACTER`）与"在不在建筑内"一起拼好——DB 里只有一份真源。 */
    private PositionDtos.PositionView viewOf(PositionEntity position, boolean insideBuilding) {
        CharacterStaminaStore.Stamina stamina = staminaStore.of(position.getCharacterId());
        return PositionDtos.PositionView.of(position, insideBuilding, stamina.current(), stamina.cap());
    }

    /**
     * 判定表本身。只改 `mapBuildingId` / `enteredAt` 两个字段——行列号与状态由调用方统一落。
     *
     * <p>（批次 121）合法性判据收口到 {@link BuildingEntranceRules}（与战役桌面 MOVE 共用唯一实现）；
     * 本方法只负责「合法之后怎么改两个字段」，错误码 / 文案 / 判定顺序与改造前逐字一致。
     *
     * <p>（批次 158）{@code checkEntranceRules = false} 时**跳过 40909 / 40910 / 40911 那条判定**，
     * 但两个字段照旧如实落：目标格在完好的落位物化格里 → {@link #enterBuilding}（写 `mapBuildingId`
     * + `enteredAt`）；不在 → {@link #leaveBuildingFields}。地图编辑的「放 / 移」走这条
     * （放 NPC 不受出入口限制）；战役级放置 / 移动与新角色落位仍传 {@code true}，判定一名不差。
     */
    private void applyRules(PositionEntity position, PlacementRef current, PlacementRef target,
                            boolean checkEntranceRules) {
        if (checkEntranceRules) {
            // 统一判据：非法转移直接抛 40909 / 40910 / 40911（与 MovementManager 同一份规则）
            BuildingEntranceRules.requireAllowed(
                    current == null ? null : current.placementId(),
                    current != null && current.entrance(),
                    target == null ? null : target.placementId(),
                    target != null && target.entrance());
        }

        if (current == null) {
            // ---- 现在在建筑外 —— 目标是建筑外（不动字段）或某栋楼的入口（进门） ----
            if (target == null) {
                leaveBuildingFields(position);          // 建筑外 → 建筑外：允许
            } else {
                enterBuilding(position, target);        // 规则 3：从门口进去
            }
            return;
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
            leaveBuildingFields(position);              // 规则 3：从自己这栋的出入口走出去
            return;
        }
        // 规则 5：楼与楼之间——两边的门对着门才让走
        enterBuilding(position, target);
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
     * ⚠️ 契约给的路径里**没有 mapId**，而位置是按 `(character,map)` 存的——（契约 §64）之前
     * 一个角色可能在多张图上各有一行（卡是跨战役复用的全局资产）。所以这里：
     * - **不传 mapId**：把该角色的所有位置行都置为离场；
     * - **传了 mapId**（可选参数）：只处理那一行。
     *
     * ⚠️ **（契约 §64.3 / ③.1）之后正常路径已经造不出"多张图多行 ON_MAP"**：
     * `place` 跨图直接 `40953`、换章端点会删旧行。这里保留多图分支是**历史数据兼容**
     * （老库里确实可能有多行；不清理等于把一个已离场的人继续画在图上），不是现在的正常行为。
     * 这条语义（含可选 `mapId`）**已由 Lead 拍板并写入契约 §12.5**；契约给的路径本身没有变。
     *
     * 幂等：已经是 OFF_MAP 的行再离场一次照样成功（行还在，就不该给 404）。
     * 只有"这个角色在这张图（或任何图）上**根本没有行**"才是 40410。
     *
     * **（契约 §47.2）**：离场同样改变在团角色的现场状态，待审窗口内 →`40942`。
     * 判定顺序：卡归属（`40406` / `40302`）→ 地图（`40407`）→ **闸门** → 其余业务校验（`40410`）。
     * 不传 `mapId` 时这次请求影响该角色**所有在库的图**，任一涉及地图命中即拦
     * （与「同一地图被多个战役共用时任一命中即拦」同一取法，§47.2 第 5 条）；
     * 一张图都没有（无位置行）时无从映射战役，闸门自然不产出，随后照旧 `40410`。
     */
    @Transactional
    public List<PositionDtos.PositionView> leave(String characterId, String userId, String mapId) {
        requireCardOwned(characterId, userId);   // 40406 / 40302（§15.1：归属方即可，不限类别）

        List<PositionEntity> rows;
        List<MapEntity> involvedMaps;
        if (mapId != null && !mapId.isBlank()) {
            MapEntity map = requireMap(mapId, userId);          // 40407
            involvedMaps = List.of(map);
            // 40410 推迟到闸门之后判（§47.2 第 3 条：闸门先于其余业务校验）
            rows = repository.findByCharacterIdAndMapId(characterId, mapId)
                    .map(List::of)
                    .orElse(List.of());
        } else {
            rows = repository.findByCharacterIdOrderByUpdatedAtDesc(characterId);
            involvedMaps = rows.stream()
                    .map(PositionEntity::getMapId)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .map(id -> mapRepository.findById(id).orElse(null))
                    .filter(java.util.Objects::nonNull)
                    .toList();
        }

        // （契约 §47.2）：待审窗口内不得离场。
        requireNoPendingAiDecisionsOf(involvedMaps);

        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.POSITION_NOT_FOUND);   // 40410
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
                .map(row -> viewOf(row, false))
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

    // ---------- （契约 §16）：地形（能不能走 / 走一格多少体力）----------

    /**
     * 一个坐标上的**地形**：`passable` + `move_cost` + 这一格是谁（供格子加成读取定位）。
     *
     * `ownerType` / `ownerId` 指向 `T_ATTR_VALUE` 的 `owner_type` / `owner_id`
     * （`MAP_CELL` → `T_MAP_CELL`，`MAP_BUILDING_CELL` → `T_MAP_BUILDING_CELL`）。
     */
    private record CellTraits(int passable, int moveCost, String ownerType, String ownerId) {
    }

    /**
     * 取一个坐标的**地形**（契约 §16 起移动要判的两列）。
     *
     * 口径与 §12.3 的占用判定**同一套**：
     * - **生效落位**（完好 ∪ 已摧毁）的物化格是这一格的物理地形——建筑一旦落位，格子就物化出来了，
     *   它的 `passable` / `move_cost`（以及逐格 `ruin` 改过的值）就是这一格的真值；
     * - **已撤下**（`REMOVED`）不算：撤下 = 让位、露出地图底色，于是回落到 `T_MAP_CELL`。
     *
     * ⚠️ **本方法一行都不看 `cellType`**——废墟格照样取物化格的地形值。"不算建筑格"
     * （{@link #buildingRefAt}）与"能不能走"（本方法）是两件事，§16.4 要求分开判。
     *
     * 数据缺格（`T_MAP_CELL` 少了这一行）时按 **passable=1 / move_cost=缺省** 处理（fail-open）：
     * 与 §12.5「占用判定的失效方向」同一条取舍——宁可让人走得动，也不把人锁死在一张
     * 说不清的图上。
     */
    private CellTraits cellTraitsAt(String mapId, int rowNo, int colNo) {
        for (MapBuildingEntity placement : placementRepository.findByMapIdOrderByCreatedAtAsc(mapId)) {
            if (!isEffectivePlacement(placement.getStatus())) {
                continue;
            }
            for (MapBuildingCellEntity cell : placementCellRepository
                    .findByMapBuildingIdOrderByRowNoAscColNoAsc(placement.getMapBuildingId())) {
                if (Integer.valueOf(rowNo).equals(cell.getRowNo())
                        && Integer.valueOf(colNo).equals(cell.getColNo())) {
                    return new CellTraits(passableOrDefault(cell.getPassable()),
                            moveCostOrDefault(cell.getMoveCost()),
                            "MAP_BUILDING_CELL", cell.getMapBuildingCellId());
                }
            }
        }
        return cellRepository.findByMapIdAndRowNoAndColNo(mapId, rowNo, colNo)
                .map(cell -> new CellTraits(passableOrDefault(cell.getPassable()),
                        moveCostOrDefault(cell.getMoveCost()),
                        "MAP_CELL", cell.getMapCellId()))
                .orElse(new CellTraits(MapDefaults.PASSABLE, MapDefaults.MOVE_COST, null, null));
    }

    /** 生效落位 = 完好 ∪ 已摧毁（已撤下不算）。与 {@code MapService.occupiedCoords} 同口径。 */
    private static boolean isEffectivePlacement(String status) {
        return MapBuildingStatuses.INTACT.equals(status) || MapBuildingStatuses.DESTROYED.equals(status);
    }

    /**
     * 两列的**缺省口径**都是"没有来源时按 1 / 1"：与建图默认格、建筑形状格子的缺省值同一条
     * （契约 §6.2 / §13.1 第 3 条「`passable` 缺省按 1」）。列本身可空，所以这里要各判一次。
     */
    private static int passableOrDefault(Integer passable) {
        return passable == null ? MapDefaults.PASSABLE : passable;
    }

    private static int moveCostOrDefault(Integer moveCost) {
        return moveCost == null ? MapDefaults.MOVE_COST : moveCost;
    }

    /** 目标格 `passable = 0` → **40009**（校验第 27 条）。 */
    private void assertTargetPassable(CellTraits traits, int rowNo, int colNo) {
        if (traits.passable() != 1) {
            throw new BizException(ErrorCode.TARGET_CELL_NOT_PASSABLE,
                    "坐标 (" + rowNo + "," + colNo + ") 不可通行（passable = " + traits.passable() + "）");
        }
    }

    // ---------- （契约 §16）：同格占位唯一（应用层校验第 35 条）----------

    /**
     * 同一张图上、同一个坐标**已有别的在图角色** → **40913**。
     *
     * - 判定对象是 `T_CHARACTER_POSITION` 里 `status = ON_MAP` 的行：离场的人不占格；
     * - **排除正在移动的角色自己**：原地重放一次 PUT 不该把自己判成占位者；
     * - **刻意不加数据库唯一约束**（`(map_id, row_no, col_no)`）：物品 / 技能 / 天赋要能声明
     *   「允许同格」的例外，唯一约束会把合法例外一起拦掉（§16.6 的钉子）。
     *   例外的来源本批为空，所以这里**恒为"没有例外"**——将来有来源时在本方法里接，
     *   **不要**改成靠数据库拦。例外失效后的**排斥结算**本批不做（`40914` 暂不产出）。
     */
    private void assertCellNotOccupied(String mapId, int rowNo, int colNo, String movingCharacterId) {
        // （D162，契约 §132）：已死亡的固定物建筑不再占格——「其他角色可以通行它所在的地图格」。
        java.util.Set<Long> deadBuildingCells = fixedBuildingSupport.deadBuildingCells(mapId);
        boolean takenByOther = repository
                .findByMapIdAndRowNoAndColNoAndStatus(mapId, rowNo, colNo, PositionStatuses.ON_MAP)
                .stream()
                .filter(row -> !deadBuildingCells.contains(
                        com.flyfish.prd.fixedbuilding.FixedBuildingSupport.coordKey(
                                row.getRowNo() == null ? 0 : row.getRowNo(),
                                row.getColNo() == null ? 0 : row.getColNo())))
                .anyMatch(row -> !movingCharacterId.equals(row.getCharacterId()));
        if (takenByOther) {
            throw new BizException(ErrorCode.CELL_OCCUPIED_BY_CHARACTER,
                    "坐标 (" + rowNo + "," + colNo + ") 已经有别的角色了");
        }
    }

    // ---------- （契约 §16）：按格扣体力（应用层校验第 27 条）----------
    //
    // （批次 158）只服务**战役级**放置 / 移动（chargeStamina = true）；地图编辑的「放 / 移」
    // 走 {@link #place}，不扣体力、不进这一关。

    /**
     * 体力够不够。三条口径逐字来自 §16.4 与验收边界：
     *
     * - **空值按 0**（库里 `stamina_point` 为 NULL → 0；批次 95 / 契约 §88.2 起不再「未初始化 = 满值」，
     *   见 {@link CharacterStaminaStore}）；
     * - **恰好等于消耗** → 允许，扣完是 0；
     * - **差 1** → **40915**，且**一行都不写**（所以体力不会被扣成负数）。
     *
     * 扣减本身在移动被接受之后做（见 {@link #placeForCampaign}）——这里只判。
     * 地图编辑动线（{@link #place}，批次 158）与主持人搬运根本不走到这里（chargeStamina = false）。
     */
    private void assertStaminaEnough(CharacterStaminaStore.Stamina stamina, CellTraits traits,
                                     int rowNo, int colNo) {
        if (stamina == null) {
            return;
        }
        if (traits.moveCost() > stamina.current()) {
            throw new BizException(ErrorCode.STAMINA_NOT_ENOUGH,
                    "体力点不足：进入 (" + rowNo + "," + colNo + ") 需要 " + traits.moveCost()
                            + " 点，当前 " + stamina.current() + " 点");
        }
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
     * | 店家 / 管理员 | **自己的图**（`MapService.requireOwnedBy`，契约 §12 的判法） |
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
     * - 在团 = {@link MemberStatuses#ACTIVE}（与契约 §14 的 D5b 同口径）；
     * - 未结束 = {@link CampaignStatuses#OPEN}（筹备中 / 进行中）——**已完结 / 已取消不授予图上权限**
     *   （保守取法），与 {@code CampaignService.listJoined} 的判法完全一致。
     *
     * 过滤链路收敛在 {@link #openCampaignsOf}（契约 §34D47-①）。这里只取**章节 id 集合**，
     * 集合没有顺序语义——顺序上的要求由 {@link #playerAvailableMaps} 负责。
     */
    private Set<String> campaignChapterIdsOf(String userId) {
        Set<String> chapterIds = new HashSet<>();
        for (CampaignEntity campaign : openCampaignsOf(userId)) {
            chapterRepository.findByScenarioIdOrderByChapterNoAsc(campaign.getScenarioId())
                    .forEach(chapter -> chapterIds.add(chapter.getChapterId()));
        }
        return chapterIds;
    }

    /**
     * 我在团（{@link MemberStatuses#ACTIVE}）且战役未结束（{@link CampaignStatuses#OPEN}）的
     * **战役集合**——契约 §34（D47-①）抽出的**唯一**过滤链路。
     *
     * 抽出来的理由：{@link #campaignChapterIdsOf}（"这张图能不能动"）与
     * {@link #playerAvailableMaps}（"下拉里出不出现这张图"）原本各抄一遍 member → campaign 的
     * 过滤，两处必须永远一致；一旦漂移，就会出现"移动校验放行、下拉里却没有这张图"（或反过来）。
     *
     * 顺序语义：按 {@link #CAMPAIGN_ORDER}（`createdAt` 升序、同一时刻按主键）排序后返回。
     * {@link #playerAvailableMaps} 依赖这个顺序取**最早创建**的战役作展示上下文；
     * {@link #campaignChapterIdsOf} 只把结果当集合用，顺不顺序无所谓。
     */
    private List<CampaignEntity> openCampaignsOf(String userId) {
        List<String> campaignIds = memberRepository
                .findByUserIdAndStatusOrderByCreatedAtDesc(userId, MemberStatuses.ACTIVE).stream()
                .map(CampaignMemberEntity::getCampaignId)
                .distinct()
                .toList();
        if (campaignIds.isEmpty()) {
            return List.of();
        }
        return campaignRepository.findByCampaignIdIn(campaignIds).stream()
                .filter(campaign -> CampaignStatuses.OPEN.contains(campaign.getStatus()))
                .sorted(CAMPAIGN_ORDER)
                .toList();
    }

    // ---------- （契约 §47.2）：待审窗口闸门 ----------

    /**
     * 这些地图所属剧本下**任一** `OPEN` 战役存在待审 / 超时暂停决策 → `40942`（契约 §47.2）。
     *
     * 为什么是"任一"：同一张地图可能被多个战役共用（§47.2 第 5 条），只要有一个战役在等主持人，
     * 这张图上的现场状态就不能改——口径取「整场暂停」的最严解释。
     *
     * 链路按契约原样：**地图 → 章节 → 剧本 → 战役**。两处"没有战役可对应"的正常情形都不拦：
     * - 章节不存在（数据被外力删掉）：让既有的取图 / 位置校验给答案；
     * - 章节是**独立章节**（`scenario_id` 为空，Q-55 允许）：它不属于任何剧本，也就无战役可映射。
     *
     * ⚠️ 判定顺序：调用方必须**先**做完归属 / 权限校验（`40406` / `40302` / `40407`），
     * 本方法只负责闸门本身；闸门之后的其余业务校验（坐标 / 通行性 / 体力 / `40410`）才轮到
     * ——§47.2 第 3 条，这样「不是你的卡」不会被 `40942` 掩盖。
     */
    private void requireNoPendingAiDecisionsOf(Collection<MapEntity> maps) {
        // 用 LinkedHashSet 而不是 HashSet：同一张图被多个战役共用时，命中的第一个战役 /
        // 第一条决策要稳定可复现（写进错误 message），内存里的迭代顺序不能变来变去。
        Set<String> scenarioIds = new LinkedHashSet<>();
        for (MapEntity map : maps) {
            ChapterEntity chapter = chapterRepository.findById(map.getChapterId()).orElse(null);
            if (chapter != null && chapter.getScenarioId() != null) {
                scenarioIds.add(chapter.getScenarioId());
            }
        }
        for (String scenarioId : scenarioIds) {
            for (CampaignEntity campaign : openCampaignsOfScenario(scenarioId)) {
                aiPendingGuard.requireClear(campaign.getCampaignId());
            }
        }
    }

    /**
     * 该剧本下的**全部未结束战役**（{@link CampaignStatuses#OPEN}），按仓储给的 `created_at` 升序
     * （同一剧本多个战役时，报错信息里的那条决策因此是稳定可复现的）。
     *
     * ⚠️ 为什么不用 {@link #openCampaignsOf}：那条链路是「**我在团**的战役」，只服务于玩家调用者；
     * 店家 / 管理员改自己图上的落位时，同一个剧本下的战役可能是**别的店家**开的
     * （剧本可上架到他店、地图是剧本下章节的地图），所以必须按 `T_CAMPAIGN.scenario_id` 找
     * （§47.2 第 5 条「任一命中即拦」）。
     *
     * 仓储方法 {@link CampaignRepository#findByScenarioIdAndStatusInOrderByCreatedAtAsc} 是（契约 §47）* 为此新增的：`scenario_id` 上已有索引 `idx_t_campaign_02`，不再需要把战役整表捞进内存筛。
     */
    private List<CampaignEntity> openCampaignsOfScenario(String scenarioId) {
        return campaignRepository.findByScenarioIdAndStatusInOrderByCreatedAtAsc(
                scenarioId, CampaignStatuses.OPEN);
    }

    // ---------- 契约 §33（D16）：只读的「站位界面」数据 ----------
    //
    // 两个方法都**只读**，且只复用既有判定（§33.7 效力边界 ①：位置写接口与判定一行未改）：
    // - 卡可见性走与 view 同一个入口（requireCardVisible → 40406）；
    // - 「这张图能不能用」走与移动同一个 requireMap（§15.2 → 40407；mapId 空白 → 40000）。
    // 数据源也与移动判定同源：T_MAP_CELL + 生效落位及其物化格（§33.3）。

    /** 可选地图列表里的一项在内部携带的上下文（地图 + 章节 + 剧本名 + 战役）。 */
    private record CampaignMapEntry(MapEntity map,
                                    ChapterEntity chapter,
                                    String scenarioName,
                                    CampaignEntity campaign) {
    }

    /** 地图稳定顺序：`createdAt` 升序、同一时刻按主键升序（§33.2「按 createdAt 升序」）。 */
    private static final Comparator<MapEntity> MAP_ORDER = Comparator
            .comparing((MapEntity map) ->
                    map.getCreatedAt() == null ? LocalDateTime.MIN : map.getCreatedAt())
            .thenComparing(MapEntity::getMapId);

    /** 战役稳定顺序：同一张图可能被多个战役共用，取最早的那个战役作为展示上下文。 */
    private static final Comparator<CampaignEntity> CAMPAIGN_ORDER = Comparator
            .comparing((CampaignEntity campaign) ->
                    campaign.getCreatedAt() == null ? LocalDateTime.MIN : campaign.getCreatedAt())
            .thenComparing(CampaignEntity::getCampaignId);

    /**
     * 可选地图列表（`GET /api/characters/{characterId}/position/maps`，§33.2 第一行）。
     *
     * 卡主可见即可读（NPC 与玩家卡同规则，`40406`）；**按调用者类型分派与移动判定同一张表**：
     * - 玩家 → 在团（`ACTIVE`）且战役未结束（`OPEN`）的战役所挂剧本的章节下的地图；
     * - 店家 / 管理员 → 自己名下的图（`MapService.listMine`，管理员不特殊）。
     *
     * 玩家视角带 `campaignId` / `campaignName`；店家 / 管理员的图没有战役上下文 → 这两个字段为 `null`。
     * 同一张图只出现一次（被多个未结束战役共用时取最早创建的那个战役作上下文），
     * 最终按地图 `createdAt` 升序——下拉顺序稳定。
     */
    @Transactional(readOnly = true)
    public List<PositionDtos.AvailableMapView> availableMaps(String characterId, String viewerId) {
        requireCardVisible(characterId, viewerId);
        return isPlayer(viewerId) ? playerAvailableMaps(viewerId) : shopAvailableMaps(viewerId);
    }

    /**
     * 定位面板数据（`GET /api/characters/{characterId}/position/maps/{mapId}`，§33.2 第二行）。
     *
     * 卡主可见即可读（`40406`）；地图不在允许范围（玩家非参战图 / 店家非自己的图 / 不存在）
     * 统一 `40407`，`mapId` 空白 → `40000`（复用 {@link #requireMap} 的同一份判定）。
     *
     * 返回的是**两份并列数据**（§33.3）：`T_MAP_CELL` 地形 + 生效落位的物化格；
     * **不在服务端合并**——前端按「生效落位覆盖地形」画（与地图编辑器同一口径）。
     * `position` 是当前角色在这张图上的位置行，没有则 `null`（还没放位不是错误）。
     */
    @Transactional(readOnly = true)
    public PositionDtos.PositionMapView positionMap(String characterId, String viewerId, String mapId) {
        requireCardVisible(characterId, viewerId);
        MapEntity map = requireMap(mapId, viewerId);

        List<PositionDtos.PositionMapCellView> cells = cellRepository
                .findByMapIdOrderByRowNoAscColNoAsc(map.getMapId()).stream()
                .map(cell -> new PositionDtos.PositionMapCellView(
                        cell.getRowNo(), cell.getColNo(), cell.getCellType(),
                        cell.getPassable(), cell.getMoveCost(), cell.getEffectDesc()))
                .toList();

        List<PositionDtos.PositionPlacementView> placements = new ArrayList<>();
        for (MapBuildingEntity placement : placementRepository.findByMapIdOrderByCreatedAtAsc(map.getMapId())) {
            // 只含生效落位（INTACT ∪ DESTROYED）；REMOVED 撤下就是让位，不画（§33.3）
            if (!isEffectivePlacement(placement.getStatus())) {
                continue;
            }
            String buildingName = buildingRepository.findById(placement.getBuildingId())
                    .map(BuildingEntity::getBuildingName)
                    .orElse(null);
            List<PositionDtos.PositionPlacementCellView> placementCells = placementCellRepository
                    .findByMapBuildingIdOrderByRowNoAscColNoAsc(placement.getMapBuildingId()).stream()
                    .map(cell -> new PositionDtos.PositionPlacementCellView(
                            cell.getRowNo(), cell.getColNo(), cell.getCellType(),
                            cell.getIsEntrance(), cell.getPassable()))
                    .toList();
            placements.add(new PositionDtos.PositionPlacementView(
                    placement.getMapBuildingId(), buildingName, placement.getStatus(), placementCells));
        }

        PositionEntity position = repository.findByCharacterIdAndMapId(characterId, map.getMapId())
                .orElse(null);
        // 「在不在建筑内」复用既有派生帮手：读出来与移动判定不会有两套口径
        PositionDtos.PositionView positionView = position == null
                ? null
                : viewOf(position, insideRef(position, map) != null);

        return new PositionDtos.PositionMapView(
                new PositionDtos.PositionMapSummary(map.getMapId(), map.getMapName(),
                        map.getRowCount(), map.getColCount(), map.getMapType()),
                cells, placements, positionView);
    }

    /**
     * 店家 / 管理员视角：自己名下的图（`MapService.listMine`）。
     *
     * 图挂在章节上：剧本下的章节 → `scenarioName` 有值；**独立章节**的图 → `scenarioName` 为 `null`
     * （Q-55：章节可以先于剧本存在）。没有战役上下文，`campaignId` / `campaignName` 恒为 `null`。
     */
    private List<PositionDtos.AvailableMapView> shopAvailableMaps(String userId) {
        List<MapEntity> maps = new ArrayList<>(mapService.listMine(userId));
        maps.sort(MAP_ORDER);

        List<PositionDtos.AvailableMapView> views = new ArrayList<>(maps.size());
        for (MapEntity map : maps) {
            ChapterEntity chapter = chapterRepository.findById(map.getChapterId()).orElse(null);
            views.add(new PositionDtos.AvailableMapView(
                    map.getMapId(), map.getMapName(), map.getRowCount(), map.getColCount(),
                    map.getChapterId(),
                    chapter == null ? null : chapter.getChapterName(),
                    scenarioNameOf(chapter),
                    null, null));
        }
        return views;
    }

    /**
     * 玩家视角：在团且未结束的战役所挂剧本的章节下的地图（链路见 {@link #openCampaignsOf}）。
     *
     * 与 {@link #campaignChapterIdsOf} 同一条判法（在团 {@link MemberStatuses#ACTIVE} +
     * 未结束 {@link CampaignStatuses#OPEN}），只是一个要 id 集合、一个要「地图 + 上下文」。
     * 同一张图被多个战役共用时只出现一次，取**最早创建**的战役作上下文
     * （`openCampaignsOf` 已按 `CAMPAIGN_ORDER` 排好，这里的 `putIfAbsent` 直接吃到这个顺序）。
     */
    private List<PositionDtos.AvailableMapView> playerAvailableMaps(String playerId) {
        List<CampaignEntity> campaigns = openCampaignsOf(playerId);
        if (campaigns.isEmpty()) {
            return List.of();
        }

        Map<String, CampaignMapEntry> byMap = new LinkedHashMap<>();
        for (CampaignEntity campaign : campaigns) {
            String scenarioName = scenarioRepository.findById(campaign.getScenarioId())
                    .map(ScenarioEntity::getScenarioName)
                    .orElse(null);
            for (ChapterEntity chapter : chapterRepository
                    .findByScenarioIdOrderByChapterNoAsc(campaign.getScenarioId())) {
                mapRepository.findByChapterId(chapter.getChapterId())
                        .ifPresent(map -> byMap.putIfAbsent(map.getMapId(),
                                new CampaignMapEntry(map, chapter, scenarioName, campaign)));
            }
        }

        return byMap.values().stream()
                .sorted(Comparator.comparing(CampaignMapEntry::map, MAP_ORDER))
                .map(entry -> new PositionDtos.AvailableMapView(
                        entry.map().getMapId(), entry.map().getMapName(),
                        entry.map().getRowCount(), entry.map().getColCount(),
                        entry.chapter().getChapterId(), entry.chapter().getChapterName(),
                        entry.scenarioName(),
                        entry.campaign().getCampaignId(), entry.campaign().getCampaignName()))
                .toList();
    }

    /** 图所在章节的剧本名；独立章节（`scenario_id` 为空）或剧本不在了 → `null`。 */
    private String scenarioNameOf(ChapterEntity chapter) {
        if (chapter == null || chapter.getScenarioId() == null) {
            return null;
        }
        return scenarioRepository.findById(chapter.getScenarioId())
                .map(ScenarioEntity::getScenarioName)
                .orElse(null);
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
