package com.flyfish.prd.warehouse;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemEntity;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仓库（`T_WAREHOUSE` + `T_WAREHOUSE_ITEM`，批次 24 / D34，契约 §31）。
 *
 * 本类是「仓库」这块数据的**唯一服务入口**；`WarehouseTransferService`（取货到卡，另一个成员负责）
 * 复用这里的 {@link #takeOut} / {@link #receive} / {@link #ensureWarehouse}。
 *
 * ## 数据口径（§31.2，三条都别记错）
 *
 * 1. **每玩家一个仓库**：懒建——首次 GET / 发放 / 取货 / 调容量时按 `user_id` 取，没有就建一行
 *    （容量 {@value #DEFAULT_CAPACITY}）；`user_id` 的唯一索引是并发下的最终防线。
 * 2. **没有 `used_volume` 列**：已占体积 = `Σ(T_ITEM.volume × quantity)`，只算 `status = HELD` 的行，
 *    每次实时算（{@link #usedVolume}），不落库。
 * 3. **`T_WAREHOUSE_ITEM` 不建 `(warehouse_id, item_id)` 唯一索引**：不可堆叠物品允许同物品多行；
 *    可堆叠物品「同一仓库只保留一行」由本类保证，合并逻辑只在 {@link #putInto} 一处。
 *
 * ## 判序（顺序本身是判据）
 *
 * 管理端点（`adjustCapacity` / `grant`）统一先过**组闸** {@link #requireManagedPlayer}：
 * 目标不存在 → `40400`；目标不是 `PLAYER` → `40000`；非管理员走组闸（跨组 `40925`、
 * 两侧 NULL 视为同组、调用方 / 目标组停用 `40902`）；**管理员不受组限制**。
 * 组闸过了才判字段（容量范围 / 数量）与业务冲突（低于已占 `40926`、超容量 `40017`）。
 *
 * ## 操作日志（§31.4）
 *
 * **只有容量调整**写日志：`operator_id` = 调用者、`action_type = WAREHOUSE_CAPACITY_ADJUST`、
 * `target_type = USER`、`target_id` = 目标玩家、`detail = {"oldCapacity":…,"newCapacity":…}`，
 * 与容量修改**同一个事务**（`OperationLogService` 刻意不加事务注解，靠调用方的事务边界）。
 * 发放 / 搬运**不写**日志（§31.1「不做」）。
 */
@Service
public class WarehouseService {

    /** 新仓库的默认容量（§31.2：容量默认 100）。 */
    private static final int DEFAULT_CAPACITY = 100;

    /** 容量可调范围（§31.2 / §31.4：0~999）。 */
    private static final int MIN_CAPACITY = 0;
    private static final int MAX_CAPACITY = 999;

    /** `quantity` 缺省按 1 读（§31.4 发放一行：请求体里这一项是"可省"的）。 */
    private static final int DEFAULT_QUANTITY = 1;

    private final WarehouseRepository warehouseRepository;
    private final WarehouseItemRepository warehouseItemRepository;
    private final UserService userService;
    private final ShopGroupService shopGroupService;
    private final ItemService itemService;
    private final OperationLogService operationLogService;

    public WarehouseService(WarehouseRepository warehouseRepository,
                            WarehouseItemRepository warehouseItemRepository,
                            UserService userService,
                            ShopGroupService shopGroupService,
                            ItemService itemService,
                            OperationLogService operationLogService) {
        this.warehouseRepository = warehouseRepository;
        this.warehouseItemRepository = warehouseItemRepository;
        this.userService = userService;
        this.shopGroupService = shopGroupService;
        this.itemService = itemService;
        this.operationLogService = operationLogService;
    }

    // ---------- 读 ----------

    /**
     * 玩家本人仓库明细（`GET /api/warehouse`，§31.4 第一行）。
     *
     * 「仅 PLAYER」由控制器的方法级权限判（`@PreAuthorize("hasRole('PLAYER')")`），
     * 这里只按传入的 `playerUserId` 取数据——**首次访问会懒建**（§31.2），所以本方法不是只读事务。
     */
    @Transactional
    public WarehouseDtos.WarehouseView viewForPlayer(String playerUserId) {
        WarehouseEntity warehouse = ensureWarehouse(playerUserId);
        List<WarehouseItemEntity> rows = heldRows(warehouse.getWarehouseId());
        Map<String, ItemEntity> items = itemsOf(rows);
        return new WarehouseDtos.WarehouseView(
                warehouse.getWarehouseId(),
                warehouse.getUserId(),
                capacityOf(warehouse),
                usedVolume(rows, items),
                rows.stream()
                        .map(row -> WarehouseDtos.WarehouseItemView.of(row, items.get(row.getItemId())))
                        .toList());
    }

    /**
     * 仓库摘要 `{userId, capacity, usedVolume}`（`GET /api/warehouse/{userId}` 与调容量 / 发放的响应）。
     *
     * 组闸**不在这里**：它是管理端点的事，由控制器先调 {@link #requireManagedPlayer}，
     * 或由 {@link #adjustCapacity} / {@link #grant} 自己先过闸（见类注释的判序）。
     * 懒建与否不影响组闸——组闸只看用户行。
     */
    @Transactional
    public WarehouseDtos.WarehouseSummary summaryForPlayer(String playerUserId) {
        return summary(ensureWarehouse(playerUserId));
    }

    // ---------- 管理动作 ----------

    /**
     * 调整容量（`PUT /api/warehouse/{userId}/capacity`，§31.4 第三行）。
     *
     * 判序：组闸（40400 / 40000 / 40925 / 40902）→ 范围 `0 ≤ capacity ≤ 999`（`40000`）
     * → 低于当前已占体积（`40926`）→ 写入 + 写 1 行操作日志（同一事务）。
     *
     * 「调整」是一个写动作，**每次都写日志**——即使新旧值相同（值 = 调用方确实执行了一次调整，
     * 日志要能回答"谁在什么时候把这个玩家的容量调成了多少"）。契约没有"空操作不记"的口径。
     */
    @Transactional
    public WarehouseDtos.WarehouseSummary adjustCapacity(String operatorId,
                                                         boolean admin,
                                                         String targetUserId,
                                                         int capacity) {
        UserEntity target = requireManagedPlayer(operatorId, admin, targetUserId);

        if (capacity < MIN_CAPACITY || capacity > MAX_CAPACITY) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "capacity 必须在 " + MIN_CAPACITY + "~" + MAX_CAPACITY + " 之间，当前 " + capacity);
        }

        WarehouseEntity warehouse = ensureWarehouse(target.getUserId());
        int oldCapacity = capacityOf(warehouse);
        long used = usedVolumeAndItems(warehouse).usedVolume();
        if (capacity < used) {
            throw new BizException(ErrorCode.WAREHOUSE_CAPACITY_BELOW_USED,
                    "目标容量 " + capacity + " 低于当前已占体积 " + used);
        }

        warehouse.setCapacity(capacity);
        warehouse.setUpdatedAt(LocalDateTime.now());
        warehouseRepository.save(warehouse);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("oldCapacity", oldCapacity);
        detail.put("newCapacity", capacity);
        operationLogService.record(
                operatorId,
                OperationLogActions.WAREHOUSE_CAPACITY_ADJUST,
                OperationLogActions.TARGET_USER,
                target.getUserId(),
                detail);

        return summary(warehouse);
    }

    /**
     * 发放物品到玩家仓库（`POST /api/warehouse/{userId}/items`，§31.4 第四行）。
     *
     * 判序：组闸 → 物品存在（`40415`）/ 启用（`40000`）→ 数量（`≥ 1`；不可堆叠必须等于 1 → `40000`）
     * → 可堆叠合并单行 / 不可堆叠新开一行 → 发放后体积超容量（`40017`）。
     *
     * 失败时一行都不动：容量先算后写（{@link #putInto}），「先判后写」在结构上成立，
     * 事务回滚只是第二道保险。
     */
    @Transactional
    public WarehouseDtos.WarehouseSummary grant(String operatorId,
                                                boolean admin,
                                                String targetUserId,
                                                String itemId,
                                                Integer quantity) {
        UserEntity target = requireManagedPlayer(operatorId, admin, targetUserId);

        ItemEntity item = itemService.requireEnabled(itemId);
        int qty = quantity == null ? DEFAULT_QUANTITY : quantity;
        if (qty < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "quantity 必须 ≥ 1");
        }
        if (!isStackable(item) && qty != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不可堆叠物品的 quantity 必须等于 1");
        }

        WarehouseEntity warehouse = ensureWarehouse(target.getUserId());
        putInto(warehouse, item, qty);
        return summary(warehouse);
    }

    // ---------- 给搬运模块（WarehouseTransferService）的入口 ----------

    /**
     * 懒建 / 取仓库（§31.2）：按 `user_id` 取，没有就建一行（容量 {@value #DEFAULT_CAPACITY}）。
     *
     * **幂等**：已有就原样返回，不改容量、不改时间戳。并发下由唯一索引
     * `uq_t_warehouse_user_id` 兜底（本批不额外处理竞态：同一玩家的两个首次请求极罕见，
     * 真撞了会以数据库约束违例的形式暴露，而不是悄悄建出两行）。
     */
    @Transactional
    public WarehouseEntity ensureWarehouse(String playerUserId) {
        return warehouseRepository.findByUserId(playerUserId)
                .orElseGet(() -> warehouseRepository.save(WarehouseEntity.create(
                        UserService.newId(), playerUserId, DEFAULT_CAPACITY, LocalDateTime.now())));
    }

    /**
     * 从仓库取货到卡（源一侧，§31.4 第五行）：校验 → 扣数量（归零 → `REMOVED`）→ 返回物品 id。
     *
     * 校验：仓库行必须**属于调用者本人**且 `HELD`（否则 `40420`，不暴露该行是否存在）；
     * `quantity` 必须在 `1..仓库行数量`（否则 `40000`）。
     *
     * 本方法**只扣不减卡**：调用方必须在**同一个事务**里把物品加到角色卡
     * （「扣源 + 加目标」守恒，应用层校验第 44 条）；调用方失败时整笔回滚，扣减一起撤销。
     * 因此本方法照常标 `@Transactional`（默认 `REQUIRED`）：从调用方的事务里进来会加入同一个事务。
     */
    @Transactional
    public WarehouseDtos.TakenItem takeOut(String playerUserId, String warehouseItemId, int quantity) {
        WarehouseItemEntity row = warehouseItemRepository.findById(warehouseItemId)
                .orElseThrow(() -> new BizException(ErrorCode.WAREHOUSE_ITEM_NOT_FOUND));
        WarehouseEntity warehouse = (row.getWarehouseId() == null)
                ? null
                : warehouseRepository.findById(row.getWarehouseId()).orElse(null);
        if (warehouse == null
                || !playerUserId.equals(warehouse.getUserId())
                || !HoldStatuses.HELD.equals(row.getStatus())) {
            throw new BizException(ErrorCode.WAREHOUSE_ITEM_NOT_FOUND);
        }

        int available = quantityOf(row);
        if (quantity < 1 || quantity > available) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "quantity 必须在 1~" + available + " 之间");
        }

        LocalDateTime now = LocalDateTime.now();
        if (quantity == available) {
            // 归零 → REMOVED（不物理删除：留痕，§31.2）。数量写成 0，与契约「扣数量（归零）」一致
            row.setQuantity(0);
            row.setStatus(HoldStatuses.REMOVED);
        } else {
            row.setQuantity(available - quantity);
        }
        row.setUpdatedAt(now);
        warehouseItemRepository.save(row);
        return new WarehouseDtos.TakenItem(row.getItemId());
    }

    /**
     * 回仓库（目标一侧，§31.5 卸下 / 移除「玩家卡 → 回仓库」用）。
     *
     * 判序：物品存在（`40415`——回仓路径拿到的是卡上已有的物品 id，正常情况下必然存在）
     * → 数量 → 容量（不足 → `40017`，整笔回滚由调用方事务负责）→ 合并 / 新行。
     *
     * **刻意不校验「物品启用」**：卡上的东西可能是在物品被停用之前拿到的，回仓不能把它困住
     * （`grant` 才校验启用——那是"新发一件东西"，§31.4 原文只对发放写了启用）。
     *
     * 与 {@link #takeOut} 一样，`@Transactional` 默认 `REQUIRED`：从调用方的事务里进来会加入同一个事务。
     */
    @Transactional
    public void receive(String playerUserId, String itemId, int quantity) {
        ItemEntity item = itemService.requireItem(itemId);
        if (quantity < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "quantity 必须 ≥ 1");
        }
        if (!isStackable(item) && quantity != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不可堆叠物品的 quantity 必须等于 1");
        }

        WarehouseEntity warehouse = ensureWarehouse(playerUserId);
        putInto(warehouse, item, quantity);
    }

    // ---------- 给交易模块（TradeService）的入口（批次 25 / D41） ----------

    /**
     * 仓库内某物品的 **HELD 数量合计**（§32.5：货币也是物品，持有量一律按仓库行数量合计，没有余额表）。
     *
     * 仓库不存在（从未懒建）时按 **0** 算——查询不是写动作，不该为了一个「够不够」的判断连带建仓库；
     * 调用方（交易判序）拿到 0 后按业务码拒绝（`40927` 货币不足 / `40928` 物品不足）。
     *
     * `@Transactional(readOnly = true)` 只读：本方法不写任何行。
     */
    @Transactional(readOnly = true)
    public int quantityOf(String playerUserId, String itemId) {
        if (itemId == null) {
            return 0;
        }
        WarehouseEntity warehouse = warehouseRepository.findByUserId(playerUserId).orElse(null);
        if (warehouse == null) {
            return 0;
        }
        int sum = 0;
        for (WarehouseItemEntity row : heldRows(warehouse.getWarehouseId())) {
            if (itemId.equals(row.getItemId())) {
                sum += quantityOf(row);
            }
        }
        return sum;
    }

    /**
     * 从仓库扣物品（§32.5：购买付币 / 出售扣物 / P2P 双方扣源共用）：**跨行扣减**，归零行置 `REMOVED`。
     *
     * 与 {@link #takeOut} 的分工：`takeOut` 是「按**单条仓库行**扣」（取货到卡，先判行属本人），
     * 本方法按**物品**扣（交易只认「仓库里一共还有多少」），归属由调用方保证（传进来的就是本人 userId）。
     *
     * 判序：`quantity < 1` → `40000`；`Σ HELD 数量 < quantity` → **`TRADE_ITEM_INSUFFICIENT`(40928)**；
     * 足够才逐行扣（按创建时间顺序；整行扣完 → 数量 0 + `REMOVED`，不物理删）。
     * **不做部分扣减**：不足时一行都不动（异常上抛，调用方事务不用回滚出半笔扣减）。
     *
     * 与 {@link #receive} 一样 `@Transactional` 默认 `REQUIRED`：从交易服务的事务里进来会加入同一个事务。
     */
    @Transactional
    public void deduct(String playerUserId, String itemId, int quantity) {
        if (quantity < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "quantity 必须 ≥ 1");
        }
        int available = quantityOf(playerUserId, itemId);
        if (itemId == null || available < quantity) {
            throw new BizException(ErrorCode.TRADE_ITEM_INSUFFICIENT,
                    "仓库内该物品数量不足：需要 " + quantity + "，持有 " + available);
        }

        WarehouseEntity warehouse = warehouseRepository.findByUserId(playerUserId).orElse(null);
        if (warehouse == null) {
            // available ≥ quantity ≥ 1 已蕴含仓库与持有行存在；防御性兜底，避免 NPE 掉成 500
            throw new BizException(ErrorCode.TRADE_ITEM_INSUFFICIENT);
        }
        LocalDateTime now = LocalDateTime.now();
        int remaining = quantity;
        for (WarehouseItemEntity row : heldRows(warehouse.getWarehouseId())) {
            if (remaining == 0) {
                break;
            }
            if (!itemId.equals(row.getItemId())) {
                continue;
            }
            int rowQuantity = quantityOf(row);
            if (rowQuantity <= remaining) {
                row.setQuantity(0);
                row.setStatus(HoldStatuses.REMOVED);
                remaining -= rowQuantity;
            } else {
                row.setQuantity(rowQuantity - remaining);
                remaining = 0;
            }
            row.setUpdatedAt(now);
            warehouseItemRepository.save(row);
        }
    }

    // ---------- 组闸（应用层校验第 46 条） ----------

    /**
     * 管理端点的组闸 + 目标校验（§31.3）：目标必须是**存在的 PLAYER**，非管理员还要过组闸。
     *
     * 判序：目标不存在 → `40400`；目标不是 `PLAYER`（店家 / 管理员）→ `40000`；
     * 非管理员：跨组 → `40925`；调用方 / 目标组已停用 → `40902`。
     *
     * 「两侧 `group_id` 都为 NULL 视为同组」只为兼容历史 / 测试数据（真实注册与建店家都强制选组，
     * 校验第 42 条）——**只有一侧为 NULL 是不同组**，NULL 不是通配符（与 `CampaignService.addMember`
     * 的 43 条同源口径）。
     *
     * 管理员**不受组限制**：管理员不属于任何组（`group_id` 恒为 NULL），组闸对他没有可判的东西。
     * 因此目标所在组停用也不拦管理员——§31.3 的原话是「管理员不受组限制（管理员不属于组）」。
     *
     * 抽成 public 方法是为了让 `GET /api/warehouse/{userId}`（只读摘要）也能复用同一道闸——
     * 摘要与调容量 / 发放必须给出**同一个**「能不能看 / 能不能动这个玩家」的答案。
     */
    @Transactional(readOnly = true)
    public UserEntity requireManagedPlayer(String operatorId, boolean admin, String targetUserId) {
        UserEntity target = userService.requireById(targetUserId);
        if (!Roles.PLAYER.equals(target.getUserType())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "目标账号必须是玩家");
        }
        if (admin) {
            return target;
        }

        UserEntity operator = userService.requireById(operatorId);
        String callerGroup = operator.getGroupId();
        String targetGroup = target.getGroupId();
        if (!sameGroup(callerGroup, targetGroup)) {
            throw new BizException(ErrorCode.SHOP_GROUP_MISMATCH);
        }
        if (callerGroup != null) {
            shopGroupService.requireEnabledGroup(callerGroup);
        }
        if (targetGroup != null) {
            shopGroupService.requireEnabledGroup(targetGroup);
        }
        return target;
    }

    // ---------- 内部：落库 ----------

    /**
     * 把物品放进仓库（发放与回仓共用；**先算后写**）。
     *
     * 容量校验用「已占体积 + 本次体积 × 数量」与容量比；超了直接抛 `40017`，
     * 此时还没写任何一行（合并行也只是算完没改）。合并落点只在这里判：
     * 可堆叠物品找同仓库同物品的 HELD 行累加，不可堆叠物品恒开新行。
     */
    private void putInto(WarehouseEntity warehouse, ItemEntity item, int quantity) {
        List<WarehouseItemEntity> rows = heldRows(warehouse.getWarehouseId());
        Map<String, ItemEntity> items = itemsOf(rows);
        long after = usedVolume(rows, items) + (long) volumeOf(item) * quantity;
        int capacity = capacityOf(warehouse);
        if (after > capacity) {
            throw new BizException(ErrorCode.WAREHOUSE_CAPACITY_EXCEEDED,
                    "仓库容量 " + capacity + "，本次之后已占体积 " + after);
        }

        LocalDateTime now = LocalDateTime.now();
        WarehouseItemEntity existing = isStackable(item)
                ? warehouseItemRepository.findFirstByWarehouseIdAndItemIdAndStatusOrderByCreatedAtAsc(
                        warehouse.getWarehouseId(), item.getItemId(), HoldStatuses.HELD).orElse(null)
                : null;
        if (existing != null) {
            existing.setQuantity(quantityOf(existing) + quantity);
            existing.setUpdatedAt(now);
            warehouseItemRepository.save(existing);
            return;
        }

        WarehouseItemEntity row = WarehouseItemEntity.create(UserService.newId(), now);
        row.setWarehouseId(warehouse.getWarehouseId());
        row.setItemId(item.getItemId());
        row.setQuantity(quantity);
        warehouseItemRepository.save(row);
    }

    private WarehouseDtos.WarehouseSummary summary(WarehouseEntity warehouse) {
        UsedVolume used = usedVolumeAndItems(warehouse);
        return new WarehouseDtos.WarehouseSummary(
                warehouse.getUserId(), capacityOf(warehouse), used.usedVolume());
    }

    // ---------- 内部：计算 ----------

    /** 某仓库「持有中」的行（明细 / 已占体积 / 合并落点都只看它）。 */
    private List<WarehouseItemEntity> heldRows(String warehouseId) {
        return warehouseItemRepository.findByWarehouseIdAndStatusOrderByCreatedAtAscWarehouseItemIdAsc(
                warehouseId, HoldStatuses.HELD);
    }

    /** 一次取一批物品定义（避免逐行查库）。 */
    private Map<String, ItemEntity> itemsOf(List<WarehouseItemEntity> rows) {
        return itemService.itemsById(rows.stream().map(WarehouseItemEntity::getItemId).toList());
    }

    /** 仓库的已占体积与行（容量调整要先算它再判 40926）。 */
    private UsedVolume usedVolumeAndItems(WarehouseEntity warehouse) {
        List<WarehouseItemEntity> rows = heldRows(warehouse.getWarehouseId());
        return new UsedVolume(usedVolume(rows, itemsOf(rows)));
    }

    /**
     * 已占体积 `Σ(T_ITEM.volume × quantity)`，只算 HELD 行（§31.2 / 校验第 45 条）。
     *
     * 已移除的行不计（它们不占地方）；引用的物品定义不在时按体积 0 算，不让一个坏引用炸掉整张页面
     * （与 `CharacterItemService.looseVolume` 同一条防御）。
     */
    private static long usedVolume(List<WarehouseItemEntity> rows, Map<String, ItemEntity> items) {
        long sum = 0;
        for (WarehouseItemEntity row : rows) {
            ItemEntity item = items.get(row.getItemId());
            if (item == null) {
                continue;
            }
            sum += (long) volumeOf(item) * quantityOf(row);
        }
        return sum;
    }

    // ---------- 内部：小工具 ----------

    private static boolean sameGroup(String callerGroup, String targetGroup) {
        if (callerGroup == null && targetGroup == null) {
            return true;
        }
        return callerGroup != null && callerGroup.equals(targetGroup);
    }

    private static boolean isStackable(ItemEntity item) {
        return item.getStackable() != null && item.getStackable() == 1;
    }

    private static int volumeOf(ItemEntity item) {
        return item.getVolume() == null ? 0 : item.getVolume();
    }

    private static int capacityOf(WarehouseEntity warehouse) {
        return warehouse.getCapacity() == null ? DEFAULT_CAPACITY : warehouse.getCapacity();
    }

    private static int quantityOf(WarehouseItemEntity row) {
        return row.getQuantity() == null ? 0 : row.getQuantity();
    }

    /** 已占体积（单值包装，便于在多个方法间传递同一口径）。 */
    private record UsedVolume(long usedVolume) {
    }
}
