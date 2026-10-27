package com.flyfish.prd.item;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictService;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 物品定义（`T_ITEM`，契约 §26.2）。**全局库**：管理员维护，登录用户可读。
 *
 * 权限不在本类：写入口的「仅管理员」由 {@code ItemController} 的 {@code @PreAuthorize} 判
 * （管理员是全局角色，不是"这条数据的主人"——物品定义没有归属列，§5.4 第 3 条）。
 * 本类只做**字段与状态**的规则。
 *
 * ## 字段约束的顺序（§26.2 的表，顺序本身是判据）
 *
 * 1. `itemName` 必填、≤ 200；
 * 2. `itemType` 必填、取字典 `ITEM_TYPE`；
 * 3. `armorPart`：**仅** `ARMOR` 必填且取字典 `ARMOR_PART`；其它类型必须为空；
 * 4. `volume` 必填、≥ 0；
 * 5. `capacity`：**仅** `BACKPACK` 必填且 ≥ 0；其它类型必须为空；
 * 6. `itemDesc` / `effectDesc` ≤ 2000；
 * 7. `stackable` 只收 0 / 1，缺省 0；
 * 8. `effects`：`attrCode` 取字典 `CHAR_ATTR`、`numValue` 必填可负；同一 `attrCode` 不许重复
 *    （属性子表的唯一索引 `uq_t_attr_value (owner_type, owner_id, attr_code)` 是最终防线，
 *    这里提前给 `40000`，否则会以约束违例掉成 `500`）。
 *
 * 3 与 5 是同一类错误（**条件字段**：类型决定它该不该有值），都报 `40000`——
 * 契约 §26.4 明确把它们归进「其余参数非法」。
 *
 * ## 批次 25：货币物品（D41，契约 §32.2 / 应用层校验第 47 条）
 *
 * 第 **2.5** 步加在「类型」之后：`is_currency = 1` ⟺ `item_type = CURRENCY`（缺省按 0 读）；
 * 是货币时额外要求 `volume = 0`（第 4 步后判）、`stackable = 1`（第 7 步后判），
 * `capacity` / `armor_part` 为空由第 3 / 5 步的「条件字段」规则天然拦住（`CURRENCY` 不是
 * `ARMOR` / `BACKPACK`）。全部落 `40000`。
 *
 * 货币的「数量」不落任何余额表：仓库里按 `T_WAREHOUSE_ITEM` 的 HELD 数量合计（§15 第 2 条），
 * 所以这里只负责「这件物品定义是不是钱」，不负责「谁有多少钱」。
 *
 * ## 批次 32：治疗量（D53，契约 §39.2 / 应用层校验第 57 条）
 *
 * 第 **6.5** 步加在「文本长度」之后（类型与文本都已判完，条件字段也已归位）：
 * `heal_amount` 缺省按 **0** 读（与 `stackable` 同一条归一化），必须 0~999；
 * **仅 {@code item_type = CONSUMABLE} 可 > 0**，其它类型填正数 → `40000`。
 * 「0 或空 = 不治疗」与「消耗品健康量为 0」是同一件事，所以归一化到 0 而不是保留 null——
 * 前端表单不该把 `null` 与 `0` 当两种「不治疗」。
 *
 * ## 批次 37：武器伤害（契约 §44.4 / 应用层校验第 62 条）
 *
 * 第 **6.6** 步加在治疗量之后，形状与 `heal_amount` 完全一样：`weapon_damage` 缺省按 **0** 读
 * （「0 或空 = 无加成」归一化成一个值），必须 0~999；**仅 {@code item_type = WEAPON} 可 > 0**，
 * 其它类型填正数 → `40000`。
 *
 * 与下面 `effects` 的「只存不算」不同：**这一列是真的会被战斗读的数值来源**——
 * `BattleService` 的 `WEAPON_DAMAGE` 行动按 `T_ITEM.weapon_damage` 取「武器修正」。
 * 它刻意**不进 `T_ATTR_VALUE`**（决策 41）：武器伤害是行动公式里的独立项，不是角色五项属性。
 *
 * ## 批次 43：手持方式（契约 §49.2 / 应用层校验第 65 条）
 *
 * 第 **6.7** 步加在武器伤害之后：`hand_hold_mode` 取字典 `HAND_HOLD_MODE`（{@link HandHoldModes}），
 * **仅 {@code item_type = WEAPON} 可填**；武器缺省 / 空 → **`ONE_HAND`**（落库与视图都归一），
 * 非武器恒 `NULL`（填非空 → `40000`）。与 `heal_amount` / `weapon_damage` 的区别是：
 * 它不取「0」而取「单手」——「这件武器是几只手拿」对武器恒有答案，`null` 只表示「不适用」。
 * 两槽占用的判定在 {@link CharacterItemService#equip}，本类只负责这一列的值是否合法。
 *
 * ## 批次 47：必然先手（契约 §52.2 / 应用层校验第 68 条）
 *
 * 第 **6.8** 步加在手持方式之后：`first_strike` **可选、缺省 0**（不声明必然先手），
 * 只收 0 / 1，其它值 → `40000`。它**对任何物品类型都可填**（不像 `heal_amount` / `weapon_damage`
 * 只在特定类型上允许非 0）——「这件物品是否让人必然先手」是效果语义，不是类型条件字段。
 * 读侧只有先手排序第 1 步（`BattleService#hasGuaranteedInitiative`），且还要求
 * 「角色已装备（`HELD` + 槽位非空）+ 本定义启用」（§52.3）。
 *
 * ## `effects` 写 `T_ATTR_VALUE`（`owner_type = ITEM`）
 *
 * 用 {@link JdbcTemplate} 而不是给属性表建 JPA 实体：这张表是**多态**子表
 * （`owner_type` + `owner_id` 指向任意主体），本批只有 `ITEM` 一个写入方；
 * 建实体反而会让人以为"物品的属性"是一等关系。`BattleService` 读格子加成也是同一条路。
 *
 * 用 `delete + insert` 而不是 upsert：PUT 的语义是**整体替换**该物品的 effects
 * （§26.2 原文），先清后写最直白。注意顺序要「先删（立即执行）再插」——
 * JdbcTemplate 的 SQL 立刻落库，不受 JPA 提交时插入先于删除的影响。
 *
 * ⚠️ **只存不算**（§5.4 第 9 条）：这里写入的数值修正**不参与战斗计算**，
 * `BattleService` 的「物品修正本批取 0」一字不变。**`weapon_damage` 不在此列**：它是独立的
 * 「武器修正」项，由 `BattleService` 在武器伤害行动里直接读（批次 37 / §44）。
 */
@Service
public class ItemService {

    /** 文本上限：契约 §26.2。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_DESC_LENGTH = 2000;

    /** 消耗品治疗量上限（批次 32，契约 §39.2：`heal_amount` 0~999）。 */
    private static final int MAX_HEAL_AMOUNT = 999;

    /** 武器伤害上限（批次 37，契约 §44.2 / 校验第 62 条：`weapon_damage` 0~999）。 */
    private static final int MAX_WEAPON_DAMAGE = 999;

    private final ItemRepository itemRepository;
    private final DictService dictService;
    private final JdbcTemplate jdbc;

    public ItemService(ItemRepository itemRepository, DictService dictService, JdbcTemplate jdbc) {
        this.itemRepository = itemRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；可选 `itemType` 过滤；管理员可显式查停用项（契约 §26.2）。
     *
     * `status = DISABLED` 是**管理员专属**：契约原文是「**管理员**可传 `status=DISABLED`
     * 看停用项」，所以非管理员传它 → `40300`（而不是静默忽略——静默忽略会让调用方以为
     * 「已停用的东西查不到但接口说成功」，把权限问题伪装成数据问题）。
     */
    @Transactional(readOnly = true)
    public List<ItemDtos.ItemView> list(String itemType, String status, boolean admin) {
        String typeFilter = blankToNull(itemType);
        if (typeFilter != null) {
            dictService.requireCode(ItemTypes.DICT_TYPE, typeFilter, "itemType");
        }

        String statusFilter = resolveListStatus(status, admin);

        List<ItemEntity> items = typeFilter == null
                ? itemRepository.findByStatusOrderByCreatedAtDescItemIdAsc(statusFilter)
                : itemRepository.findByItemTypeAndStatusOrderByCreatedAtDescItemIdAsc(typeFilter, statusFilter);

        Map<String, List<ItemDtos.ItemEffectView>> effects =
                effectsOf(items.stream().map(ItemEntity::getItemId).toList());
        return items.stream()
                .map(item -> ItemDtos.ItemView.of(item,
                        effects.getOrDefault(item.getItemId(), List.of())))
                .toList();
    }

    /** 详情（**任意状态**都可读，契约 §26.2）；不存在 → `40415`。响应带 `effects`。 */
    @Transactional(readOnly = true)
    public ItemDtos.ItemView detail(String itemId) {
        ItemEntity item = requireItem(itemId);
        return ItemDtos.ItemView.of(item, effectsOf(List.of(itemId))
                .getOrDefault(itemId, List.of()));
    }

    // ---------- 写 ----------

    /** 建物品定义（管理员）。新定义一律**启用**起步。 */
    @Transactional
    public ItemDtos.ItemView create(ItemDtos.SaveItemRequest request) {
        ValidItem valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        ItemEntity item = ItemEntity.create(UserService.newId(), now);
        apply(item, valid);
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        item.setStatus(ItemStatuses.ENABLED);
        itemRepository.save(item);

        replaceEffects(item.getItemId(), valid.effects(), now);
        return detail(item.getItemId());
    }

    /**
     * 改物品定义（管理员）。**不含 status**（启停是独立端点）；
     * 不存在 → `40415`；字段规则与 POST 同一套，且 PUT 是**整体替换**（契约 §26.2）。
     */
    @Transactional
    public ItemDtos.ItemView update(String itemId, ItemDtos.SaveItemRequest request) {
        ItemEntity item = requireItem(itemId);
        ValidItem valid = validate(request);

        apply(item, valid);
        item.setUpdatedAt(LocalDateTime.now());
        itemRepository.save(item);

        replaceEffects(itemId, valid.effects(), item.getUpdatedAt());
        return detail(itemId);
    }

    /**
     * 启用（管理员，幂等）：重复启用不报错、不改状态以外的东西。
     *
     * 「停用挡住什么」在本批只有一条口径：**停用的物品不能再发给角色**
     * （§26.3 加物品第 2 步）；已持有的不受影响。
     */
    @Transactional
    public ItemDtos.ItemView enable(String itemId) {
        return setStatus(itemId, ItemStatuses.ENABLED);
    }

    /** 停用（管理员，幂等）。 */
    @Transactional
    public ItemDtos.ItemView disable(String itemId) {
        return setStatus(itemId, ItemStatuses.DISABLED);
    }

    private ItemDtos.ItemView setStatus(String itemId, String status) {
        ItemEntity item = requireItem(itemId);
        item.setStatus(status);
        item.setUpdatedAt(LocalDateTime.now());
        itemRepository.save(item);
        return detail(itemId);
    }

    // ---------- 给别的模块用的入口 ----------

    /** 取物品定义，不存在 → `40415`（角色持有模块引用它时用）。 */
    @Transactional(readOnly = true)
    public ItemEntity requireItem(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            // 引用一个空 ID 不是「这件事物不存在」而是「你没说要哪件东西」——参数错误
            throw new BizException(ErrorCode.PARAM_INVALID, "itemId 必填");
        }
        return itemRepository.findById(itemId)
                .orElseThrow(() -> new BizException(ErrorCode.ITEM_NOT_FOUND));
    }

    /**
     * 取**启用**的物品定义（加物品的第 2 步）：不存在 → `40415`；已停用 → `40000`。
     *
     * 两个码分开是有意的：前者是「引用的东西不存在」（校验第 8 条），
     * 后者是「它存在但不能再用」（§26.3 原文给的 `40000`）。
     */
    @Transactional(readOnly = true)
    public ItemEntity requireEnabled(String itemId) {
        ItemEntity item = requireItem(itemId);
        if (!ItemStatuses.ENABLED.equals(item.getStatus())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "物品未启用，不能发放");
        }
        return item;
    }

    /** 一次取一批物品定义（持有列表用，避免逐行查库）。 */
    @Transactional(readOnly = true)
    public Map<String, ItemEntity> itemsById(Collection<String> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        Map<String, ItemEntity> byId = new LinkedHashMap<>();
        itemRepository.findAllById(itemIds).forEach(item -> byId.put(item.getItemId(), item));
        return byId;
    }

    /** 演示数据用：按物品名判断是否已存在（`T_ITEM` 没有唯一约束，见 {@link ItemRepository}）。 */
    @Transactional(readOnly = true)
    public boolean existsByName(String itemName) {
        return itemRepository.existsByItemName(itemName);
    }

    // ---------- 校验 ----------

    /**
     * 校验并按契约顺序整理成一个值对象（**只判不改**：失败时实体上一个字段都没动）。
     *
     * 顺序见类注释的第 1–8 条。返回的 `effects` 已保证 `attrCode` 合法且不重复。
     */
    private ValidItem validate(ItemDtos.SaveItemRequest request) {
        // 1. 名称
        String itemName = request.itemName();
        if (itemName == null || itemName.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "itemName 必填");
        }
        assertTextWithinLimit(itemName, MAX_NAME_LENGTH, "itemName");

        // 2. 类型（取字典 ITEM_TYPE）
        String itemType = blankToNull(request.itemType());
        if (itemType == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "itemType 必填");
        }
        dictService.requireCode(ItemTypes.DICT_TYPE, itemType, "itemType");

        // 2.5 批次 25（D41，校验第 47 条）：is_currency 与 item_type 是**双条件**
        //     is_currency = 1 ⟺ item_type = CURRENCY；缺省按 0 读（既有物品都不是货币）
        Integer isCurrency = request.isCurrency() == null ? 0 : request.isCurrency();
        if (isCurrency != 0 && isCurrency != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "isCurrency 只接受 0 或 1");
        }
        if ((isCurrency == 1) != ItemTypes.CURRENCY.equals(itemType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "isCurrency = 1 当且仅当 itemType = CURRENCY（当前 isCurrency=" + isCurrency
                            + "，itemType=" + itemType + "）");
        }

        // 3. 防具部位：仅 ARMOR 必填；其它类型必须为空
        String armorPart = blankToNull(request.armorPart());
        if (ItemTypes.ARMOR.equals(itemType)) {
            if (armorPart == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "防具必须填 armorPart");
            }
            dictService.requireCode(ArmorParts.DICT_TYPE, armorPart, "armorPart");
        } else if (armorPart != null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有防具能填 armorPart");
        }

        // 4. 体积：必填、≥ 0
        Integer volume = request.volume();
        if (volume == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "volume 必填");
        }
        if (volume < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "volume 不能为负");
        }
        // 批次 25（校验第 47 条）：货币的体积必须是 0（它不占仓库容量）
        if (isCurrency == 1 && volume != 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "货币物品的 volume 必须为 0");
        }

        // 5. 容量：仅 BACKPACK 必填且 ≥ 0；其它类型必须为空
        Integer capacity = request.capacity();
        if (ItemTypes.BACKPACK.equals(itemType)) {
            if (capacity == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "背包必须填 capacity");
            }
            if (capacity < 0) {
                throw new BizException(ErrorCode.PARAM_INVALID, "capacity 不能为负");
            }
        } else if (capacity != null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "只有背包能填 capacity");
        }

        // 6. 文本长度
        assertTextWithinLimit(request.itemDesc(), MAX_DESC_LENGTH, "itemDesc");
        assertTextWithinLimit(request.effectDesc(), MAX_DESC_LENGTH, "effectDesc");

        // 6.5 批次 32（D53，契约 §39.2 / 校验第 57 条）：治疗量 0~999，且仅消耗品可 > 0。
        //     缺省按 0 读（「0 或空 = 不治疗」归一化成一个值，前端不必区分 null / 0）。
        Integer healAmount = request.healAmount() == null ? 0 : request.healAmount();
        if (healAmount < 0 || healAmount > MAX_HEAL_AMOUNT) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "healAmount 必须在 0 ~ " + MAX_HEAL_AMOUNT + " 之间，当前 " + healAmount);
        }
        if (healAmount > 0 && !ItemTypes.CONSUMABLE.equals(itemType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有消耗品能填 healAmount > 0（当前 itemType=" + itemType + "）");
        }

        // 6.6 批次 37（契约 §44.4 / 校验第 62 条）：武器伤害 0~999，且仅武器可 > 0。
        //     与 healAmount 同一条归一化：缺省按 0 读（「0 或空 = 无加成」只留一个值）。
        Integer weaponDamage = request.weaponDamage() == null ? 0 : request.weaponDamage();
        if (weaponDamage < 0 || weaponDamage > MAX_WEAPON_DAMAGE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "weaponDamage 必须在 0 ~ " + MAX_WEAPON_DAMAGE + " 之间，当前 " + weaponDamage);
        }
        if (weaponDamage > 0 && !ItemTypes.WEAPON.equals(itemType)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有武器能填 weaponDamage > 0（当前 itemType=" + itemType + "）");
        }

        // 6.7 批次 43（契约 §49.2 / 校验第 65 条）：手持方式只对武器有意义。
        //     武器缺省 / 空 → ONE_HAND（落库与视图都归一，前端不必区分 null）；
        //     非武器恒 NULL，填非空 → 40000（与 armorPart / capacity 的「条件字段」同一类错误）。
        String handHoldMode = blankToNull(request.handHoldMode());
        if (ItemTypes.WEAPON.equals(itemType)) {
            if (handHoldMode == null) {
                handHoldMode = HandHoldModes.ONE_HAND;
            } else {
                dictService.requireCode(HandHoldModes.DICT_TYPE, handHoldMode, "handHoldMode");
            }
        } else if (handHoldMode != null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有武器能填 handHoldMode（当前 itemType=" + itemType + "）");
        }

        // 6.8 批次 47（契约 §52.2 / 校验第 68 条）：必然先手，缺省按 0 读，只收 0 / 1。
        //     与 is_currency 同一条归一化写法（「null 与 0 都表示不声明」，前端不必区分）。
        Integer firstStrike = request.firstStrike() == null ? 0 : request.firstStrike();
        if (firstStrike != 0 && firstStrike != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "firstStrike 只接受 0 或 1");
        }

        // 7. 可堆叠：只收 0 / 1，缺省 0
        Integer stackable = request.stackable();
        if (stackable == null) {
            stackable = 0;
        }
        if (stackable != 0 && stackable != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "stackable 只接受 0 或 1");
        }
        // 批次 25（校验第 47 条）：货币必须可堆叠（仓库里按数量合计，不占行数）
        if (isCurrency == 1 && stackable != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "货币物品的 stackable 必须为 1");
        }

        // 8. effects：码值取字典 CHAR_ATTR、数值必填、同一属性不许重复
        List<ItemDtos.ItemEffectInput> effects = request.effects() == null
                ? List.of()
                : request.effects();
        List<ItemDtos.ItemEffectInput> checked = new ArrayList<>(effects.size());
        Set<String> seen = new HashSet<>();
        for (ItemDtos.ItemEffectInput effect : effects) {
            if (effect == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects 里不能有 null 项");
            }
            String attrCode = blankToNull(effect.attrCode());
            if (attrCode == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].attrCode 必填");
            }
            dictService.requireCode(CharAttrs.DICT_TYPE, attrCode, "effects[].attrCode");
            if (effect.numValue() == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "effects[].numValue 必填");
            }
            if (!seen.add(attrCode)) {
                // 属性子表对 (owner_type, owner_id, attr_code) 有唯一索引，重复会变成 500
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "effects 里同一个 attrCode 不能出现两次：" + attrCode);
            }
            checked.add(new ItemDtos.ItemEffectInput(attrCode, effect.numValue()));
        }

        return new ValidItem(itemName, itemType, armorPart, volume, capacity,
                request.itemDesc(), request.effectDesc(), healAmount, weaponDamage, handHoldMode,
                stackable, isCurrency, firstStrike, checked);
    }

    /** 把校验过的值写到实体上（调用前 {@link #validate} 已全部通过）。 */
    private void apply(ItemEntity item, ValidItem valid) {
        item.setItemName(valid.itemName());
        item.setItemType(valid.itemType());
        item.setArmorPart(valid.armorPart());
        item.setVolume(valid.volume());
        item.setCapacity(valid.capacity());
        item.setItemDesc(valid.itemDesc());
        item.setEffectDesc(valid.effectDesc());
        item.setHealAmount(valid.healAmount());
        item.setWeaponDamage(valid.weaponDamage());
        item.setHandHoldMode(valid.handHoldMode());
        item.setStackable(valid.stackable());
        item.setIsCurrency(valid.isCurrency());
        item.setFirstStrike(valid.firstStrike());
    }

    /**
     * 整体替换一个物品的数值修正（写 `T_ATTR_VALUE`，`owner_type = ITEM`）。
     *
     * 先删后插都是**立即执行**的 JDBC：JPA 在提交时的 flush 顺序是"先插后删"，
     * 若用实体做替换，同一个 `attrCode` 会先撞唯一索引——用 JdbcTemplate 就没这个坑。
     */
    private void replaceEffects(String itemId, List<ItemDtos.ItemEffectInput> effects, LocalDateTime now) {
        jdbc.update("delete from public.t_attr_value where owner_type = ? and owner_id = ?",
                AttrOwnerTypes.ITEM, itemId);
        for (ItemDtos.ItemEffectInput effect : effects) {
            jdbc.update("insert into public.t_attr_value "
                            + "(attr_value_id, owner_type, owner_id, attr_code, num_value, status,"
                            + " created_at, updated_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?)",
                    UserService.newId(), AttrOwnerTypes.ITEM, itemId, effect.attrCode(),
                    BigDecimal.valueOf(effect.numValue()),
                    // 与物品自身状态无关：这一行是"这个物品有这条修正"，启用状态走字典
                    // ENABLE_STATUS 的同一组码值（写入口只产生启用项）
                    ItemStatuses.ENABLED, now, now);
        }
    }

    /**
     * 一次读出若干物品的数值修正（按 `attr_code` 升序，保证响应顺序确定）。
     *
     * 用 `in (...)` 一次查完，不做逐物品查询（列表页 N+1）。
     */
    private Map<String, List<ItemDtos.ItemEffectView>> effectsOf(Collection<String> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(itemIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(AttrOwnerTypes.ITEM);
        args.add(ItemStatuses.ENABLED);
        args.addAll(itemIds);

        Map<String, List<ItemDtos.ItemEffectView>> byItem = new HashMap<>();
        for (EffectRow row : jdbc.query(
                "select owner_id, attr_code, num_value from public.t_attr_value "
                        + "where owner_type = ? and status = ? and owner_id in (" + placeholders + ") "
                        + "order by owner_id, attr_code",
                (rs, rowNum) -> new EffectRow(
                        rs.getString("owner_id"),
                        rs.getString("attr_code"),
                        rs.getInt("num_value")),
                args.toArray())) {
            byItem.computeIfAbsent(row.ownerId(), key -> new ArrayList<>())
                    .add(new ItemDtos.ItemEffectView(row.attrCode(), row.numValue()));
        }
        return byItem;
    }

    // ---------- 小工具 ----------

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static void assertTextWithinLimit(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    field + " 最长 " + max + " 字，当前 " + value.length() + " 字");
        }
    }

    /** 列表的 `status` 过滤口径（见 {@link #list}）。 */
    private static String resolveListStatus(String status, boolean admin) {
        String requested = blankToNull(status);
        if (requested == null) {
            return ItemStatuses.ENABLED;
        }
        if (!ItemStatuses.ENABLED.equals(requested) && !ItemStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + ItemStatuses.ENABLED + " 或 " + ItemStatuses.DISABLED);
        }
        if (ItemStatuses.DISABLED.equals(requested) && !admin) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有管理员能查看停用的物品定义");
        }
        return requested;
    }

    /** 校验通过的物品字段（不可变），让"先判后写"在结构上成立。 */
    private record ValidItem(
            String itemName,
            String itemType,
            String armorPart,
            Integer volume,
            Integer capacity,
            String itemDesc,
            String effectDesc,
            Integer healAmount,
            Integer weaponDamage,
            String handHoldMode,
            Integer stackable,
            Integer isCurrency,
            int firstStrike,
            List<ItemDtos.ItemEffectInput> effects) {
    }

    /** 属性子表的一行（只取读响应要用的三列）。 */
    private record EffectRow(String ownerId, String attrCode, Integer numValue) {
    }
}
