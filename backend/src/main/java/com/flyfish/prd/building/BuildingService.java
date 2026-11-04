package com.flyfish.prd.building;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.shelf.ShelfStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 建筑（定义侧）：建、改、启停、转让、授权、复制、删除。
 *
 * 本类落地的口径（{@code docs/接口契约.md} §7.2 / §12.2）：
 * - **形状非空、局部坐标不重复、每格 `cellType` 必填、至少一个出入口**（否则 40002）——建建筑时一次验完；
 * - **形状不可改**：{@link #update} 只碰名称 / 说明 / 是否可摧毁，字符上就没有改形状的入口；
 * - **授权 / 撤回 / 复制**照 {@code shelf.ScenarioShareService} 的范式：
 *   授权是 upsert（唯一约束 {@code building_id, to_user_id}），**有效性在读取时判定**
 *   （建筑没被删除、状态为「有效」、且授权者仍是当前所有者）——所以建筑转让之后旧授权
 *   自动失效、建筑删除之后授权与复制一并失效，都不依赖转让/删除时有没有顺手清理数据；
 * - **删除是状态不是删行**（`BUILDING_STATUS = DELETED`）：删之前先看这栋楼在**所有地图**上
 *   还有没有生效落位（完好 / 已摧毁），有就 40907；删了之后对所有人不可见。
 *
 * 建筑落位到地图上的事**不在这里**，在 {@link MapBuildingService}：
 * 那边判的是地图归属方，与这里的 `owner_id` 是两件事（Q-65）。
 */
@Service
public class BuildingService {

    /**
     * 建建筑时 `destructible` 缺省的占位默认值：**可摧毁**。
     *
     * 契约没有写缺省值（只写了 0 = 不可摧毁 / 1 = 可摧毁），这里选 1 的理由是：
     * 「不可摧毁」是一个需要刻意表达的限制，而绝大多数建筑是可摧毁的；
     * 与建图的默认格同理，这是**占位默认值、不是规则**（等规则定稿后一并调整）。
     */
    public static final int DEFAULT_DESTRUCTIBLE = 1;

    /** 形状格子的占位默认值：与建图默认格同一套（`MapDefaults` 的口径）。 */
    private static final int DEFAULT_PASSABLE = 1;
    private static final int DEFAULT_MOVE_COST = 1;

    /**
     * **4 邻**：上下左右。**刻意不含对角**（§13.1 明写）——斜着贴在一起的两格不叫相邻，
     * 否则"门口"会从墙角钻出来。
     */
    private static final int[][] NEIGHBOURS_4 = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    private final BuildingRepository buildingRepository;
    private final BuildingCellRepository cellRepository;
    private final BuildingShareRepository shareRepository;
    /** 只有「删除建筑」要读它：判这栋楼在**所有地图**上还有没有生效落位（§12.2）。 */
    private final MapBuildingRepository placementRepository;
    private final UserService userService;

    public BuildingService(BuildingRepository buildingRepository,
                           BuildingCellRepository cellRepository,
                           BuildingShareRepository shareRepository,
                           MapBuildingRepository placementRepository,
                           UserService userService) {
        this.buildingRepository = buildingRepository;
        this.cellRepository = cellRepository;
        this.shareRepository = shareRepository;
        this.placementRepository = placementRepository;
        this.userService = userService;
    }

    // ---------- 建 ----------

    @Transactional
    public BuildingEntity create(String ownerId, BuildingDtos.CreateBuildingRequest request) {
        // 引用存在性（校验第 8 条）+「必须是店家」（决策 24）都在这里；owner 由服务端填，不从请求体收
        userService.requireShopAccount(ownerId);
        assertShapeValid(request.cells());

        LocalDateTime now = LocalDateTime.now();
        BuildingEntity building = new BuildingEntity();
        building.setBuildingId(UserService.newId());
        building.setOwnerId(ownerId);
        building.setBuildingName(request.buildingName());
        building.setBuildingDesc(request.buildingDesc());
        building.setDestructible(normalizeDestructible(request.destructible()));
        building.setStatus(BuildingStatuses.ENABLED);
        building.setCreatedAt(now);
        building.setUpdatedAt(now);
        buildingRepository.save(building);

        List<BuildingCellEntity> cells = new ArrayList<>();
        for (BuildingDtos.CellSpec spec : request.cells()) {
            cells.add(newCell(building.getBuildingId(), spec, now));
        }
        cellRepository.saveAll(cells);
        return building;
    }

    /**
     * 形状校验：非空、局部坐标非负且不重复、**每格必须有 `cellType`**、至少一个出入口、
     * 且**每个出入口都可用**（§13.1）。
     *
     * `cellType` 从契约 §12 起**必填**（用户要求「格子不许无类型」）：空白或缺失一律 40000。
     * `passable` / `moveCost` 仍可缺省（默认 1 / 1）——它们是数值属性，有天然默认值；
     * 「类型」没有，缺了就没法渲染、也没法判通行。
     *
     * 「至少一个出入口」单独用一个错误码（{@link ErrorCode#BUILDING_NEEDS_ENTRANCE}）——
     * 它是**业务规则**，而坐标重复/为空/无类型是参数错误，两者前端要给不同的提示。
     */
    private void assertShapeValid(List<BuildingDtos.CellSpec> cells) {
        if (cells == null || cells.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "建筑形状不能为空");
        }
        Set<String> seen = new HashSet<>();
        Map<String, Integer> passableAt = new HashMap<>();
        boolean hasEntrance = false;
        for (BuildingDtos.CellSpec spec : cells) {
            Integer row = spec.rowNo();
            Integer col = spec.colNo();
            if (row == null || col == null || row < 0 || col < 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "局部坐标必须是从 0 起的非负整数");
            }
            if (spec.cellType() == null || spec.cellType().isBlank()) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "格子的 cellType 必填：" + row + "," + col);
            }
            if (!seen.add(row + ":" + col)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "同一建筑里局部坐标不可重复：" + row + "," + col);
            }
            assertFlag(spec.passable(), "passable");
            assertFlag(spec.isEntrance(), "isEntrance");
            if (spec.moveCost() != null && spec.moveCost() < 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "moveCost 不能为负");
            }
            // 缺省值与 newCell 同一套：判定用的通行性必须和落库的一致
            passableAt.put(key(row, col), spec.passable() == null ? DEFAULT_PASSABLE : spec.passable());
            if (Integer.valueOf(1).equals(spec.isEntrance())) {
                hasEntrance = true;
            }
        }
        if (!hasEntrance) {
            throw new BizException(ErrorCode.BUILDING_NEEDS_ENTRANCE,
                    "形状里至少有一个格子要标 isEntrance=1");
        }
        assertEntrancesUsable(cells, passableAt);
    }

    /**
     * 出入口可用性（§13.1）：**只看形状自己**——模板看不到地图周围，
     * 「门外那一格在地图上到底能不能走」由**摆放时的地图校验**负责。
     *
     * 三条判据，按**错误码的优先顺序**分三趟扫（不是逐格判到哪算哪）：
     *
     * 1. **出入口格自身必须可通行**（`passable` 缺省按 1，所以只拒显式 `passable = 0`）
     *    → 否则 `40008`：「门口是你要踏上去的那一格」；
     * 2. 出入口在形状内至少要有一个**可通行**的相邻格 → 否则 `40006`（进门后进不了楼里）；
     * 3. 出入口的 4 邻里至少有一个**不在形状内** → 否则 `40007`
     *    （门口被自己的格子包住，地图上没有任何位置能踏上它）。
     *
     * 而在这三条之前，`cellType` 的逐格必填校验（`40000`）已经在形状主循环里跑过了。
     *
     * 「在不在形状内」是**按格子集合的成员判定**，不是包围盒：稀疏 / 凹形形状里
     * "不在包围盒边缘、但旁边恰好是空位"的出入口应当**通过**——空位本来就没人，谈不上"包住"。
     *
     * **4 邻只有上下左右，不含对角**（斜着贴在一起不算相邻，否则门口能从墙角钻出来）。
     */
    private void assertEntrancesUsable(List<BuildingDtos.CellSpec> cells, Map<String, Integer> passableAt) {
        List<BuildingDtos.CellSpec> entrances = cells.stream()
                .filter(spec -> Integer.valueOf(1).equals(spec.isEntrance()))
                .toList();

        for (BuildingDtos.CellSpec entrance : entrances) {
            if (!isPassableAt(passableAt, entrance.rowNo(), entrance.colNo())) {
                throw new BizException(ErrorCode.ENTRANCE_NOT_PASSABLE,
                        "出入口 " + entrance.rowNo() + "," + entrance.colNo()
                                + " 自身不可通行：门口是你要踏上去的那一格");
            }
        }
        for (BuildingDtos.CellSpec entrance : entrances) {
            if (!hasPassableNeighbourInShape(passableAt, entrance)) {
                throw new BizException(ErrorCode.ENTRANCE_NO_PASSABLE_NEIGHBOUR,
                        "出入口 " + entrance.rowNo() + "," + entrance.colNo() + " 在建筑内没有可通行的相邻格");
            }
        }
        for (BuildingDtos.CellSpec entrance : entrances) {
            if (!hasNeighbourOutsideShape(passableAt, entrance)) {
                throw new BizException(ErrorCode.ENTRANCE_NOT_ON_EDGE,
                        "出入口 " + entrance.rowNo() + "," + entrance.colNo() + " 四周都被自己的格子包住，没人能踏上它");
            }
        }
    }

    private boolean isPassableAt(Map<String, Integer> passableAt, int row, int col) {
        // 表里存的就是"缺省按 1"之后的通行性，所以没填 passable 的格子在这里是可通行的
        return Integer.valueOf(1).equals(passableAt.get(key(row, col)));
    }

    private boolean hasPassableNeighbourInShape(Map<String, Integer> passableAt, BuildingDtos.CellSpec entrance) {
        for (int[] offset : NEIGHBOURS_4) {
            if (isPassableAt(passableAt, entrance.rowNo() + offset[0], entrance.colNo() + offset[1])) {
                return true;
            }
        }
        return false;
    }

    private boolean hasNeighbourOutsideShape(Map<String, Integer> passableAt, BuildingDtos.CellSpec entrance) {
        for (int[] offset : NEIGHBOURS_4) {
            // 「不在形状里」= 这一格根本没进过成员表
            if (!passableAt.containsKey(key(entrance.rowNo() + offset[0], entrance.colNo() + offset[1]))) {
                return true;
            }
        }
        return false;
    }

    private static String key(int row, int col) {
        return row + ":" + col;
    }

    private void assertFlag(Integer value, String field) {
        if (value != null && value != 0 && value != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, field + " 只接受 0/1");
        }
    }

    private BuildingCellEntity newCell(String buildingId, BuildingDtos.CellSpec spec, LocalDateTime now) {
        BuildingCellEntity cell = new BuildingCellEntity();
        cell.setBuildingCellId(UserService.newId());
        cell.setBuildingId(buildingId);
        cell.setRowNo(spec.rowNo());
        cell.setColNo(spec.colNo());
        // 不设默认值：cellType 已在 assertShapeValid 里强制必填（契约 §12）
        cell.setCellType(spec.cellType());
        cell.setPassable(spec.passable() == null ? DEFAULT_PASSABLE : spec.passable());
        cell.setMoveCost(spec.moveCost() == null ? DEFAULT_MOVE_COST : spec.moveCost());
        cell.setEffectDesc(spec.effectDesc());
        cell.setIsEntrance(spec.isEntrance() == null ? 0 : spec.isEntrance());
        cell.setStatus(BuildingStatuses.CELL_ENABLED);
        cell.setCreatedAt(now);
        cell.setUpdatedAt(now);
        return cell;
    }

    private int normalizeDestructible(Integer destructible) {
        if (destructible == null) {
            return DEFAULT_DESTRUCTIBLE;
        }
        if (destructible != 0 && destructible != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "destructible 只接受 0/1");
        }
        return destructible;
    }

    // ---------- 读 ----------

    /** **原始取行**：不判删除、不判可见（内部用）。对外入口一律走 {@link #requireLiveById}。 */
    @Transactional(readOnly = true)
    public BuildingEntity requireById(String buildingId) {
        return buildingRepository.findById(buildingId)
                .orElseThrow(() -> new BizException(ErrorCode.BUILDING_NOT_FOUND));
    }

    /**
     * 取一栋**还没被删除**的建筑。
     *
     * 删除是状态不是删行（约定 2），而「已删除的建筑对所有人不可见」（§12.2）——
     * 于是 `DELETED` 与「不存在」对任何调用方都是同一件事：**40408**。
     * 所有对外入口（读、写、授权、复制）都先过这一关。
     */
    private BuildingEntity requireLiveById(String buildingId) {
        BuildingEntity building = requireById(buildingId);
        if (BuildingStatuses.DELETED.equals(building.getStatus())) {
            throw new BizException(ErrorCode.BUILDING_NOT_FOUND, "建筑不存在或对调用方不可见");
        }
        return building;
    }

    /**
     * 写接口的入口：所有者放行；**看得见（持有有效授权）但不许写 → 40302；
     * 压根看不见 → 40408**（已删除的建筑也归入"看不见"）。
     *
     * 这就是 §7.2 判法总纲「**不可见 → 404；看得见但不许写 → 403**」在**写接口**上的落地：
     * 建筑的可见面 = 所有者 + 持有有效授权的店家，其余人对这栋楼连"它存在"都不该知道，
     * 所以不能回 403。
     */
    @Transactional(readOnly = true)
    public BuildingEntity requireOwnedBy(String buildingId, String userId) {
        BuildingEntity building = requireLiveById(buildingId);
        if (building.getOwnerId().equals(userId)) {
            return building;
        }
        if (hasEffectiveShare(building, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        throw new BizException(ErrorCode.BUILDING_NOT_FOUND, "建筑不存在或对调用方不可见");
    }

    /**
     * 读接口的入口，带可见性判定：**所有者或被有效授权者**（已删除的建筑对所有人不可见）。
     *
     * 看不到时返回 **404 而不是 403**（{@link ErrorCode#BUILDING_NOT_FOUND} 的口径就是
     * 「不存在**或对调用方不可见**」）——403 等于承认"这个建筑存在"。
     * 读接口与写接口的可见性口径完全一致（§7.2 判法总纲）。
     */
    @Transactional(readOnly = true)
    public BuildingEntity requireVisibleBy(String buildingId, String viewerId) {
        BuildingEntity building = requireLiveById(buildingId);
        if (!building.getOwnerId().equals(viewerId) && !hasEffectiveShare(building, viewerId)) {
            throw new BizException(ErrorCode.BUILDING_NOT_FOUND);
        }
        return building;
    }

    /** 「我创建的、还没被我删掉的」建筑（§12.2：删除后 `/mine` 不再返回）。 */
    @Transactional(readOnly = true)
    public List<BuildingEntity> listMine(String ownerId) {
        return buildingRepository.findByOwnerIdAndStatusNotOrderByCreatedAtDesc(
                ownerId, BuildingStatuses.DELETED);
    }

    @Transactional(readOnly = true)
    public List<BuildingCellEntity> cellsOf(String buildingId) {
        return cellRepository.findByBuildingIdOrderByRowNoAscColNoAsc(buildingId);
    }

    /** 详情 = 元信息 + 形状。落位那一刻要的模式就由这里读出来（物化的唯一来源）。 */
    @Transactional(readOnly = true)
    public BuildingDtos.BuildingDetailView detail(BuildingEntity building) {
        return BuildingDtos.BuildingDetailView.of(building, cellsOf(building.getBuildingId()));
    }

    // ---------- 改（形状不可改）----------

    /**
     * 改建筑：只改名称 / 说明 / 可摧毁。
     *
     * **形状一格都不碰**——这是 §7.2 明确冻结的口径：改形状会让已经物化过的落位与模板不一致，
     * 而「不一致怎么办」规则未定。要新形状就新建一个建筑。
     * 入参里也没有形状字段（{@link BuildingDtos.UpdateBuildingRequest}），从字符上就改不了。
     */
    @Transactional
    public BuildingEntity update(String buildingId, String userId, BuildingDtos.UpdateBuildingRequest request) {
        BuildingEntity building = requireOwnedBy(buildingId, userId);
        if (request.buildingName() != null && !request.buildingName().isBlank()) {
            building.setBuildingName(request.buildingName());
        }
        if (request.buildingDesc() != null) {
            building.setBuildingDesc(request.buildingDesc());
        }
        if (request.destructible() != null) {
            building.setDestructible(normalizeDestructible(request.destructible()));
        }
        building.setUpdatedAt(LocalDateTime.now());
        return building;
    }

    @Transactional
    public BuildingEntity enable(String buildingId, String userId) {
        return setStatus(buildingId, userId, BuildingStatuses.ENABLED);
    }

    @Transactional
    public BuildingEntity disable(String buildingId, String userId) {
        return setStatus(buildingId, userId, BuildingStatuses.DISABLED);
    }

    private BuildingEntity setStatus(String buildingId, String userId, String status) {
        BuildingEntity building = requireOwnedBy(buildingId, userId);
        building.setStatus(status);
        building.setUpdatedAt(LocalDateTime.now());
        return building;
    }

    // ---------- 转让 ----------

    /**
     * 转让建筑（Q-65）：**只换 `owner_id`**。
     *
     * **不影响已经落位的任何东西**——落位一旦物化就与建筑脱钩，而且落位的编辑权始终归
     * 地图归属方，与建筑所有者是谁无关。所以这里连 {@code T_MAP_BUILDING} 都不查一下。
     *
     * 接收方必须是店家账号（引用存在性 + 决策 24 都在 {@code requireShopAccount} 里，只此一处）。
     */
    @Transactional
    public BuildingEntity transfer(String buildingId, String fromUserId, String toUserId) {
        BuildingEntity building = requireOwnedBy(buildingId, fromUserId);
        userService.requireShopAccount(toUserId);

        building.setOwnerId(toUserId);
        building.setUpdatedAt(LocalDateTime.now());

        // 旧所有者给出的授权一并作废：授权是他给的，所有者换人了，旧授权不再代表新所有者的意愿。
        //
        // ⚠️ 这是**数据卫生、不是拦截**——真正的拦截在 hasEffectiveShare 的读取时判定里
        // （它要求 fromUserId == 建筑当前所有者）。所以删掉这一段，权限测试照样全绿，
        // 只有查库断言能验到它（与 ScenarioShareService.revokeAllForScenario 同一条纪律）。
        revokeAllShares(buildingId);
        return building;
    }

    // ---------- 删除（§12.2：是状态不是删行）----------

    /**
     * 删除建筑：`status = DELETED`（**不删行**，约定 2）。
     *
     * **该建筑上有任何「生效落位」（完好 / 已摧毁）→ 40907**——先把那些落位撤下或摧毁，
     * 或者连着处理掉。「已撤下」的落位不算：它已经让位、不再占格子，那栋楼被删掉
     * 不会让地图上多出或少掉任何东西（用户验收时定的口径）。
     *
     * 删除之后对所有人不可见（§12.2）：`/mine` 不再返回、`GET /{id}` → 40408、
     * 摆放 → 40902（它不再是 ENABLED 了）、授权 / 复制 → 40408。
     */
    @Transactional
    public BuildingEntity delete(String buildingId, String userId) {
        BuildingEntity building = requireOwnedBy(buildingId, userId);
        assertNoLivePlacement(buildingId);

        building.setStatus(BuildingStatuses.DELETED);
        building.setUpdatedAt(LocalDateTime.now());

        // 数据卫生：还「有效」的授权一并作废。
        //
        // ⚠️ 与转让那里同理——真正的拦截在 hasEffectiveShare 的**读取时判定**里
        // （「已删除 → 没有有效授权」），所以删掉这一段，权限测试照样全绿，
        // 只有查库断言能验到它。
        revokeAllShares(buildingId);
        return building;
    }

    /**
     * 「生效落位」= 完好 ∪ 已摧毁（{@link MapBuildingStatuses#isLive}，**与落位重叠判定同一份定义**）。
     * **已撤下不算**（它已经让位）。
     *
     * 遍历的是这栋楼在**所有地图**上的落位，不是某一张图上的——删建筑是全局动作。
     */
    private void assertNoLivePlacement(String buildingId) {
        for (MapBuildingEntity placement : placementRepository.findByBuildingId(buildingId)) {
            if (MapBuildingStatuses.isLive(placement.getStatus())) {
                String state = MapBuildingStatuses.INTACT.equals(placement.getStatus()) ? "完好" : "已摧毁";
                throw new BizException(ErrorCode.BUILDING_IN_USE,
                        "这栋建筑在地图 " + placement.getMapId() + " 上还有" + state
                                + "的落位，先撤下它再删除建筑");
            }
        }
    }

    // ---------- 授权 ----------

    /**
     * 授权某个店家复制这个建筑（持久授权、单向、即刻生效）。
     *
     * upsert：唯一约束是 {@code (building_id, to_user_id)}，撤回之后再授权给同一个人
     * **不能插新行**，只能把已有那行改回「有效」。
     */
    @Transactional
    public BuildingShareEntity share(String buildingId, String fromUserId, String toUserId) {
        BuildingEntity building = requireOwnedBy(buildingId, fromUserId);
        if (fromUserId.equals(toUserId)) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不能把建筑授权给自己");
        }
        userService.requireShopAccount(toUserId);

        LocalDateTime now = LocalDateTime.now();
        BuildingShareEntity share = shareRepository.findByBuildingIdAndToUserId(buildingId, toUserId)
                .orElseGet(() -> {
                    BuildingShareEntity created = new BuildingShareEntity();
                    created.setShareId(UserService.newId());
                    created.setBuildingId(buildingId);
                    created.setToUserId(toUserId);
                    created.setCreatedAt(now);
                    return created;
                });
        share.setFromUserId(building.getOwnerId());
        share.setStatus(ShelfStatuses.SHARE_ACTIVE);
        share.setUpdatedAt(now);
        return shareRepository.save(share);
    }

    /** 某个建筑的授权列表。只有所有者能看——授权是他给的。 */
    @Transactional(readOnly = true)
    public List<BuildingShareEntity> listShares(String buildingId, String userId) {
        requireOwnedBy(buildingId, userId);
        return shareRepository.findByBuildingIdOrderByCreatedAtAsc(buildingId);
    }

    /** 撤回授权。只有建筑当前所有者能撤回。 */
    @Transactional
    public BuildingShareEntity revoke(String buildingId, String shareId, String userId) {
        requireOwnedBy(buildingId, userId);
        BuildingShareEntity share = shareRepository.findById(shareId)
                .orElseThrow(() -> new BizException(ErrorCode.SHARE_NOT_FOUND));
        // 授权记录必须属于这个建筑，否则 (buildingId, shareId) 这组路径参数是矛盾的
        if (!share.getBuildingId().equals(buildingId)) {
            throw new BizException(ErrorCode.SHARE_NOT_FOUND);
        }
        share.setStatus(ShelfStatuses.SHARE_REVOKED);
        share.setUpdatedAt(LocalDateTime.now());
        return share;
    }

    /**
     * **被授权者放弃**这条复制授权（§12.2）。
     *
     * 与「撤回」落到**同一个状态**（`REVOKED`）：语义差别只在**谁发起的**——
     * 作者收回 vs 接收方不要了。库里不必为两者各存一个码值。
     *
     * 谁能调：
     * - **被授权者本人** → 允许（重复放弃是幂等的，还是 REVOKED）；
     * - 别人（包括作者——他该用 revoke）→ 看得见 `40302`、看不见 `40408`（§7.2 判法总纲）；
     * - 分享记录不存在、或不属于这个建筑 → `40404`。
     *
     * 放弃**不影响已经复制出来的副本**：副本是独立的新建筑（新 id、owner = 复制者），
     * 授权只是"能不能复制"的许可，收回了也拿不走已经拿到手的东西。
     */
    @Transactional
    public BuildingShareEntity abandon(String buildingId, String shareId, String userId) {
        BuildingShareEntity share = shareRepository.findById(shareId)
                // (buildingId, shareId) 必须自洽，否则这组路径参数是矛盾的
                .filter(s -> s.getBuildingId().equals(buildingId))
                .orElseThrow(() -> new BizException(ErrorCode.SHARE_NOT_FOUND));

        if (!share.getToUserId().equals(userId)) {
            // 不是被授权者：先过可见性，看得见才是 40302，看不见是 40408
            requireVisibleBy(buildingId, userId);
            throw new BizException(ErrorCode.NOT_OWNER, "只有被授权者本人能放弃这条授权");
        }

        share.setStatus(ShelfStatuses.SHARE_REVOKED);
        share.setUpdatedAt(LocalDateTime.now());
        return share;
    }

    /**
     * **有效授权** = 建筑**还没被删除**、分享状态为「有效」**且** 授权者等于建筑**当前**的所有者。
     *
     * 第二句就是「建筑转让之后旧授权自动失效」——判定放在**读取时**，所以它不依赖转让时
     * 有没有顺手清理数据（那条清理在 {@link #transfer} 里，只是数据卫生）。
     *
     * 第一句是 §12.2：**已删除的建筑不能授权 / 复制**。同样放在读取时判定，
     * 所以就算库里还留着一条看起来「有效」的授权行，被授权者也复制不了
     * （删除时顺手作废那些授权只是数据卫生，见 {@link #delete}）。
     */
    @Transactional(readOnly = true)
    public boolean hasEffectiveShare(BuildingEntity building, String userId) {
        if (BuildingStatuses.DELETED.equals(building.getStatus())) {
            return false;
        }
        return shareRepository.findByBuildingIdAndToUserId(building.getBuildingId(), userId)
                .filter(share -> ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus()))
                .filter(share -> share.getFromUserId().equals(building.getOwnerId()))
                .isPresent();
    }

    /**
     * 别人授权给我复制的建筑（校验：授权有效且授权者仍是当前所有者）。
     *
     * 刻意**复用 {@link #hasEffectiveShare}** 而不是把条件抄一遍：这样「已删除的建筑
     * 不能复制」这条口径只有一处实现，列表与复制动作不会漂移成两种判法。
     */
    @Transactional(readOnly = true)
    public List<BuildingDtos.CopyableBuildingView> listCopyable(String userId) {
        List<BuildingDtos.CopyableBuildingView> views = new ArrayList<>();
        for (BuildingShareEntity share : shareRepository.findByToUserIdOrderByCreatedAtDesc(userId)) {
            buildingRepository.findById(share.getBuildingId())
                    .filter(building -> hasEffectiveShare(building, userId))
                    .ifPresent(building -> views.add(new BuildingDtos.CopyableBuildingView(
                            building.getBuildingId(), building.getBuildingName(), building.getBuildingDesc(),
                            building.getOwnerId(), building.getDestructible(), building.getStatus(),
                            share.getShareId())));
        }
        return views;
    }

    // ---------- 复制 ----------

    /**
     * 复制成**自己的新建筑**：须有有效授权。
     *
     * 不能复制的人按 §7.2 判法总纲分两档：
     * - **不可见**（陌生人、授权已撤回 / 已因转让失效、**建筑已被删除**）→ **40408**
     *   ——403 等于承认这栋楼存在；
     * - **看得见但没有复制权**——即**所有者自己复制自己**（授权是给出去了才有的，
     *   所有者身上本来就没有授权记录）→ **40304**。语义收窄为「复制是给别人的」。
     *
     * 复制品是**独立的新建筑**：新 `building_id`、`owner_id` = 我、形状复制一份新格子。
     * **不记来源**——{@code T_BUILDING} 里没有「来源建筑」这一列，这里也刻意不往 `reserve_*`
     * 里塞来源 id：授权到期、原建筑被改/被停用/被删除，都不该影响我已经复制出来的东西。
     */
    @Transactional
    public BuildingEntity copy(String sourceBuildingId, String userId) {
        // 已删除的建筑对所有人不可见（§12.2：不能复制）→ 这里就 40408
        BuildingEntity source = requireLiveById(sourceBuildingId);
        if (!hasEffectiveShare(source, userId)) {
            if (!source.getOwnerId().equals(userId)) {
                throw new BizException(ErrorCode.BUILDING_NOT_FOUND, "建筑不存在或对调用方不可见");
            }
            throw new BizException(ErrorCode.BUILDING_NOT_SHARED);
        }

        LocalDateTime now = LocalDateTime.now();
        BuildingEntity copy = new BuildingEntity();
        copy.setBuildingId(UserService.newId());
        copy.setOwnerId(userId);
        copy.setBuildingName(source.getBuildingName());
        copy.setBuildingDesc(source.getBuildingDesc());
        copy.setDestructible(source.getDestructible());
        // 新建筑是全新的、启用的——源建筑是否停用不该把复制品也带成停用（契约没规定，
        // 但「复制品归我、能直接用」是复制这个动作的全部意义）
        copy.setStatus(BuildingStatuses.ENABLED);
        copy.setCreatedAt(now);
        copy.setUpdatedAt(now);
        buildingRepository.save(copy);

        List<BuildingCellEntity> copied = new ArrayList<>();
        for (BuildingCellEntity template : cellsOf(sourceBuildingId)) {
            BuildingCellEntity cell = new BuildingCellEntity();
            cell.setBuildingCellId(UserService.newId());
            cell.setBuildingId(copy.getBuildingId());
            cell.setRowNo(template.getRowNo());
            cell.setColNo(template.getColNo());
            cell.setCellType(template.getCellType());
            cell.setPassable(template.getPassable());
            cell.setMoveCost(template.getMoveCost());
            cell.setEffectDesc(template.getEffectDesc());
            cell.setIsEntrance(template.getIsEntrance());
            cell.setStatus(template.getStatus());
            cell.setCreatedAt(now);
            cell.setUpdatedAt(now);
            copied.add(cell);
        }
        cellRepository.saveAll(copied);
        return copy;
    }

    private void revokeAllShares(String buildingId) {
        LocalDateTime now = LocalDateTime.now();
        for (BuildingShareEntity share : shareRepository.findByBuildingIdOrderByCreatedAtAsc(buildingId)) {
            if (ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus())) {
                share.setStatus(ShelfStatuses.SHARE_REVOKED);
                share.setUpdatedAt(now);
            }
        }
    }
}
