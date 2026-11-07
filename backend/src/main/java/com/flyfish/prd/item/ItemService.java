package com.flyfish.prd.item;

import com.flyfish.prd.buff.BuffDtos;
import com.flyfish.prd.buff.BuffEffectEntity;
import com.flyfish.prd.buff.BuffEffectRepository;
import com.flyfish.prd.buff.BuffEntity;
import com.flyfish.prd.buff.BuffRepository;
import com.flyfish.prd.buff.BuffStatuses;
import com.flyfish.prd.buff.BuffVisibility;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.dict.DictDtos;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 物品定义（`T_ITEM`，契约 §26.2）。**全局库**：登录用户可读，写入口是店家 / 管理员。
 *
 * ##：创建者归属（契约 §53.2–§53.3 / 应用层校验第 69 条）
 *
 * `T_ITEM.creator_id` 是（契约 §53）加的归属列，它**只决定谁能改**，不改「物品定义是全局库」的其余口径
 * （读、发放到仓库、定价都不看归属，§53.10）。
 *
 * - 新建（{@link #create}）：`creator_id` = 调用者 `user_id`，由控制器从令牌取、按参数传入；
 *   请求体里没有这一项（{@code SaveItemRequest} 不变），**库里这一列永远来自服务端**。
 * - 改 / 启停（{@link #update} / {@link #enable} / {@link #disable}）的判序是
 *   **物品不存在 `40415` → 归属 `40302` → 字段校验 `40000`**（「改别人的东西不该先报参数错」）：
 *   管理员放行全部；店家要求 `creator_id` 非空且等于调用者，否则 {@link ErrorCode#NOT_OWNER}；
 *   `creator_id` 为空的历史物品对店家一律 `40302`（它不是「公共物品」，§53.10）。
 * - 列表（{@link #list}）：`status = DISABLED` 由「仅管理员」放宽到 `SHOP_OR_ADMIN` 都放行；
 *   **玩家仍 `40300`**。默认（不传 `status`）仍是「只看启用项」，三种角色一致。
 *
 * 角色注解（`@PreAuthorize(Roles.SHOP_OR_ADMIN)`）与「当前用户是谁」的取值都在
 * {@code ItemController}；本类只接「调用者 id + 是否管理员」两个入参做归属判定。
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
 *    （属性子表的唯一索引 `uq_t_attr_value (owner_type,owner_id,attr_code)` 是最终防线，
 *    这里提前给 `40000`，否则会以约束违例掉成 `500`）。
 *
 * 3 与 5 是同一类错误（**条件字段**：类型决定它该不该有值），都报 `40000`——
 * 契约 §26.4 明确把它们归进「其余参数非法」。
 *
 * ##：货币物品（D41，契约 §32.2 / 应用层校验第 47 条）
 *
 * 第 **2.5** 步加在「类型」之后：`is_currency = 1` ⟺ `item_type = CURRENCY`（缺省按 0 读）；
 * 是货币时额外要求 `volume = 0`（第 4 步后判）、`stackable = 1`（第 7 步后判），
 * `capacity` / `armor_part` 为空由第 3 / 5 步的「条件字段」规则天然拦住（`CURRENCY` 不是
 * `ARMOR` / `BACKPACK`）。全部落 `40000`。
 *
 * 货币的「数量」不落任何余额表：仓库里按 `T_WAREHOUSE_ITEM` 的 HELD 数量合计（§15 第 2 条），
 * 所以这里只负责「这件物品定义是不是钱」，不负责「谁有多少钱」。
 *
 * ##：治疗量（D53，契约 §39.2 / 应用层校验第 57 条）
 *
 * 第 **6.5** 步加在「文本长度」之后（类型与文本都已判完，条件字段也已归位）：
 * `heal_amount` 缺省按 **0** 读（与 `stackable` 同一条归一化），必须 0~999；
 * **仅 {@code item_type = CONSUMABLE} 可 > 0**，其它类型填正数 → `40000`。
 * 「0 或空 = 不治疗」与「消耗品健康量为 0」是同一件事，所以归一化到 0 而不是保留 null——
 * 前端表单不该把 `null` 与 `0` 当两种「不治疗」。
 *
 * ##：武器伤害（契约 §44.4 / 应用层校验第 62 条）
 *
 * 第 **6.6** 步加在治疗量之后，形状与 `heal_amount` 完全一样：`weapon_damage` 缺省按 **0** 读
 * （「0 或空 = 无加成」归一化成一个值），必须 0~999；**仅 {@code item_type = WEAPON} 可 > 0**，
 * 其它类型填正数 → `40000`。
 *
 * 与下面 `effects` 的「只存不算」不同：**这一列是真的会被战斗读的数值来源**——
 * `BattleService` 的 `WEAPON_DAMAGE` 行动按 `T_ITEM.weapon_damage` 取「武器修正」。
 * 它刻意**不进 `T_ATTR_VALUE`**（决策 41）：武器伤害是行动公式里的独立项，不是角色五项属性。
 *
 * ##：手持方式（契约 §49.2 / 应用层校验第 65 条）
 *
 * 第 **6.7** 步加在武器伤害之后：`hand_hold_mode` 取字典 `HAND_HOLD_MODE`（{@link HandHoldModes}），
 * **仅 {@code item_type = WEAPON} 可填**；武器缺省 / 空 → **`ONE_HAND`**（落库与视图都归一），
 * 非武器恒 `NULL`（填非空 → `40000`）。与 `heal_amount` / `weapon_damage` 的区别是：
 * 它不取「0」而取「单手」——「这件武器是几只手拿」对武器恒有答案，`null` 只表示「不适用」。
 * 两槽占用的判定在 {@link CharacterItemService#equip}，本类只负责这一列的值是否合法。
 *
 * ##：必然先手（契约 §52.2 / 应用层校验第 68 条）
 *
 * 第 **6.8** 步加在手持方式之后：`first_strike` **可选、缺省 0**（不声明必然先手），
 * 只收 0 / 1，其它值 → `40000`。它**对任何物品类型都可填**（不像 `heal_amount` / `weapon_damage`
 * 只在特定类型上允许非 0）——「这件物品是否让人必然先手」是效果语义，不是类型条件字段。
 * 读侧只有先手排序第 1 步（`BattleService#hasGuaranteedInitiative`），且还要求
 * 「角色已装备（`HELD` + 槽位非空）+ 本定义启用」（§52.3）。
 *
 * ##：复活效果（契约 §75.3 / 业务规则 §32 R4）
 *
 * 第 **6.9** 步加在必然先手之后：`revive_effect` **可选、缺省 0**，只收 0 / 1（其它值 → `40000`）。
 * 它**与物品类型无关**（`heal_amount` / `weapon_damage` 是类型条件字段，这一列不是）：
 * 「这件物品是否带复活效果」是效果语义。语义只有一条：**生命值归 0 的角色只可被拥有复活效果的
 * 技能与物品增加生命值**——本类只负责这一列的值合法，读它的闸门在
 * {@link com.flyfish.prd.item.ItemUseService#applyUse}（§75.4）。
 *
 * ##：两个距离字段（契约 §59 / 应用层校验第 70 条；下界变更见契约 §77 / 业务规则 §34）
 *
 * 第 **6.10** 步加在复活效果之后：
 * - `attack_range`（武器攻击距离）：**仅 {@code item_type = WEAPON} 可填**；武器缺省 / 空 → **1**，
 *   非武器必须为空（填非空 → `40000`）。读侧只有 `WEAPON_DAMAGE` 的距离判定；范围 **1~99**，
 *   越界 → `40000`。**契约 §77 不放开它的下界**（武器攻击距离仍 1~99，空手 = 1）；
 * - `use_range`（物品使用距离）：任何类型都可填，缺省 / 空 → **1**；范围 **0~99**，越界 → `40000`。
 *   读侧只有 `ITEM_USE` 的距离判定。**0 = 只可以作用于自身**（契约 §77 / 业务规则 §34）：
 *   释放点只能是使用者所在格（距离 0），距离 ≥ 1 的目标 / 释放点 → `40949`。
 * 与 `hand_hold_mode` 同形：都归一成一个值而不是留 `null`（`use_range` 的「没填」等价于 1，
 * 而 `0` 是**另一个合法值**，不能被当成"没填"再归一成 1）。
 *
 * ## 作用距离（契约 §76.2 / 业务规则 §33 R1）
 *
 * 第 **6.10.5** 步加在两个距离字段之后、物品图标之前：`effect_range` **任何类型都可填**，
 * **可选、缺省 / 空 → 0**，范围 **0~99**（越界 → `40000`）。0 = 只作用释放点那一格（旧单目标行为）。
 * 语义是**作用范围的半径**：以释放点为中心的**切比雪夫距离**（邻格 = 8 邻，§21.1）
 * ≤ 作用距离的地图格都被作用。它只决定作用集合的大小，不作「能不能用在那里」的判定——那是
 * `use_range`。**PUT 不传即回到 0**（整体替换，与 `use_range` 不传即回到 1 同源）。
 *
 * ## 物品图标（默认素材通用规则 §25 R5）
 *
 * 第 **6.11** 步加在两个距离字段之后：`icon_url` **可选、≤ 500**，超长 → `40000`。
 * 它是自由文本，**不做 URL 形态校验、不强制必填**——'必须上传图标或使用默认图标'由界面保证
 * （§25 R5），后端强制非空会把「用默认物品图标」这条兜底路堵死。
 * 默认图不是一张而是**按 `item_type` 挑的七张**（未知 / 空落通用兜底图），但选图与补值
 * 全在读侧（{@code DefaultAssets.itemIconUrl}，§25 R3）：本类只负责"用户填了什么就存什么"。
 *
 * ## 增减益行（批次 81，契约 §78.2 / 业务规则 §35 R1）
 *
 * `buffs` 是物品定义的**整体替换子表**（`T_ITEM_BUFF`）：每次保存先删旧行再按新列表插入，
 * 同一事务；不传 / `null` = 清空全部行。判序严格照契约 §78.2 的判序表 1~10：
 *
 * 1. 行数 ≤ **50** → `40000`；
 * 2. 行内 `buffId` 必填、同一 `(buffId, targetType, timingType)` 不能重复 → `40000`；
 * 3. 增减益定义不存在 → **`40432`**；
 * 4. 增减益定义停用 → `40000`；
 * 5. `targetType` / `timingType` 取对应字典的启用码值 → `40000`（缺省 `SELF` / `HOLD`）；
 * 6. `durationRounds` 缺省取 `T_BUFF.duration_rounds`（再空按 1），1~99 → `40000`（物品没有无限回合）；
 * 9. `targetType = USE_TARGET` → `timingType` **归一为 `USE`**（用户规则 8，不报错）；
 * 10. `timingType = USE` 的行只允许出现在**消耗品**（`item_type = CONSUMABLE`）上 → `40000`。
 *
 * 第 9 条是**归一化**而不是报错，所以它必须在第 2 条判重之前做：唯一键把 `timing_type` 算进去了，
 * 若先判重再归一，「同一增减益 + `USE_TARGET` + `HOLD` / `USE` 两行」会以约束违例掉成 500。
 *
 * 读侧 `buffs` 按 **`buffId` 升序**（契约 §78.2），`buffName` / `buffCategory` / `effects` 按定义批量展开
 * （一次取一批，不做 N+1）；标签取字典，取不到回落成码值。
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
 * 「武器修正」项，由 `BattleService` 在武器伤害行动里直接读（§44）。
 */
@Service
public class ItemService {

    /** 文本上限：契约 §26.2。 */
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_DESC_LENGTH = 2000;

    /** 消耗品治疗量上限（契约 §39.2：`heal_amount` 0~999）。 */
    private static final int MAX_HEAL_AMOUNT = 999;

    /** 武器伤害上限（契约 §44.2 / 校验第 62 条：`weapon_damage` 0~999）。 */
    private static final int MAX_WEAPON_DAMAGE = 999;

    /**
     * 两个距离字段的范围：`attack_range` **1~99**（契约 §59，不随 §77 放开），
     * `use_range` **0~99**（契约 §77 / 业务规则 §34：0 = 只可以作用于自身）。空 / NULL 都 = 1。
     *
     * 两者**下界不同**，所以校验方法带下界参数（{@link #assertRange}）：
     * 曾经共用 `MIN_RANGE = 1` 一组常量，那是批次 80（D101）之前的口径。
     */
    private static final int MIN_ATTACK_RANGE = 1;
    private static final int MIN_USE_RANGE = 0;
    private static final int MAX_RANGE = 99;
    private static final int DEFAULT_RANGE = 1;

    /** 作用距离范围（契约 §76.2 / 业务规则 §33 R1：`effect_range` 0~99，空 = 0）。 */
    private static final int MIN_EFFECT_RANGE = 0;
    private static final int MAX_EFFECT_RANGE = 99;
    private static final int DEFAULT_EFFECT_RANGE = 0;

    /** 物品图标地址上限（默认素材通用规则 §25 R5：`iconUrl` ≤ 500，与列宽同源）。 */
    private static final int MAX_ICON_URL_LENGTH = 500;

    /** 增减益行上限（契约 §78.2 判序第 1 条）。 */
    private static final int MAX_BUFF_ROWS = 50;

    /** 增减益行的作用回合数范围（契约 §78.2 判序第 6 条：1~99；**物品没有无限回合**）。 */
    private static final int MIN_BUFF_ROUNDS = 1;
    private static final int MAX_BUFF_ROUNDS = 99;

    /** 增减益定义没填 `duration_rounds` 时的缺省（契约 §78.2 判序第 6 条「空按 1」）。 */
    private static final int DEFAULT_BUFF_ROUNDS = 1;

    private final ItemRepository itemRepository;
    private final DictService dictService;
    private final JdbcTemplate jdbc;
    private final ItemBuffRepository itemBuffRepository;
    private final BuffRepository buffRepository;
    private final BuffEffectRepository buffEffectRepository;
    private final BuffVisibility buffVisibility;

    public ItemService(ItemRepository itemRepository, DictService dictService, JdbcTemplate jdbc,
                       ItemBuffRepository itemBuffRepository, BuffRepository buffRepository,
                       BuffEffectRepository buffEffectRepository, BuffVisibility buffVisibility) {
        this.itemRepository = itemRepository;
        this.dictService = dictService;
        this.jdbc = jdbc;
        this.itemBuffRepository = itemBuffRepository;
        this.buffRepository = buffRepository;
        this.buffEffectRepository = buffEffectRepository;
        this.buffVisibility = buffVisibility;
    }

    // ---------- 读 ----------

    /**
     * 列表：**默认只出启用项**；可选 `itemType` 过滤；`status = DISABLED` 是店家 / 管理员的能力
     * （契约 §53.3：由「仅管理员」放宽到 `SHOP_OR_ADMIN`，**玩家仍 `40300`**）。
     *
     * 非 `canManage` 传 `DISABLED` → `40300`（而不是静默忽略——静默忽略会让调用方以为
     * 「已停用的东西查不到但接口说成功」，把权限问题伪装成数据问题）。
     */
    @Transactional(readOnly = true)
    public List<ItemDtos.ItemView> list(String itemType, String status, boolean canManage) {
        String typeFilter = blankToNull(itemType);
        if (typeFilter != null) {
            dictService.requireCode(ItemTypes.DICT_TYPE, typeFilter, "itemType");
        }

        String statusFilter = resolveListStatus(status, canManage);

        List<ItemEntity> items = typeFilter == null
                ? itemRepository.findByStatusOrderByCreatedAtDescItemIdAsc(statusFilter)
                : itemRepository.findByItemTypeAndStatusOrderByCreatedAtDescItemIdAsc(typeFilter, statusFilter);

        Map<String, List<ItemDtos.ItemEffectView>> effects =
                effectsOf(items.stream().map(ItemEntity::getItemId).toList());
        Map<String, List<ItemDtos.ItemBuffView>> buffs = buffsOf(
                items.stream().map(ItemEntity::getItemId).toList());
        return items.stream()
                .map(item -> ItemDtos.ItemView.of(item,
                        effects.getOrDefault(item.getItemId(), List.of()),
                        buffs.getOrDefault(item.getItemId(), List.of())))
                .toList();
    }

    /** 详情（**任意状态**都可读，契约 §26.2）；不存在 → `40415`。响应带 `effects` 与 `buffs`。 */
    @Transactional(readOnly = true)
    public ItemDtos.ItemView detail(String itemId) {
        return viewOf(requireItem(itemId));
    }

    /** 单条视图（带 effects 与 buffs）：详情 / 写接口回显 / 启停回显都走它，形状只有一处定义。 */
    private ItemDtos.ItemView viewOf(ItemEntity item) {
        List<String> ids = List.of(item.getItemId());
        List<ItemDtos.ItemEffectView> effects = effectsOf(ids)
                .getOrDefault(item.getItemId(), List.of());
        List<ItemDtos.ItemBuffView> buffs = buffsOf(ids)
                .getOrDefault(item.getItemId(), List.of());
        return ItemDtos.ItemView.of(item, effects, buffs);
    }

    // ---------- 写 ----------

    /**
     * 建物品定义（{@code SHOP_OR_ADMIN}）。新定义一律**启用**起步；**创建者归属 = 调用者**。
     *
     * `creatorId` 只由控制器从令牌取（{@code CurrentUser.id()}）；请求体 `SaveItemRequest` 里没有这一项
     * （多传的 `creatorId` 会被 Jackson 当未知字段忽略），所以库里这一列永远来自服务端（契约 §53.10）。
     */
    @Transactional
    public ItemDtos.ItemView create(String creatorId, ItemDtos.SaveItemRequest request) {
        ValidItem valid = validate(request);
        LocalDateTime now = LocalDateTime.now();

        ItemEntity item = ItemEntity.create(UserService.newId(), now);
        item.setCreatorId(creatorId);
        apply(item, valid);
        // 新定义从「启用」起步：停用是管理员显式动作（/disable），不是默认值
        item.setStatus(ItemStatuses.ENABLED);
        itemRepository.save(item);

        replaceEffects(item.getItemId(), valid.effects(), now);
        replaceBuffs(item.getItemId(), valid.buffs(), now);
        return detail(item.getItemId());
    }

    /**
     * 改物品定义（{@code SHOP_OR_ADMIN}）。**不含 status**（启停是独立端点）。
     *
     * 判序（契约 §53.3）：不存在 → `40415`；**归属判在字段校验之前**（改别人的东西不该先报参数错）——
     * 管理员放行，店家只能改自己创建的，否则 `40302`。字段规则与 POST 同一套，
     * 且 PUT 是**整体替换**（契约 §26.2）。
     */
    @Transactional
    public ItemDtos.ItemView update(String itemId, String callerId, boolean admin,
                                    ItemDtos.SaveItemRequest request) {
        ItemEntity item = requireOwnedItem(itemId, callerId, admin);
        ValidItem valid = validate(request);

        apply(item, valid);
        item.setUpdatedAt(LocalDateTime.now());
        itemRepository.save(item);

        replaceEffects(itemId, valid.effects(), item.getUpdatedAt());
        replaceBuffs(itemId, valid.buffs(), item.getUpdatedAt());
        return detail(itemId);
    }

    /**
     * 启用（{@code SHOP_OR_ADMIN}，幂等）：重复启用不报错、不改状态以外的东西。
     * 归属判定与 {@link #update} 同一套（管理员放行；店家只能启停自己创建的，否则 `40302`）。
     *
     * 「停用挡住什么」在本批只有一条口径：**停用的物品不能再发给角色**
     * （§26.3 加物品第 2 步）；已持有的不受影响。
     */
    @Transactional
    public ItemDtos.ItemView enable(String itemId, String callerId, boolean admin) {
        return setStatus(itemId, callerId, admin, ItemStatuses.ENABLED);
    }

    /** 停用（{@code SHOP_OR_ADMIN}，幂等）。归属判定同 {@link #enable}。 */
    @Transactional
    public ItemDtos.ItemView disable(String itemId, String callerId, boolean admin) {
        return setStatus(itemId, callerId, admin, ItemStatuses.DISABLED);
    }

    private ItemDtos.ItemView setStatus(String itemId, String callerId, boolean admin, String status) {
        ItemEntity item = requireOwnedItem(itemId, callerId, admin);
        item.setStatus(status);
        item.setUpdatedAt(LocalDateTime.now());
        itemRepository.save(item);
        return detail(itemId);
    }

    /**
     * 取物品并断言**当前调用者能维护它**（契约 §53.3）：
     * 管理员放行；店家要求 `creator_id` 非空且等于调用者，否则 `40302`。
     *
     * `creator_id` 为空的历史物品对店家一律 `40302`——空**不是**「公共物品」，只有管理员能维护
     * （§53.10）。判序：先 `requireItem`（`40415`），再判归属，所以「不存在」永远报 `40415`。
     */
    private ItemEntity requireOwnedItem(String itemId, String callerId, boolean admin) {
        ItemEntity item = requireItem(itemId);
        if (admin) {
            return item;
        }
        if (item.getCreatorId() == null || !item.getCreatorId().equals(callerId)) {
            throw new BizException(ErrorCode.NOT_OWNER);
        }
        return item;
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

    /**
     * 演示数据用（契约 §53.3）：把**名字匹配且 `creator_id` 为空**的物品补上创建者。
     *
     * 为什么需要它：`T_ITEM` 的归属列是本批加的，**老演示库**里那 4 件演示物品的 `creator_id` 是空的，
     * 而演示种子的幂等键是物品名（不会重建这些行）——不补的话，demo_shop 在演示环境里改不了自己的物品。
     *
     * 语义就是「**只补空，不覆盖**」：已有值的一律不动（不出现「老库跑一次种子把归属改掉」）；
     * 名字找不到、名字或创建者为空都**静默返回**，因为这是种子器的补数据动作，不是对外接口——
     * 它不该让启动失败（§53.6 同一条「绝不让启动失败」的纪律）。
     *
     * 用一条 `UPDATE ... WHERE creator_id IS NULL` 而不是「先查实体再改」：`T_ITEM` 没有名字唯一约束，
     * 按名字可能命中多行，先查后改要逐个处理；一条 UPDATE 天然就是「所有同名且为空的行都补上」，
     * 也是「已有值不改」最直白的表达。
     */
    @Transactional
    public void backfillCreatorIfAbsent(String itemName, String creatorId) {
        String name = blankToNull(itemName);
        String creator = blankToNull(creatorId);
        if (name == null || creator == null) {
            return;
        }
        jdbc.update("update public.t_item set creator_id = ?, updated_at = ? "
                        + "where item_name = ? and creator_id is null",
                creator, LocalDateTime.now(), name);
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

        // 2.5 契约 §32（D41，校验第 47 条）：is_currency 与 item_type 是**双条件**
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
        // 契约 §32（校验第 47 条）：货币的体积必须是 0（它不占仓库容量）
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

        // 6.5 （D53，契约 §39.2 / 校验第 57 条）：治疗量 0~999，且仅消耗品可 > 0。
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

        // 6.6 （契约 §44.4 / 校验第 62 条）：武器伤害 0~999，且仅武器可 > 0。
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

        // 6.7 （契约 §49.2 / 校验第 65 条）：手持方式只对武器有意义。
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

        // 6.8 （契约 §52.2 / 校验第 68 条）：必然先手，缺省按 0 读，只收 0 / 1。
        //     与 is_currency 同一条归一化写法（「null 与 0 都表示不声明」，前端不必区分）。
        Integer firstStrike = request.firstStrike() == null ? 0 : request.firstStrike();
        if (firstStrike != 0 && firstStrike != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "firstStrike 只接受 0 或 1");
        }

        // 6.9 （契约 §75.3 / 业务规则 §32 R4）：复活效果，缺省按 0 读，只收 0 / 1。
        //     与 itemType 无关——它是效果语义，不是类型条件字段（读它的加血闸门在 ItemUseService）。
        Integer reviveEffect = request.reviveEffect() == null ? 0 : request.reviveEffect();
        if (reviveEffect != 0 && reviveEffect != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "reviveEffect 只接受 0 或 1");
        }

        // 6.10 （契约 §59 / 校验第 70 条；下界变更见契约 §77 / 业务规则 §34）：
        //   - attackRange 仅武器可填（武器缺省 / 空 → 1，非武器必须为空），范围 1~99；
        //   - useRange 任何类型都可填（缺省 / 空 → 1），范围 0~99（0 = 只可以作用于自身）；
        //   越界 → 40000。两者下界不同，所以各传自己的下界。
        Integer attackRange = request.attackRange();
        if (ItemTypes.WEAPON.equals(itemType)) {
            if (attackRange == null) {
                attackRange = DEFAULT_RANGE;
            } else {
                assertRange(attackRange, "attackRange", MIN_ATTACK_RANGE);
            }
        } else if (attackRange != null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只有武器能填 attackRange（当前 itemType=" + itemType + "）");
        }
        Integer useRange = request.useRange() == null ? DEFAULT_RANGE : request.useRange();
        assertRange(useRange, "useRange", MIN_USE_RANGE);

        // 6.10.5 （契约 §76.2 / 业务规则 §33 R1）：作用距离，任何类型都可填，
        //        缺省 / 空 → 0，范围 0~99（0 = 只作用释放点那一格）。
        Integer effectRange = request.effectRange() == null
                ? DEFAULT_EFFECT_RANGE : request.effectRange();
        if (effectRange < MIN_EFFECT_RANGE || effectRange > MAX_EFFECT_RANGE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "effectRange 必须在 " + MIN_EFFECT_RANGE + " ~ " + MAX_EFFECT_RANGE
                            + " 之间，当前 " + effectRange);
        }

        // 6.11 物品图标可选、≤ 500，超长 → 40000（默认素材通用规则 §25 R5）。
        //      原样落库（空白也原样留着，等读侧按类型解析成默认图，§25 R3）——
        //      `T_ITEM.icon_url` 存的就是"用户填了什么"，空串与 null 在读侧同义。
        assertTextWithinLimit(request.iconUrl(), MAX_ICON_URL_LENGTH, "iconUrl");

        // 7. 可堆叠：只收 0 / 1，缺省 0
        Integer stackable = request.stackable();
        if (stackable == null) {
            stackable = 0;
        }
        if (stackable != 0 && stackable != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "stackable 只接受 0 或 1");
        }
        // 契约 §32（校验第 47 条）：货币必须可堆叠（仓库里按数量合计，不占行数）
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

        // 9. 增减益行（批次 81，契约 §78.2 判序表 1~10）
        List<ValidItemBuff> buffs = validateBuffRows(request.buffs(), itemType);

        return new ValidItem(itemName, itemType, armorPart, volume, capacity,
                request.itemDesc(), request.effectDesc(), healAmount, weaponDamage, handHoldMode,
                stackable, isCurrency, firstStrike, reviveEffect, attackRange, useRange,
                effectRange, request.iconUrl(), checked, buffs);
    }

    /**
     * 增减益行的统一校验（批次 81，契约 §78.2 判序表 1~10；**判序即优先级**）。
     *
     * 分档而不是逐行判：同一档的规则对**所有行**都过一遍才进下一档，这样
     * 「第 3 行定义停用、第 5 行定义不存在」报的是「不存在」（档 3 先于档 4）。
     *
     * 档 2 内先做**缺省 + 第 9 条归一**（`USE_TARGET` → `timingType = USE`）再判重：
     * 唯一键把 `timing_type` 算进去了，不先归一的话「同一增减益 + `USE_TARGET` + HOLD / USE 两行」
     * 会以约束违例掉成 500（见类注释）。
     */
    private List<ValidItemBuff> validateBuffRows(List<ItemDtos.SaveItemBuffItem> rows,
                                                 String itemType) {
        // 1. 行数 ≤ 50（契约 §78.2 判序第 1 条）
        if (rows != null && rows.size() > MAX_BUFF_ROWS) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "buffs 行数不能超过 " + MAX_BUFF_ROWS + "，当前 " + rows.size());
        }
        if (rows == null || rows.isEmpty()) {
            // 不传 / null = 空数组 = 清空全部行（契约 §78.2：PUT 整体替换）
            return List.of();
        }

        // 2. 行内 buffId 必填；targetType 缺省 SELF、timingType 缺省 HOLD；
        //    第 9 条归一见下；同一 (buffId,targetType,timingType) 不能重复
        List<NormalizedItemBuff> normalized = new ArrayList<>(rows.size());
        Set<String> seen = new HashSet<>();
        for (ItemDtos.SaveItemBuffItem row : rows) {
            if (row == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "buffs 里不能有 null 项");
            }
            String buffId = blankToNull(row.buffId());
            if (buffId == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "buffs[].buffId 必填");
            }
            String targetType = blankToNull(row.targetType());
            if (targetType == null) {
                targetType = ItemBuffTargets.SELF;
            }
            String timingType = blankToNull(row.timingType());
            if (timingType == null) {
                timingType = ItemBuffTimings.HOLD;
            }
            // 9. 作用对象 = 被使用对象 → 作用时点固定为「使用」（用户规则 8；后端归一、不报错）
            if (ItemBuffTargets.USE_TARGET.equals(targetType)) {
                timingType = ItemBuffTimings.USE;
            }
            if (!seen.add(buffId + "\u0000" + targetType + "\u0000" + timingType)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "buffs 里同一个增减益 + 作用对象 + 作用时点不能出现两次："
                                + buffId + " / " + targetType + " / " + timingType);
            }
            normalized.add(new NormalizedItemBuff(buffId, row.durationRounds(),
                    targetType, timingType));
        }

        // 3. 增减益定义存在 → 40432（批量取；逐行按输入顺序报第一个不存在的）
        List<String> buffIds = normalized.stream().map(NormalizedItemBuff::buffId).toList();
        Map<String, BuffEntity> definitions = buffDefinitions(buffIds);
        for (NormalizedItemBuff row : normalized) {
            if (!definitions.containsKey(row.buffId())) {
                // 写入口只要求「定义存在」，不看调用者可见性（契约 §78.6：技能 / 物品是公共内容）
                throw new BizException(ErrorCode.BUFF_NOT_FOUND, "增减益不存在：" + row.buffId());
            }
        }

        // 4. 增减益定义启用 → 40000（停用的定义不能新挂到物品上，§70.4 第 6 条同一口径）
        for (NormalizedItemBuff row : normalized) {
            if (!BuffStatuses.ENABLED.equals(definitions.get(row.buffId()).getStatus())) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "增减益未启用，不能挂到物品上：" + row.buffId());
            }
        }

        // 5. targetType / timingType 取对应字典的启用码值 → 40000
        for (NormalizedItemBuff row : normalized) {
            dictService.requireCode(ItemBuffTargets.DICT_TYPE, row.targetType(),
                    "buffs[].targetType");
            dictService.requireCode(ItemBuffTimings.DICT_TYPE, row.timingType(),
                    "buffs[].timingType");
        }

        // 6 / 10. 作用回合数 1~99（缺省取定义，空按 1）+ 使用行只允许消耗品
        List<ValidItemBuff> checked = new ArrayList<>(normalized.size());
        for (NormalizedItemBuff row : normalized) {
            int rounds = row.durationRounds() == null
                    ? defaultBuffRounds(definitions.get(row.buffId()))
                    : row.durationRounds();
            if (rounds < MIN_BUFF_ROUNDS || rounds > MAX_BUFF_ROUNDS) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "buffs[].durationRounds 必须在 " + MIN_BUFF_ROUNDS + " ~ "
                                + MAX_BUFF_ROUNDS + " 之间（当前 " + rounds
                                + "）；物品没有无限回合");
            }
            if (ItemBuffTimings.USE.equals(row.timingType())
                    && !ItemTypes.CONSUMABLE.equals(itemType)) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "只有消耗品能挂「使用时点 = 使用」的增减益行（当前 itemType="
                                + itemType + "）");
            }
            checked.add(new ValidItemBuff(row.buffId(), rounds, row.targetType(), row.timingType()));
        }
        return checked;
    }

    /**
     * 距离字段的范围校验：`[min, 99]`，越界 → `40000`（契约 §59 / §77）。
     *
     * 下界由调用方给：`attack_range` = 1（契约 §59，§77 不放开），`use_range` = 0（契约 §77）。
     */
    private static void assertRange(int value, String field, int min) {
        if (value < min || value > MAX_RANGE) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    field + " 必须在 " + min + " ~ " + MAX_RANGE + " 之间，当前 " + value);
        }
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
        item.setReviveEffect(valid.reviveEffect());
        item.setAttackRange(valid.attackRange());
        item.setUseRange(valid.useRange());
        item.setEffectRange(valid.effectRange());
        item.setIconUrl(valid.iconUrl());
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

    /**
     * 整体替换一个物品的增减益行（写 `T_ITEM_BUFF`，契约 §78.2 / 业务规则 §35 R1）。
     *
     * 先删后插：批量 `delete` 是**立即执行**的 DML（`flushAutomatically` 先把事务里未落库的
     * 改动刷出去），不会出现 Hibernate「先插后删」撞 `uq_t_item_buff` 的顺序问题
     * （与 {@link #replaceEffects} 的先删后插同一条理由）。
     */
    private void replaceBuffs(String itemId, List<ValidItemBuff> buffs, LocalDateTime now) {
        itemBuffRepository.deleteAllOfItem(itemId);
        List<ItemBuffEntity> rows = new ArrayList<>(buffs.size());
        for (ValidItemBuff buff : buffs) {
            rows.add(ItemBuffEntity.create(UserService.newId(), itemId, buff.buffId(),
                    buff.durationRounds(), buff.targetType(), buff.timingType(), now));
        }
        itemBuffRepository.saveAll(rows);
    }

    /**
     * 一次读出若干物品的增减益行视图（契约 §78.2：按 **`buffId` 升序**）。
     *
     * 定义 / 效果行 / 字典标签各取一批（**不做 N+1**）。定义被外力删除（无外键，脏数据）时
     * 回显 `null` 名称与空效果，不把整张列表打成 500。
     */
    private Map<String, List<ItemDtos.ItemBuffView>> buffsOf(Collection<String> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        List<ItemBuffEntity> rows = itemBuffRepository
                .findByItemIdInOrderByItemIdAscBuffIdAscTargetTypeAscTimingTypeAsc(itemIds);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<String, BuffEntity> definitions = buffDefinitions(rows.stream()
                .map(ItemBuffEntity::getBuffId)
                .filter(buffId -> buffId != null)
                .toList());
        Map<String, List<BuffDtos.BuffEffectView>> effects = effectsByBuff(definitions.keySet());
        Map<String, String> categoryLabels = buffVisibility.categoryLabels();
        Map<String, String> targetLabels = dictLabels(ItemBuffTargets.DICT_TYPE);
        Map<String, String> timingLabels = dictLabels(ItemBuffTimings.DICT_TYPE);

        Map<String, List<ItemDtos.ItemBuffView>> byItem = new HashMap<>();
        for (ItemBuffEntity row : rows) {
            BuffEntity definition = row.getBuffId() == null
                    ? null : definitions.get(row.getBuffId());
            String category = definition == null ? null : definition.getBuffCategory();
            byItem.computeIfAbsent(row.getItemId(), key -> new ArrayList<>())
                    .add(new ItemDtos.ItemBuffView(
                            row.getBuffId(),
                            definition == null ? null : definition.getBuffName(),
                            category,
                            labelOf(categoryLabels, category),
                            row.getDurationRounds(),
                            row.getTargetType(),
                            labelOf(targetLabels, row.getTargetType()),
                            row.getBuffId() == null
                                    ? List.of()
                                    : effects.getOrDefault(row.getBuffId(), List.of()),
                            row.getTimingType(),
                            labelOf(timingLabels, row.getTimingType())));
        }
        return byItem;
    }

    /** 一次取一批增减益定义（校验判序 3 / 4 与读侧共用；批量读，不做 N+1）。 */
    private Map<String, BuffEntity> buffDefinitions(Collection<String> buffIds) {
        Map<String, BuffEntity> definitions = new HashMap<>();
        if (!buffIds.isEmpty()) {
            buffRepository.findAllById(new LinkedHashSet<>(buffIds))
                    .forEach(buff -> definitions.put(buff.getBuffId(), buff));
        }
        return definitions;
    }

    /** 一批增减益定义的效果行（按 `(effectTarget, attrCode)` 升序；调用方按 `buffId` 分组）。 */
    private Map<String, List<BuffDtos.BuffEffectView>> effectsByBuff(Collection<String> buffIds) {
        if (buffIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<BuffDtos.BuffEffectView>> byBuff = new HashMap<>();
        for (BuffEffectEntity effect : buffEffectRepository
                .findByBuffIdInOrderByBuffIdAscEffectTargetAscAttrCodeAsc(buffIds)) {
            byBuff.computeIfAbsent(effect.getBuffId(), key -> new ArrayList<>())
                    .add(new BuffDtos.BuffEffectView(effect.getEffectTarget(),
                            effect.getAttrCode(), effect.getEffectValue()));
        }
        return byBuff;
    }

    /**
     * 行的 `durationRounds` 缺省值：取增减益定义的 `T_BUFF.duration_rounds`
     * （**空按 1 读**，契约 §78.2 判序第 6 条）。
     */
    private static int defaultBuffRounds(BuffEntity definition) {
        Integer rounds = definition == null ? null : definition.getDurationRounds();
        return rounds == null ? DEFAULT_BUFF_ROUNDS : rounds;
    }

    /** 字典码值 → 中文标签（只出启用项；一次取全类型，不逐行查）。 */
    private Map<String, String> dictLabels(String dictType) {
        Map<String, String> labels = new HashMap<>();
        for (DictDtos.DictItemView item : dictService.listByType(dictType)) {
            if (item.itemCode() != null) {
                labels.put(item.itemCode(), item.itemLabel());
            }
        }
        return labels;
    }

    /** 取标签；取不到回落成码值本身（历史定义不该因为字典改动而变成空白标签）。 */
    private static String labelOf(Map<String, String> labels, String code) {
        if (code == null) {
            return null;
        }
        String label = labels.get(code);
        return label == null ? code : label;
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

    /**
     * 列表的 `status` 过滤口径（见 {@link #list}）。
     *
     * `DISABLED` 从「仅管理员」放宽到「店家 / 管理员」（契约 §53.3）；`canManage` 由控制器按
     * `CurrentUser.isShop()` 传入（管理员算店家，跨表决策 24），**玩家 `40300`**。
     */
    private static String resolveListStatus(String status, boolean canManage) {
        String requested = blankToNull(status);
        if (requested == null) {
            return ItemStatuses.ENABLED;
        }
        if (!ItemStatuses.ENABLED.equals(requested) && !ItemStatuses.DISABLED.equals(requested)) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "status 只接受 " + ItemStatuses.ENABLED + " 或 " + ItemStatuses.DISABLED);
        }
        if (ItemStatuses.DISABLED.equals(requested) && !canManage) {
            throw new BizException(ErrorCode.FORBIDDEN, "只有店家或管理员能查看停用的物品定义");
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
            int reviveEffect,
            Integer attackRange,
            Integer useRange,
            Integer effectRange,
            String iconUrl,
            List<ItemDtos.ItemEffectInput> effects,
            List<ValidItemBuff> buffs) {
    }

    /** 校验通过的增减益行（缺省值已补齐、`USE_TARGET` 的时点已归一为 `USE`）。 */
    private record ValidItemBuff(String buffId, int durationRounds, String targetType,
                                 String timingType) {
    }

    /** 增减益行校验的中间态：缺省值与第 9 条归一已做、取值尚未校验。 */
    private record NormalizedItemBuff(String buffId, Integer durationRounds, String targetType,
                                      String timingType) {
    }

    /** 属性子表的一行（只取读响应要用的三列）。 */
    private record EffectRow(String ownerId, String attrCode, Integer numValue) {
    }
}
