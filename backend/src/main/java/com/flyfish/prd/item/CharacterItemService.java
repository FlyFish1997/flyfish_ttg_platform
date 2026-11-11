package com.flyfish.prd.item;

import com.flyfish.prd.character.CharacterCapService;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import com.flyfish.prd.warehouse.WarehouseService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 角色持有物品（`T_CHARACTER_ITEM`，契约 §26.3；契约 §31 按 §31.5 改造玩家卡行为）。
 *
 * ## 权限：操作者 = 卡主
 *
 * NPC 卡主是店家、玩家卡主是玩家，**两类卡共用这一套规则**——所以入口统一用
 * {@link CharacterService#requireOwnedByAnyKind}（写）/ {@code requireVisibleToAnyKind}（读），
 * 不在这里自己读卡判类别（那会变成第二份「角色卡谁能操作」的真源，见 {@code CharacterService} 类注释）。
 *
 * - 卡不存在 / 类别不是已知两种 / **不是卡主的卡看不到** → `40406`（读）；
 * - 卡存在但不是卡主还要写 → `40302`；
 * - 记录不属于这个角色 → `40416`（「引用的对象必须真实存在」，校验第 8 条）。
 *
 * ## 契约 §31：玩家卡与 NPC 卡在「物品从哪来 / 回哪去」上分岔（§31.5）
 *
 * 「玩家卡 / NPC 卡」按**卡主的 `user_type`** 判（{@link #isPlayerCard}）：卡主是玩家 → 玩家卡，
 * 卡主是店家 / 管理员 → NPC 卡。这与项目一贯的「NPC 卡主是店家、玩家卡主是玩家」框架一致。
 *
 * - **加物品**（{@code POST /api/characters/{id}/items}）：玩家卡 → `40000`
 *   （「玩家卡物品只能从仓库取出」，校验第 44 条）；NPC 卡行为不变。玩家卡加物品的唯一通道是
 *   仓库取货（{@link #addFromWarehouse}，由 {@code WarehouseTransferService} 在同一事务里调）；
 * - **卸下**：清槽后按散放规则复核（§31.5）——
 *   背包 → **散放豁免**（它自己就是容量真源，不需要另有一件背包容纳它），但仍按契约 §26 的
 *   `40016` 守卫：卡上还有散放物品时不能卸下它。非背包物品 → 必须有已装备背包（`40013`）、
 *   散放体积（含本件）≤ 容量（`40014`）；**玩家卡**在这两种拒绝情形下不报错、自动改道
 *   `warehouseService.receive(...)` 回仓库（卡上行 `REMOVED` + 清槽，仓库不足 `40017` 整笔回滚）；
 *   **NPC 卡**保持报错。
 * - **移除**：玩家卡 → 回仓库（可堆叠合并，不足 `40017` 整笔回滚）；NPC 卡 → 原「丢弃」语义。
 *   背包的 `40016` 守卫两类卡都保留（§31.5 的「原语义」）。
 *
 * ## 加物品的校验顺序（§26.3，顺序本身是判据）
 *
 * 1. 角色卡存在且是调用者的（`40406` / `40302`）；
 * 2. 物品存在（`40415`）、**必须启用**（`40000`）；
 * 3. `quantity ≥ 1`；`stackable = 0` 时 `quantity` 必须等于 1（`40000`）；
 * 4. **可堆叠物品合并单行**（校验第 11 条）：同一角色同一物品已有「持有中」的行 → 数量累加；
 * 5. **背包前置**（校验第 10 条）：这一行是散放（`equip_slot` 为空）。角色没装备背包时
 *    **背包类物品豁免**（否则永远没法起步），其它类型 → `40013`；
 * 6. **体积上限**（校验第 17 条）：有背包时，散放体积之和（含本次增加量）≤ 背包 `capacity`
 *    → 超出 → `40014`；没背包时只允许「背包类物品散放」，**不校验容量**（没有容量真源可校验）。
 *
 * 第 4 步的"合并"用的是**先算后判**：先算出合并后的状态，过完 5 / 6 再落库，
 * 于是失败时一行都没动（事务回滚只是第二道保险）。
 *
 * ## 装备（校验第 9 条 + Q-29 + 校验第 65 条）
 *
 * 行必须是「持有中」；`equipSlot` 取字典 `EQUIP_SLOT` 且非空；可堆叠物品不得上槽（`40015`）；
 * 槽位与类型 / 部位匹配（`40011`）；该槽已有物品（`40923`）。
 *
 * 槽位匹配规则（§5.4 第 8 条）：手部槽只放**武器**；头 / 上身 / 下身槽只放**对应部位**的防具
 * （`armor_part` 与槽位码值同名，见 {@link ArmorParts}）；背包槽只放**背包**。
 * 「两把单手武器可同时装备」靠左右手两个槽天然成立。
 *
 * ##：手持方式的两槽占用（契约 §49.3 / 应用层校验第 65 条）
 *
 * 武器按 `T_ITEM.hand_hold_mode`（{@link HandHoldModes}）判两槽，判定是**推导**出来的，
 * **不写第二行、不加「占用」列**：
 *
 * - **双手武器**（`TWO_HAND`）：装备到左 / 右手时要求**两个手部槽都空**（该角色没有持有中的手部行），
 *   否则 `40923`；落库仍**一行**，`equip_slot` = 传入的那个槽；
 * - **单手武器**（`ONE_HAND`，武器的缺省值）：要求目标槽空（既有 40923 检查）**且**该角色没有
 *   已装备的双手武器（不存在 `hand_hold_mode = TWO_HAND` 的持有中手部行），否则 `40923`；
 * - 「另一手被占」由「存在 `TWO_HAND` 手部行」推导，**不写第二行、不加占用列**；
 *   卸下 / 移除双手武器只清该行槽位，两槽即都空（既有清槽逻辑不动）；
 * - 散放 / 背包槽与单手同规则（它们本来就不在手部槽里，本条不影响）；
 * - 定义改 `handHoldMode` **不改任何已装备行**（没有按行快照，§49.7 明确不加占用列）：
 *   两槽判定在**装备那一刻**读当前定义，已装备行只按既有清槽逻辑变化——效力边界见 §49.3 第 5 条。
 *
 * ## 卸下 / 移除
 *
 * - 卸下 = `equip_slot` 清空，回到散放（契约 §31 起清槽后要按散放规则复核，见上）；
 * - 移除 = `status = REMOVED` **且同时清空 `equip_slot`**——唯一索引 `uq_t_character_item_slot`
 *   不带 status，不清槽会把那个槽永久占死；
 * - 卸下 / 移除的是**已装备的背包**、且角色还有散放物品 → `40016`（那些物品失去容量真源）；
 *   移除**散放**的背包不受这条限制（它本来就不提供容量）。
 */
@Service
public class CharacterItemService {

    /** `quantity` 缺省按 1 读（契约 §26.3：请求体里这一项是"可省"的，必填的是物品）。 */
    private static final int DEFAULT_QUANTITY = 1;

    private final CharacterItemRepository repository;
    private final CharacterService characterService;
    private final ItemService itemService;
    private final DictService dictService;
    private final UserService userService;
    private final WarehouseService warehouseService;
    /**
     * 生命 / 精神上限公式的唯一实现（批次 96，契约 §89.2 第 5 行）：
     * 装备 / 卸下 / 移除物品会改变「常驻三路修正（物品这一路）」→ 必须重算两列。
     */
    private final CharacterCapService capService;

    public CharacterItemService(CharacterItemRepository repository,
                                CharacterService characterService,
                                ItemService itemService,
                                DictService dictService,
                                UserService userService,
                                WarehouseService warehouseService,
                                CharacterCapService capService) {
        this.repository = repository;
        this.characterService = characterService;
        this.itemService = itemService;
        this.dictService = dictService;
        this.userService = userService;
        this.warehouseService = warehouseService;
        this.capService = capService;
    }

    // ---------- 读 ----------

    /**
     * 持有列表 + 汇总（GET，卡主）。
     *
     * 非卡主走**读入口** → `40406`：别人的角色卡上的东西对当前调用方不可见
     * （§26.1「不可见 → 40406」；与 {@code CharacterService} 的读 / 写两个入口同一条分工）。
     */
    @Transactional(readOnly = true)
    public ItemDtos.CharacterItemsView list(String characterId, String userId) {
        characterService.requireVisibleToAnyKind(characterId, userId);

        List<CharacterItemEntity> rows = heldRows(characterId);
        Map<String, ItemEntity> items = itemService.itemsById(
                rows.stream().map(CharacterItemEntity::getItemId).toList());

        ItemEntity equippedBackpack = equippedBackpack(rows, items);
        long looseVolume = looseVolume(rows, items);
        List<ItemDtos.CharacterItemView> views = rows.stream()
                .map(row -> ItemDtos.CharacterItemView.of(row, items.get(row.getItemId())))
                .toList();

        return new ItemDtos.CharacterItemsView(
                equippedBackpack == null ? null : equippedBackpack.getCapacity(),
                looseVolume,
                views);
    }

    // ---------- 加物品 ----------

    /**
     * 加物品（POST，卡主）：新加的行一律**散放**（装备是另一个动作）。
     *
     * （契约 §31.5）：**玩家卡直接加物品 → `40000`**（「玩家卡物品只能从仓库取出」）；
     * NPC 卡行为不变。玩家卡的物品只能经仓库取货进入（{@link #addFromWarehouse}）。
     */
    @Transactional
    public ItemDtos.CharacterItemView add(String characterId,
                                          String userId,
                                          ItemDtos.AddItemRequest request) {
        // 1. 角色卡存在且是调用者的：40406 / 40302（先判归属，别拿别人的卡探测账号类型）
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        // 契约 §31：玩家卡没有「凭空加物品」这条通道（校验第 44 条）
        requireNpcCard(character, "玩家卡物品只能从仓库取出");

        // 2. 物品存在（40415）且启用（40000）
        ItemEntity item = itemService.requireEnabled(request.itemId());

        CharacterItemEntity row = append(characterId, item, request.quantity());
        return ItemDtos.CharacterItemView.of(row, item);
    }

    /**
     * **仓库取货落卡**（§31.4，契约 §31）：由 {@code WarehouseTransferService} 在**同一事务**里
     * 先 `takeOut` 扣仓库、再调这里加卡。
     *
     * 校验与 {@link #add} 的第 2–6 步完全一致（物品启用、数量、可堆叠合并、背包前置、体积上限），
     * **只是不检查仓库**——仓库的扣减 / 归属校验由搬运服务负责（扣源 + 加目标，校验第 44 条）。
     * 返回与 `GET /api/characters/{id}/items` 同形状的视图。
     */
    @Transactional
    public ItemDtos.CharacterItemsView addFromWarehouse(String characterId,
                                                        String userId,
                                                        String itemId,
                                                        int quantity) {
        characterService.requireOwnedByAnyKind(characterId, userId);
        ItemEntity item = itemService.requireEnabled(itemId);
        append(characterId, item, quantity);
        return list(characterId, userId);
    }

    /**
     * 加一行的**唯一实现**（校验第 3–6 步 + 落库）：调用方已做完归属 / 物品启用校验。
     *
     * 先算后判，失败时一行都没动；返回落库后的行。
     */
    private CharacterItemEntity append(String characterId, ItemEntity item, Integer requestedQuantity) {
        // 3. 数量：≥ 1；不可堆叠只能 1
        Integer quantity = requestedQuantity == null ? DEFAULT_QUANTITY : requestedQuantity;
        if (quantity < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "quantity 必须 ≥ 1");
        }
        boolean stackable = isStackable(item);
        if (!stackable && quantity != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不可堆叠物品的 quantity 必须等于 1");
        }

        // 4. 可堆叠物品的合并落点（校验第 11 条）：同一角色同一物品只保留一行
        CharacterItemEntity existing = stackable
                ? repository.findFirstByCharacterIdAndItemIdAndStatusOrderByCreatedAtAsc(
                        characterId, item.getItemId(), HoldStatuses.HELD).orElse(null)
                : null;
        if (existing != null && existing.getEquipSlot() != null) {
            // 唯一约束不带 status，让可堆叠物品上了槽就已经是坏数据；继续合并会把两件事混成一件
            throw new BizException(ErrorCode.STACKABLE_CANNOT_EQUIP);
        }

        // 5 / 6. 背包前置 + 体积上限（只对散放行；新行恒散放，合并行已确认散放）
        List<CharacterItemEntity> rows = heldRows(characterId);
        Map<String, ItemEntity> items = itemService.itemsById(
                rows.stream().map(CharacterItemEntity::getItemId).toList());
        ItemEntity equippedBackpack = equippedBackpack(rows, items);
        if (equippedBackpack == null && !ItemTypes.BACKPACK.equals(item.getItemType())) {
            throw new BizException(ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM);
        }
        if (equippedBackpack != null) {
            long after = looseVolume(rows, items) + (long) itemVolume(item) * quantity;
            int capacity = equippedBackpack.getCapacity() == null ? 0 : equippedBackpack.getCapacity();
            if (after > capacity) {
                throw new BizException(ErrorCode.BACKPACK_CAPACITY_EXCEEDED,
                        "背包容量 " + capacity + "，本次之后散放体积 " + after);
            }
        }

        // 落库：已有行累加，否则新开一行（散放）
        LocalDateTime now = LocalDateTime.now();
        CharacterItemEntity row;
        if (existing != null) {
            existing.setQuantity(existing.getQuantity() + quantity);
            existing.setUpdatedAt(now);
            row = repository.save(existing);
        } else {
            row = CharacterItemEntity.create(UserService.newId(), now);
            row.setCharacterId(characterId);
            row.setItemId(item.getItemId());
            row.setQuantity(quantity);
            row = repository.save(row);
        }
        return row;
    }

    // ---------- 装备 / 卸下 / 移除 ----------

    /** 装备到六槽之一（POST，卡主）。 */
    @Transactional
    public ItemDtos.CharacterItemView equip(String characterId,
                                            String userId,
                                            String characterItemId,
                                            ItemDtos.EquipItemRequest request) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterItemEntity row = requireRow(characterId, characterItemId);
        // 行必须是「持有中」：已移除的记录不能再操作（状态冲突，不是"不存在"）
        requireHeld(row);

        ItemEntity item = itemService.requireItem(row.getItemId());
        String equipSlot = blankToNull(request.equipSlot());
        if (equipSlot == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "equipSlot 必填");
        }
        dictService.requireCode(EquipSlots.DICT_TYPE, equipSlot, "equipSlot");

        // Q-29：可堆叠物品不得上装备槽
        if (isStackable(item)) {
            throw new BizException(ErrorCode.STACKABLE_CANNOT_EQUIP);
        }

        // 已经在这一个槽上 → 幂等成功（重复装备同一件不该报"槽被占"）
        if (equipSlot.equals(row.getEquipSlot())) {
            return ItemDtos.CharacterItemView.of(row, item);
        }

        // 校验第 9 条：槽位与类型 / 部位匹配
        assertSlotMatches(item, equipSlot);

        // 6.5 （契约 §49.3 / 校验第 65 条）：武器按手持方式判两槽占用。
        //     同槽幂等已在上面的分支返回，所以走到这里一定是「要占一个新槽」。
        if (ItemTypes.WEAPON.equals(item.getItemType())) {
            assertHandHoldAllows(characterId, item);
        }

        // 该槽已有物品（40923）：先把业务码给出，唯一约束是并发下的最终防线
        repository.findFirstByCharacterIdAndEquipSlotOrderByCreatedAtAsc(characterId, equipSlot)
                .filter(other -> !other.getCharacterItemId().equals(row.getCharacterItemId()))
                .ifPresent(other -> {
                    throw new BizException(ErrorCode.EQUIP_SLOT_OCCUPIED);
                });

        row.setEquipSlot(equipSlot);
        row.setUpdatedAt(LocalDateTime.now());
        try {
            // saveAndFlush：把唯一约束违例**当场**变成异常，好在下面翻成 40923，
            // 而不是等提交时炸出一句看不懂的 500（与 MapService 建图同一条做法）
            repository.saveAndFlush(row);
        } catch (DataIntegrityViolationException ex) {
            throw new BizException(ErrorCode.EQUIP_SLOT_OCCUPIED);
        }
        // 批次 96（契约 §89.2 第 5 行）：装备会改变常驻三路修正里的「物品」这一路 → 重算上限
        // （当前值不补满 / 不夹取；上面已 saveAndFlush，修正求和读得到新槽位）
        recomputeCaps(character);
        return ItemDtos.CharacterItemView.of(row, item);
    }

    /**
     * 卸下（POST，卡主）：`equip_slot` 清空，回到散放；契约 §31 起清槽后**再按散放规则复核**（§31.5）。
     *
     * 1. 背包 → **散放豁免**（它自己就是容量真源），但 `40016` 守卫保留：卡上还有散放物品时不能卸下它；
     * 2. 其它物品 → 必须有已装备背包（`40013`）、散放体积（含本件）≤ 容量（`40014`）；
     * 3. 第 2 步的两种拒绝情形下：**玩家卡自动改道回仓库**（行 `REMOVED` + 清槽，仓库不足 `40017`
     *    整笔回滚）；**NPC 卡保持报错**。
     */
    @Transactional
    public ItemDtos.CharacterItemView unequip(String characterId,
                                              String userId,
                                              String characterItemId) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterItemEntity row = requireRow(characterId, characterItemId);
        requireHeld(row);

        ItemEntity item = itemService.requireItem(row.getItemId());

        // 本来就没装备 → 幂等成功（「回到散放」已经是事实；常驻修正没变，不必重算上限）
        if (row.getEquipSlot() == null) {
            return ItemDtos.CharacterItemView.of(row, item);
        }
        ItemDtos.CharacterItemView view;
        if (ItemTypes.BACKPACK.equals(item.getItemType())) {
            // 卸下已装备的背包前：还有散放物品 → 40016（它们会失去容量真源）。
            // §31.5 的「散放豁免」只豁免「需要另有一件背包来容纳它」，不豁免这条守卫（2026-10-19 Lead 裁定）。
            assertNoLooseItems(characterId, "卸下");
            view = moveToSlot(row, item, null);
        } else {
            // 非背包物品：清槽后按散放规则复核（§31.5 第 2–3 步）
            List<CharacterItemEntity> rows = heldRows(characterId);
            Map<String, ItemEntity> items = itemService.itemsById(
                    rows.stream().map(CharacterItemEntity::getItemId).toList());
            ItemEntity equippedBackpack = equippedBackpack(rows, items);
            if (equippedBackpack == null) {
                view = rejectOrReturnToWarehouse(character, row, item,
                        ErrorCode.NO_BACKPACK_FOR_LOOSE_ITEM, null);
            } else {
                long after = looseVolume(rows, items) + (long) itemVolume(item) * quantityOf(row);
                int capacity = equippedBackpack.getCapacity() == null ? 0 : equippedBackpack.getCapacity();
                view = after > capacity
                        ? rejectOrReturnToWarehouse(character, row, item,
                                ErrorCode.BACKPACK_CAPACITY_EXCEEDED,
                                "背包容量 " + capacity + "，卸下之后散放体积 " + after)
                        : moveToSlot(row, item, null);
            }
        }
        // 批次 96（契约 §89.2 第 5 行）：卸下（含玩家卡改道回仓库）会减少物品这一路常驻修正
        // → 重算上限（当前值不补满 / 不夹取）
        recomputeCaps(character);
        return view;
    }

    /**
     * 移除（POST，卡主）。
     *
     * - **玩家卡**：物品进仓库（原「丢弃」改为「回仓库」，§31.5；可堆叠合并；不足 `40017` 整笔回滚）；
     * - **NPC 卡**：保持原「丢弃」语义——`status = REMOVED` **且同时清空 `equip_slot`**。
     *
     * 背包的 `40016` 守卫两类卡都保留（移除已装备背包时卡上还有散放物品 → 拒绝）。
     */
    @Transactional
    public ItemDtos.CharacterItemView remove(String characterId,
                                             String userId,
                                             String characterItemId) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterItemEntity row = requireRow(characterId, characterItemId);

        ItemEntity item = itemService.requireItem(row.getItemId());

        // 已经移除 → 幂等成功（不重复改时间戳，也不把 status 改成别的东西）
        if (HoldStatuses.REMOVED.equals(row.getStatus())) {
            return ItemDtos.CharacterItemView.of(row, item);
        }
        // 移除**已装备的**背包前：还有散放物品 → 40016。
        // 移除散放的背包不受限：它本来就不提供容量（那些散放物品靠的是另一件背包）。
        if (ItemTypes.BACKPACK.equals(item.getItemType()) && row.getEquipSlot() != null) {
            assertNoLooseItems(characterId, "移除");
        }

        // 契约 §31：玩家卡「移除 = 回仓库」；NPC 卡保持原「丢弃」
        ItemDtos.CharacterItemView view;
        if (isPlayerCard(character)) {
            view = returnToWarehouse(character, row, item);
        } else {
            // 校验第 12 条：状态与槽位一起改。唯一索引不带 status，留槽 = 永久占死
            row.setStatus(HoldStatuses.REMOVED);
            row.setEquipSlot(null);
            row.setUpdatedAt(LocalDateTime.now());
            repository.save(row);
            view = ItemDtos.CharacterItemView.of(row, item);
        }
        // 批次 96（契约 §89.2 第 5 行）：移除已装备物品会减少物品这一路常驻修正 → 重算上限
        // （移除散放物品不改变修正，重算是一次无害的重读；当前值不补满 / 不夹取）
        recomputeCaps(character);
        return view;
    }

    // ---------- （契约 §31）：仓库落点分岔 ----------

    /**
     * 卸下的拒绝分支：**玩家卡改道回仓库**（不报错），**NPC 卡照旧报错**（§31.5 第 4 步）。
     *
     * 回仓库失败（`40017`）时 `warehouseService.receive` 直接抛异常，整笔事务回滚——
     * 槽位保持原样（本方法在 receive 成功前**不会**改行）。
     */
    private ItemDtos.CharacterItemView rejectOrReturnToWarehouse(CharacterEntity character,
                                                                 CharacterItemEntity row,
                                                                 ItemEntity item,
                                                                 ErrorCode rejectCode,
                                                                 String rejectMessage) {
        if (isPlayerCard(character)) {
            return returnToWarehouse(character, row, item);
        }
        throw new BizException(rejectCode, rejectMessage);
    }

    /**
     * 把这一行退回玩家仓库，然后置 `REMOVED` + 清槽（§31.5「回仓库」的统一实现）。
     *
     * 顺序有意：**先入仓、后改卡行**——{@code receive} 抛 `40017` 时卡上行一个字段都没动
     * （槽位保持原样，整笔回滚）。仓库合并可堆叠行是 {@code receive} 的职责。
     */
    private ItemDtos.CharacterItemView returnToWarehouse(CharacterEntity character,
                                                         CharacterItemEntity row,
                                                         ItemEntity item) {
        warehouseService.receive(character.getUserId(), row.getItemId(), quantityOf(row));
        row.setStatus(HoldStatuses.REMOVED);
        row.setEquipSlot(null);
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        return ItemDtos.CharacterItemView.of(row, item);
    }

    /** 清槽 / 落槽的共用写法（幂等路径之外）。 */
    private ItemDtos.CharacterItemView moveToSlot(CharacterItemEntity row, ItemEntity item, String slot) {
        row.setEquipSlot(slot);
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        return ItemDtos.CharacterItemView.of(row, item);
    }

    /**
     * 这张卡是不是**玩家卡**：按卡主的 `user_type` 判（§31.5 的「玩家卡 / NPC 卡」口径）。
     *
     * 判卡主类型而不是卡类别是有意的：物品来源分岔的本质是「卡主有没有仓库」——
     * 仓库挂在**玩家账号**上（§31.1 每玩家一个），店家 / 管理员没有仓库（§5.5 第 3 条）。
     * 卡主类型只有一处真源（`T_USER.user_type`），这里不发明第二套判定。
     */
    private boolean isPlayerCard(CharacterEntity character) {
        UserEntity owner = userService.requireById(character.getUserId());
        return Roles.PLAYER.equals(owner.getUserType());
    }

    /** 玩家卡没有「凭空加物品」通道：只有 NPC 卡能走直接加（§31.5）。 */
    private void requireNpcCard(CharacterEntity character, String message) {
        if (isPlayerCard(character)) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
    }

    // ---------- 取值与判定 ----------

    /** 卡主持有的行（只出「持有中」）。 */
    private List<CharacterItemEntity> heldRows(String characterId) {
        return repository.findByCharacterIdAndStatusOrderByCreatedAtAscCharacterItemIdAsc(
                characterId, HoldStatuses.HELD);
    }

    /**
     * 取一条持有记录并断言它属于这个角色（不属于 → `40416`）。
     *
     * 先按主键取、再比 `character_id`：这样「记录不存在」与「记录是别人的」是**同一个答案**，
     * 不会给出一条"这个 characterItemId 存不存在"的探测通道（与角色卡的 404 口径同一条）。
     */
    private CharacterItemEntity requireRow(String characterId, String characterItemId) {
        CharacterItemEntity row = repository.findById(characterItemId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND));
        if (!characterId.equals(row.getCharacterId())) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND);
        }
        return row;
    }

    private void requireHeld(CharacterItemEntity row) {
        if (!HoldStatuses.HELD.equals(row.getStatus())) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED, "这条物品记录已移除");
        }
    }

    /** 已装备的背包（容量真源）；没有装备背包 → `null`。 */
    private ItemEntity equippedBackpack(List<CharacterItemEntity> heldRows,
                                        Map<String, ItemEntity> items) {
        return heldRows.stream()
                .filter(row -> EquipSlots.BACKPACK.equals(row.getEquipSlot()))
                .map(row -> items.get(row.getItemId()))
                .filter(item -> item != null)
                .findFirst()
                .orElse(null);
    }

    /** 散放物品体积之和 `Σ(volume × quantity)`；背包类散放物品也算（它们同样占地方）。 */
    private long looseVolume(List<CharacterItemEntity> heldRows, Map<String, ItemEntity> items) {
        long sum = 0;
        for (CharacterItemEntity row : heldRows) {
            if (row.getEquipSlot() != null) {
                continue;
            }
            ItemEntity item = items.get(row.getItemId());
            if (item == null) {
                // 引用的物品定义不在了（数据被外力改坏）：体积无从判定 → 按 0 算，不让列表炸
                continue;
            }
            sum += (long) itemVolume(item) * quantityOf(row);
        }
        return sum;
    }

    /**
     * 卸下 / 移除背包前的守卫（`40016`）：角色还有散放物品时拒绝。
     *
     * 为什么这条必须存在：散放物品的体积合法性**只能**靠「某件已装备背包的 capacity」判定，
     * 背包一撤，那些行就成了没有真源的悬空数据。§31.5 的「散放豁免」只针对
     * 「这件物品自己需要背包容纳」那一件事，不豁免这条守卫（2026-10-19 Lead 裁定）。
     */
    private void assertNoLooseItems(String characterId, String action) {
        if (repository.existsByCharacterIdAndStatusAndEquipSlotIsNull(characterId, HoldStatuses.HELD)) {
            throw new BizException(ErrorCode.BACKPACK_NOT_EMPTY,
                    "背包里还有散放物品，不能" + action + "这个背包");
        }
    }

    /** 校验第 9 条 + Q-29 的槽位匹配（不匹配 → `40011`）。 */
    private void assertSlotMatches(ItemEntity item, String equipSlot) {
        String itemType = item.getItemType();
        boolean matches;
        switch (equipSlot) {
            case EquipSlots.LEFT_HAND, EquipSlots.RIGHT_HAND ->
                    matches = ItemTypes.WEAPON.equals(itemType);
            case EquipSlots.HEAD, EquipSlots.BODY, EquipSlots.LEG ->
                    matches = ItemTypes.ARMOR.equals(itemType) && equipSlot.equals(item.getArmorPart());
            case EquipSlots.BACKPACK -> matches = ItemTypes.BACKPACK.equals(itemType);
            // 字典里不会有别的码值（上面刚校验过），但 switch 必须穷尽：保守判成不匹配
            default -> matches = false;
        }
        if (!matches) {
            throw new BizException(ErrorCode.EQUIP_SLOT_MISMATCH,
                    "物品类型 " + itemType + (item.getArmorPart() == null ? "" : " / " + item.getArmorPart())
                            + " 不能放进 " + equipSlot);
        }
    }

    /**
     * （契约 §49.3 / 校验第 65 条）：按手持方式判两槽占用（都报 `40923`）。
     *
     * 判定是**推导**出来的——**不写第二行、不加「占用」列**：
     *
     * 1. **双手武器**：要求该角色**没有持有中的手部行**（左 / 右两个槽都空）。
     *    同槽幂等已在 {@link #equip} 前面的分支返回，所以这里一定是「要占一个新槽」；
     *    落库仍只有一行，`equip_slot` = 传入的那个槽。
     * 2. **单手武器**：要求该角色**没有已装备的双手武器**（不存在 `hand_hold_mode = TWO_HAND`
     *    的持有中手部行）。目标槽是否为空由 {@code equip} 里既有的 40923 检查负责。
     *
     * 「持有中的手部行」只算 {@link HoldStatuses#HELD}（与 {@link #heldRows} 同口径）；
     * 已移除的脏行即使留着槽位也不参与本条（它们由唯一约束 + 既有清槽纪律兜底）。
     *
     * **边界（按字面口径，未放宽）**：同一把双手武器若已装备在一手，再调「装备」到**另一手**
     * 也会 `40923`（两槽都处于「有持有中的手部行」状态，只是那一行是它自己）——§49.3 第 1 条
     * 「两槽都必须空」的字面落地；要换手请先卸下再装（只清一行槽位，两槽即都空）。
     */
    private void assertHandHoldAllows(String characterId, ItemEntity item) {
        List<CharacterItemEntity> handRows = heldHandRows(characterId);
        if (HandHoldModes.TWO_HAND.equals(HandHoldModes.of(item))) {
            if (!handRows.isEmpty()) {
                throw new BizException(ErrorCode.EQUIP_SLOT_OCCUPIED,
                        "双手武器占左右两个手部槽，需要两槽都空");
            }
            return;
        }
        Map<String, ItemEntity> items = itemService.itemsById(
                handRows.stream().map(CharacterItemEntity::getItemId).toList());
        boolean twoHandEquipped = handRows.stream()
                .map(row -> HandHoldModes.of(items.get(row.getItemId())))
                .anyMatch(HandHoldModes.TWO_HAND::equals);
        if (twoHandEquipped) {
            throw new BizException(ErrorCode.EQUIP_SLOT_OCCUPIED,
                    "另一手已装备双手武器，不能再装别的武器");
        }
    }

    /** 该角色**持有中**的手部行（左 / 右两个槽；散放与其它槽都不算）。 */
    private List<CharacterItemEntity> heldHandRows(String characterId) {
        return heldRows(characterId).stream()
                .filter(row -> EquipSlots.LEFT_HAND.equals(row.getEquipSlot())
                        || EquipSlots.RIGHT_HAND.equals(row.getEquipSlot()))
                .toList();
    }

    /**
     * 重算生命 / 精神两列上限（批次 96，契约 §89.2 第 5 行）。
     *
     * <p>为什么先 {@code flush()}：常驻三路修正的求和（{@code EffectiveAttributeService}）用
     * {@code JdbcTemplate} 直接读表，**看不到** JPA 持久化上下文里尚未 flush 的装备槽 / 状态变更；
     * 不先落库就会按旧修正值算上限。
     */
    private void recomputeCaps(CharacterEntity character) {
        repository.flush();
        capService.recomputeFor(character);
    }

    private static boolean isStackable(ItemEntity item) {
        return item.getStackable() != null && item.getStackable() == 1;
    }

    private static int itemVolume(ItemEntity item) {
        return item.getVolume() == null ? 0 : item.getVolume();
    }

    private static int quantityOf(CharacterItemEntity row) {
        return row.getQuantity() == null ? 0 : row.getQuantity();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
