package com.flyfish.prd.building;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.map.MapCellTypes;
import com.flyfish.prd.shelf.ShelfStatuses;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 建筑（定义侧）：建、改、启停、转让、授权、复制。
 *
 * 本类落地的口径（{@code docs/接口契约.md} §7.2）：
 * - **形状非空、局部坐标不重复、至少一个出入口**（否则 40002）——建建筑时一次验完；
 * - **形状不可改**：{@link #update} 只碰名称 / 说明 / 是否可摧毁，字符上就没有改形状的入口；
 * - **授权 / 撤回 / 复制**照 {@code shelf.ScenarioShareService} 的范式：
 *   授权是 upsert（唯一约束 {@code building_id, to_user_id}），**有效性在读取时判定**
 *   （状态为「有效」且授权者仍是当前所有者）——所以建筑转让之后旧授权自动失效，
 *   不依赖转让时有没有顺手清理数据。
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

    private final BuildingRepository buildingRepository;
    private final BuildingCellRepository cellRepository;
    private final BuildingShareRepository shareRepository;
    private final UserService userService;

    public BuildingService(BuildingRepository buildingRepository,
                           BuildingCellRepository cellRepository,
                           BuildingShareRepository shareRepository,
                           UserService userService) {
        this.buildingRepository = buildingRepository;
        this.cellRepository = cellRepository;
        this.shareRepository = shareRepository;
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
     * 形状校验：非空、局部坐标非负且不重复、至少一个出入口。
     *
     * 「至少一个出入口」单独用一个错误码（{@link ErrorCode#BUILDING_NEEDS_ENTRANCE}）——
     * 它是**业务规则**，而坐标重复/为空是参数错误，两者前端要给不同的提示。
     */
    private void assertShapeValid(List<BuildingDtos.CellSpec> cells) {
        if (cells == null || cells.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "建筑形状不能为空");
        }
        Set<String> seen = new HashSet<>();
        boolean hasEntrance = false;
        for (BuildingDtos.CellSpec spec : cells) {
            Integer row = spec.rowNo();
            Integer col = spec.colNo();
            if (row == null || col == null || row < 0 || col < 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "局部坐标必须是从 0 起的非负整数");
            }
            if (!seen.add(row + ":" + col)) {
                throw new BizException(ErrorCode.PARAM_INVALID, "同一建筑里局部坐标不可重复：" + row + "," + col);
            }
            assertFlag(spec.passable(), "passable");
            assertFlag(spec.isEntrance(), "isEntrance");
            if (spec.moveCost() != null && spec.moveCost() < 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "moveCost 不能为负");
            }
            if (Integer.valueOf(1).equals(spec.isEntrance())) {
                hasEntrance = true;
            }
        }
        if (!hasEntrance) {
            throw new BizException(ErrorCode.BUILDING_NEEDS_ENTRANCE,
                    "形状里至少有一个格子要标 isEntrance=1");
        }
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
        cell.setCellType(spec.cellType() == null || spec.cellType().isBlank()
                ? MapCellTypes.FLOOR : spec.cellType());
        cell.setPassable(spec.passable() == null ? DEFAULT_PASSABLE : spec.passable());
        cell.setMoveCost(spec.moveCost() == null ? DEFAULT_MOVE_COST : spec.moveCost());
        cell.setEffectDesc(spec.effectDesc());
        cell.setIsEntrance(spec.isEntrance() == null ? 0 : spec.isEntrance());
        cell.setStatus(BuildingStatuses.ENABLED);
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

    @Transactional(readOnly = true)
    public BuildingEntity requireById(String buildingId) {
        return buildingRepository.findById(buildingId)
                .orElseThrow(() -> new BizException(ErrorCode.BUILDING_NOT_FOUND));
    }

    /**
     * 写接口的入口：所有者放行；**看得见（持有有效授权）但不许写 → 40302；
     * 压根看不见 → 40408**。
     *
     * 这就是 §7.2 判法总纲「**不可见 → 404；看得见但不许写 → 403**」在**写接口**上的落地：
     * 建筑的可见面 = 所有者 + 持有有效授权的店家，其余人对这栋楼连"它存在"都不该知道，
     * 所以不能回 403。
     */
    @Transactional(readOnly = true)
    public BuildingEntity requireOwnedBy(String buildingId, String userId) {
        BuildingEntity building = requireById(buildingId);
        if (building.getOwnerId().equals(userId)) {
            return building;
        }
        if (hasEffectiveShare(building, userId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        throw new BizException(ErrorCode.BUILDING_NOT_FOUND, "建筑不存在或对调用方不可见");
    }

    /**
     * 读接口的入口，带可见性判定：**所有者或被有效授权者**。
     *
     * 看不到时返回 **404 而不是 403**（{@link ErrorCode#BUILDING_NOT_FOUND} 的口径就是
     * 「不存在**或对调用方不可见**」）——403 等于承认"这个建筑存在"。
     * 读接口与写接口的可见性口径完全一致（§7.2 判法总纲）。
     */
    @Transactional(readOnly = true)
    public BuildingEntity requireVisibleBy(String buildingId, String viewerId) {
        BuildingEntity building = requireById(buildingId);
        if (!building.getOwnerId().equals(viewerId) && !hasEffectiveShare(building, viewerId)) {
            throw new BizException(ErrorCode.BUILDING_NOT_FOUND);
        }
        return building;
    }

    @Transactional(readOnly = true)
    public List<BuildingEntity> listMine(String ownerId) {
        return buildingRepository.findByOwnerIdOrderByCreatedAtDesc(ownerId);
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
     * **有效授权** = 状态为「有效」**且** 授权者等于建筑**当前**的所有者。
     *
     * 后半句就是「建筑转让之后旧授权自动失效」——判定放在**读取时**，所以它不依赖转让时
     * 有没有顺手清理数据（那条清理在 {@link #transfer} 里，只是数据卫生）。
     * 与 {@code ScenarioShareService.effectiveShareTo} 是同一套判法，只是对象换成了建筑。
     */
    @Transactional(readOnly = true)
    public boolean hasEffectiveShare(BuildingEntity building, String userId) {
        return shareRepository.findByBuildingIdAndToUserId(building.getBuildingId(), userId)
                .filter(share -> ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus()))
                .filter(share -> share.getFromUserId().equals(building.getOwnerId()))
                .isPresent();
    }

    /** 别人授权给我复制的建筑（校验：授权有效且授权者仍是当前所有者）。 */
    @Transactional(readOnly = true)
    public List<BuildingDtos.CopyableBuildingView> listCopyable(String userId) {
        List<BuildingDtos.CopyableBuildingView> views = new ArrayList<>();
        for (BuildingShareEntity share : shareRepository.findByToUserIdOrderByCreatedAtDesc(userId)) {
            if (!ShelfStatuses.SHARE_ACTIVE.equals(share.getStatus())) {
                continue;
            }
            buildingRepository.findById(share.getBuildingId()).ifPresent(building -> {
                if (share.getFromUserId().equals(building.getOwnerId())) {
                    views.add(new BuildingDtos.CopyableBuildingView(
                            building.getBuildingId(), building.getBuildingName(), building.getBuildingDesc(),
                            building.getOwnerId(), building.getDestructible(), building.getStatus(),
                            share.getShareId()));
                }
            });
        }
        return views;
    }

    // ---------- 复制 ----------

    /**
     * 复制成**自己的新建筑**：须有有效授权。
     *
     * 不能复制的人按 §7.2 判法总纲分两档：
     * - **不可见**（陌生人，或授权已撤回 / 已因转让失效）→ **40408**——403 等于承认这栋楼存在；
     * - **看得见但没有复制权**——即**所有者自己复制自己**（授权是给出去了才有的，
     *   所有者身上本来就没有授权记录）→ **40304**。语义收窄为「复制是给别人的」。
     *
     * 复制品是**独立的新建筑**：新 `building_id`、`owner_id` = 我、形状复制一份新格子。
     * **不记来源**——{@code T_BUILDING} 里没有「来源建筑」这一列，这里也刻意不往 `reserve_*`
     * 里塞来源 id：授权到期或原建筑被改/被停用，都不该影响我已经复制出来的东西。
     */
    @Transactional
    public BuildingEntity copy(String sourceBuildingId, String userId) {
        BuildingEntity source = requireById(sourceBuildingId);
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
