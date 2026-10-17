package com.flyfish.prd.item;

import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.user.UserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 角色持有物品（`T_CHARACTER_ITEM`，契约 §26.3）。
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
 * ## 装备（校验第 9 条 + Q-29）
 *
 * 行必须是「持有中」；`equipSlot` 取字典 `EQUIP_SLOT` 且非空；可堆叠物品不得上槽（`40015`）；
 * 槽位与类型 / 部位匹配（`40011`）；该槽已有物品（`40923`）。
 *
 * 槽位匹配规则（§5.4 第 8 条）：手部槽只放**武器**；头 / 上身 / 下身槽只放**对应部位**的防具
 * （`armor_part` 与槽位码值同名，见 {@link ArmorParts}）；背包槽只放**背包**。
 * 「两把单手武器可同时装备」靠左右手两个槽天然成立；「双手武器占两个槽」本批不做。
 *
 * ## 卸下 / 移除（校验第 12 条 + §5.4 第 7 条）
 *
 * - 卸下 = `equip_slot` 清空，回到散放；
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

    public CharacterItemService(CharacterItemRepository repository,
                                CharacterService characterService,
                                ItemService itemService,
                                DictService dictService) {
        this.repository = repository;
        this.characterService = characterService;
        this.itemService = itemService;
        this.dictService = dictService;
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

    /** 加物品（POST，卡主）：新加的行一律**散放**（装备是另一个动作）。 */
    @Transactional
    public ItemDtos.CharacterItemView add(String characterId,
                                          String userId,
                                          ItemDtos.AddItemRequest request) {
        // 1. 角色卡存在且是调用者的：40406 / 40302
        characterService.requireOwnedByAnyKind(characterId, userId);

        // 2. 物品存在（40415）且启用（40000）
        ItemEntity item = itemService.requireEnabled(request.itemId());

        // 3. 数量：≥ 1；不可堆叠只能 1
        Integer quantity = request.quantity() == null ? DEFAULT_QUANTITY : request.quantity();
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
        return ItemDtos.CharacterItemView.of(row, item);
    }

    // ---------- 装备 / 卸下 / 移除 ----------

    /** 装备到六槽之一（POST，卡主）。 */
    @Transactional
    public ItemDtos.CharacterItemView equip(String characterId,
                                            String userId,
                                            String characterItemId,
                                            ItemDtos.EquipItemRequest request) {
        characterService.requireOwnedByAnyKind(characterId, userId);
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
        return ItemDtos.CharacterItemView.of(row, item);
    }

    /** 卸下（POST，卡主）：`equip_slot` 清空，回到散放。 */
    @Transactional
    public ItemDtos.CharacterItemView unequip(String characterId,
                                              String userId,
                                              String characterItemId) {
        characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterItemEntity row = requireRow(characterId, characterItemId);
        requireHeld(row);

        ItemEntity item = itemService.requireItem(row.getItemId());

        // 本来就没装备 → 幂等成功（「回到散放」已经是事实）
        if (row.getEquipSlot() == null) {
            return ItemDtos.CharacterItemView.of(row, item);
        }
        // 卸下已装备的背包前：还有散放物品 → 40016（它们会失去容量真源）
        if (ItemTypes.BACKPACK.equals(item.getItemType())) {
            assertNoLooseItems(characterId, "卸下");
        }

        row.setEquipSlot(null);
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        return ItemDtos.CharacterItemView.of(row, item);
    }

    /** 移除（POST，卡主）：「丢弃」语义——`status = REMOVED` **且同时清空 `equip_slot`**。 */
    @Transactional
    public ItemDtos.CharacterItemView remove(String characterId,
                                             String userId,
                                             String characterItemId) {
        characterService.requireOwnedByAnyKind(characterId, userId);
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

        // 校验第 12 条：状态与槽位一起改。唯一索引不带 status，留槽 = 永久占死
        row.setStatus(HoldStatuses.REMOVED);
        row.setEquipSlot(null);
        row.setUpdatedAt(LocalDateTime.now());
        repository.save(row);
        return ItemDtos.CharacterItemView.of(row, item);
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
     * 背包一撤，那些行就成了没有真源的悬空数据。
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
