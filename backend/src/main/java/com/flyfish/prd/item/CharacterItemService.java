package com.flyfish.prd.item;

import com.flyfish.prd.character.CharacterCampaignLockService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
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
 *   背包 → **散放豁免**（它自己就是容量真源，不需要另有一件背包容纳它）；卡上还有散放物品时
 *   按契约 §95.3 处置：**必须人工确认**（`confirm=true`，否则 `40012`），确认后散放物品
 *   **全部搬走**（玩家卡 → 仓库；NPC 卡 → 移除）。非背包物品 → 必须有已装备背包（`40013`）、
 *   散放体积（含本件）≤ 容量（`40014`）；**玩家卡**在这两种拒绝情形下不报错、自动改道
 *   `warehouseService.receive(...)` 回仓库（卡上行 `REMOVED` + 清槽，仓库不足 `40017` 整笔回滚）；
 *   **NPC 卡**保持报错。
 * - **移除**：玩家卡 → 回仓库（可堆叠合并，不足 `40017` 整笔回滚）；NPC 卡 → 原「丢弃」语义。
 *   已装备背包的散放物品处置与卸下同一条（§95.3：确认 + 搬走）。
 * - **换装背包**（§95.2）：已装备背包时可以**直接装另一件背包**，要求新背包 `capacity` ≥ 当前
 *   （否则 `40019`）；旧背包回到散放，并按新容量复核散放体积（超 → `40014`）。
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
 * - 卸下 / 移除的是**已装备的背包**、且角色还有散放物品 → 按 §95.3 处置：**必须人工确认**
 *   （`confirm=true`，否则 `40012`），确认后散放物品**全部搬走**（玩家卡回仓库 / NPC 卡移除）；
 *   移除**散放**的背包不受限制（它本来就不提供容量）。批次 103 起 `40016` 已废止。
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
    /**
     * 战役锁的**唯一判定实现**（{@code CharacterCampaignLockService}）。这里只用来判
     * 「这张卡是不是在未结束战役里 ACTIVE」——批次 123 的「战役中不许卸下背包」需要它，
     * 不另写一份 SQL。
     */
    private final CharacterCampaignLockService campaignLockService;
    /**
     * 战役内展示读镜像（D161 续）用：四张副本表没有 JPA 实体，只能直接读表。
     * 写路径仍然只走 {@link CharacterItemRepository}，这里不写任何东西。
     */
    private final JdbcTemplate jdbc;
    /**
     * **生效生命值的唯一读口**（D95 双轨）：NPC 读战役副本、玩家卡读实际卡，空值按 0。
     * 用于「死亡状态（生效生命值 ≤ 0）的角色不能接收发放 / 赠予的物品」——判定与
     * {@code BattleService#requireGhostCanOnlyEndTurn}、`/board.characters[].ghost` 同一读口。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader;

    public CharacterItemService(CharacterItemRepository repository,
                                CharacterService characterService,
                                ItemService itemService,
                                DictService dictService,
                                UserService userService,
                                WarehouseService warehouseService,
                                CharacterCapService capService,
                                CharacterCampaignLockService campaignLockService,
                                JdbcTemplate jdbc,
                                com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader campaignSnapshotReader) {
        this.repository = repository;
        this.characterService = characterService;
        this.itemService = itemService;
        this.dictService = dictService;
        this.userService = userService;
        this.warehouseService = warehouseService;
        this.capService = capService;
        this.campaignLockService = campaignLockService;
        this.jdbc = jdbc;
        this.campaignSnapshotReader = campaignSnapshotReader;
    }

    // ---------- 读 ----------

    /**
     * 持有列表 + 汇总（GET）：**卡主，或该角色未结束战役的店家 / 管理员**（2026-11-25 用户反馈）。
     *
     * 其它人走**读入口** → `40406`：别人的角色卡上的东西对当前调用方不可见
     * （§26.1「不可见 → 40406」；与 {@code CharacterService} 的读 / 写两个入口同一条分工）。
     * 放宽只为「战役桌面查看玩家卡」：店家切到自己战役里的玩家卡时背包 / 装备要能显示；
     * 写入口不变（仍是卡主）。
     */
    @Transactional(readOnly = true)
    public ItemDtos.CharacterItemsView list(String characterId, String userId) {
        characterService.requireItemReadableByAnyKind(characterId, userId);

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

    /**
     * 持有列表（**战役内展示读镜像**，D161 续）：`campaignCharacterId`（战役角色卡 id）非空、
     * 且它是**启用中的 NPC 镜像副本、副本归属这张卡**时，读
     * `T_CAMPAIGN_CHARACTER_ITEM_SNAPSHOT`（镜像副本，实际卡不动）；否则原样回
     * {@link #list(String, String)}——参数为空 / 玩家卡 / 未镜像 NPC / 副本不属于这张卡时，
     * 行为与以前完全一致（404 / 403 口径也完全不变）。
     *
     * <p>视图形状与 {@link #list(String, String)} 相同，唯一差别是 `characterItemId` 取副本的
     * `source_character_item_id`（前端后续动作按它映射回实际持有行）；物品定义仍按 `item_id`
     * 查 `T_ITEM`（{@link ItemService#itemsById}）；`backpackCapacity` / `looseVolume` 与
     * {@link #list(String, String)} 共用同一份口径（{@link #equippedBackpackOf} /
     * {@link #looseVolumeOf}），不复制第二份业务口径。
     */
    @Transactional(readOnly = true)
    public ItemDtos.CharacterItemsView list(String characterId, String userId,
                                            String campaignCharacterId) {
        // 判权沿用单参读口（卡主 / 该角色未结束战役的店家），副本参数不放宽也不收紧权限
        characterService.requireItemReadableByAnyKind(characterId, userId);

        String campaignId = blankToNull(campaignCharacterId);
        if (campaignId == null || !hasEnabledSnapshotOf(campaignId, characterId)) {
            return list(characterId, userId);
        }
        return campaignItemView(campaignId, characterId);
    }

    /**
     * 战役内物品列表：读副本表（`status = HELD`，并 join `T_CAMPAIGN_CHARACTER` 再校一次归属），
     * 按 `created_at` 升序——与 {@link #heldRows} 的「只出持有中、按创建时间升序」同一口径。
     */
    private ItemDtos.CharacterItemsView campaignItemView(String campaignCharacterId,
                                                         String characterId) {
        List<SnapshotItemRow> rows = jdbc.query(
                "select ci.source_character_item_id, ci.item_id, ci.equip_slot, ci.quantity,"
                        + " ci.status, ci.created_at, ci.updated_at"
                        + " from public.t_campaign_character_item_snapshot ci"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = ci.campaign_character_id"
                        + " where ci.campaign_character_id = ? and ci.status = ? and cc.character_id = ?"
                        + " order by ci.created_at asc, ci.source_character_item_id asc",
                (rs, rowNum) -> new SnapshotItemRow(
                        rs.getString("source_character_item_id"), rs.getString("item_id"),
                        rs.getString("equip_slot"), rs.getObject("quantity", Integer.class),
                        rs.getString("status"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject("updated_at", LocalDateTime.class)),
                campaignCharacterId, HoldStatuses.HELD, characterId);

        Map<String, ItemEntity> items = itemService.itemsById(
                rows.stream().map(SnapshotItemRow::itemId).toList());
        List<HeldShape> shapes = rows.stream()
                .map(row -> new HeldShape(row.itemId(), row.equipSlot(),
                        row.quantity() == null ? 0 : row.quantity()))
                .toList();
        ItemEntity equippedBackpack = equippedBackpackOf(shapes, items);
        long looseVolume = looseVolumeOf(shapes, items);
        List<ItemDtos.CharacterItemView> views = rows.stream()
                .map(row -> ItemDtos.CharacterItemView.of(
                        transientItemRow(row, characterId), items.get(row.itemId())))
                .toList();

        return new ItemDtos.CharacterItemsView(
                equippedBackpack == null ? null : equippedBackpack.getCapacity(),
                looseVolume,
                views);
    }

    /**
     * 把副本行拼成一个**内存里的** {@link CharacterItemEntity}（D161 续）：只为复用
     * {@link ItemDtos.CharacterItemView#of} 的展示口径（图标生效值 / 默认图判定 / 定义缺失容错），
     * **不落库、不回写**——它从未被 JPA 托管，只是视图构造的原料。
     */
    private static CharacterItemEntity transientItemRow(SnapshotItemRow row, String characterId) {
        CharacterItemEntity transientRow = CharacterItemEntity.create(
                row.sourceCharacterItemId(), row.createdAt());
        transientRow.setCharacterId(characterId);
        transientRow.setItemId(row.itemId());
        transientRow.setEquipSlot(row.equipSlot());
        transientRow.setQuantity(row.quantity());
        transientRow.setStatus(row.status());
        transientRow.setUpdatedAt(row.updatedAt());
        return transientRow;
    }

    /**
     * 一份**启用中的镜像副本**（`T_CAMPAIGN_CHARACTER_SNAPSHOT`）是否**归属这张实际卡**（D161 续）：
     * 归属真源是 `T_CAMPAIGN_CHARACTER.character_id`，副本表只按 `campaign_character_id` 关联。
     * 玩家卡没有副本行（镜像只给 NPC 卡），所以这条同时就是「是不是 NPC 镜像」的开关。
     */
    private boolean hasEnabledSnapshotOf(String campaignCharacterId, String characterId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character_snapshot s"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = s.campaign_character_id"
                        + " where s.campaign_character_id = ? and s.status = ? and cc.character_id = ?",
                Integer.class, campaignCharacterId, "ENABLED", characterId);
        return count != null && count > 0;
    }

    /** 一行物品副本（D161 续；id / 数量 / 状态原样读出，展示口径不在这里改写）。 */
    private record SnapshotItemRow(String sourceCharacterItemId, String itemId, String equipSlot,
                                   Integer quantity, String status,
                                   LocalDateTime createdAt, LocalDateTime updatedAt) {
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

    // ---------- 战役桌面：主持人发放物品 / 行动者赠予物品（D183，契约 §158）----------

    /**
     * 宿主标记：这张卡在 `campaignId` 里对应的战役角色行（必须是 ACTIVE），返回 `{campaignCharacterId, characterId}`。
     * 只给发放 / 赠予用；不属于本战役或非 ACTIVE → `40414`，不存在 → `40411`。
     */
    private record CampaignCardRef(String campaignCharacterId, String characterId) {
    }

    private CampaignCardRef requireActiveCampaignCard(String campaignId, String campaignCharacterId) {
        if (campaignId == null || campaignId.isBlank()) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                 // 40411
        }
        if (campaignCharacterId == null || campaignCharacterId.isBlank()) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);       // 40414
        }
        List<CampaignCardRef> rows = jdbc.query(
                "select campaign_character_id, character_id from public.t_campaign_character"
                        + " where campaign_id = ? and campaign_character_id = ? and status = ?",
                (rs, rowNum) -> new CampaignCardRef(rs.getString(1), rs.getString(2)),
                campaignId, campaignCharacterId, "ACTIVE");
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.CAMPAIGN_CHARACTER_NOT_FOUND);       // 40414
        }
        return rows.get(0);
    }

    /**
     * **死亡状态的角色不能接收物品**（用户 2026-12-15 口径：「不可向死亡状态的角色发放和赠予物品」）。
     *
     * <p>死亡 = **生效生命值 ≤ 0（空按 0）** —— 与业务规则 §32 R1 鬼魂态、§79 死亡立绘、
     * `/board.characters[].ghost` 以及 `BattleService#requireGhostCanOnlyEndTurn` 同一个读口
     * （{@link #campaignSnapshotReader}）：NPC 读战役副本、玩家卡读实际卡，不另写 SQL。
     * 不满足 → 复用 `40916 CHARACTER_NOT_FIGHTABLE`（不新增错误码），message 写明是目标已死亡。
     *
     * @param campaignCharacterId 接收方战役角色卡 ID
     * @param actionLabel         动作名（「发放」「赠予」），只进 message
     */
    public void requireRecipientAlive(String campaignCharacterId, String actionLabel) {
        com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader.EffectiveStats stats =
                campaignSnapshotReader.statsOf(campaignCharacterId);
        Integer health = stats == null ? null : stats.healthPoint();
        if (health == null || health <= 0) {
            throw new BizException(ErrorCode.CHARACTER_NOT_FIGHTABLE,
                    "目标角色已死亡（生效生命值 ≤ 0），不能" + actionLabel + "物品");   // 40916
        }
    }

    /**
     * **主持人发放物品**（契约 §158.2，D183）：
     * 把一件启用的物品定义直接发到本战役某张在用角色卡的背包（散放）。
     *
     * <p>判定顺序：调用者必须是本战役店家 / 管理员（`40302` / `40300`，`ADMIN` 不特殊）
     * → 战役终态 `40902` → 战役角色行属于本战役且 `ACTIVE`（`40414`）
     * → **目标存活**（死亡 = 生效生命值 ≤ 0，空按 0 → `40916`）
     * → 物品存在且启用（`40415` / `40000`）
     * → 复用 {@link #append} 的全部容量 / 堆叠校验（`40013` / `40014` / `40000`）。
     * 玩家卡与 NPC 卡同口径：**凭空发放**，不走仓库、不扣任何人。
     *
     * <p>发给镜像中的 NPC 时，同步把真源持有行写进战役物品副本表（双轨读才看得到）。
     * 不写行动流水、不写操作日志、不结束任何人的回合。
     */
    @Transactional
    public ItemDtos.CharacterItemsView grantToCampaignCharacter(String campaignId,
                                                                String campaignCharacterId,
                                                                String itemId,
                                                                Integer quantity,
                                                                String operatorId) {
        requireCampaignOperatorForGrant(campaignId, operatorId);                  // 40411 / 40302 / 40300
        String status = jdbc.queryForObject(
                "select status from public.t_campaign where campaign_id = ?", String.class, campaignId);
        if (status != null && com.flyfish.prd.campaign.CampaignStatuses.isTerminal(status)) {
            throw new BizException(ErrorCode.STATUS_TRANSITION_NOT_ALLOWED,
                    "战役已结束，不能再发放物品");                                   // 40902
        }
        CampaignCardRef card = requireActiveCampaignCard(campaignId, campaignCharacterId); // 40414
        requireRecipientAlive(card.campaignCharacterId(), "发放");                    // 40916
        ItemEntity item = itemService.requireEnabled(itemId);                      // 40415 / 40000
        append(card.characterId(), item, quantity);
        syncCampaignItemSnapshot(card.campaignCharacterId(), card.characterId());
        return list(card.characterId(), operatorId, card.campaignCharacterId());
    }

    /**
     * 发放 / 赠予的权限判定：本战役店家或管理员放行（`ADMIN` 同样能发，因为管理员是特殊的店家）；
     * 别的店家 → `40302`；其余（玩家）→ `40300`。与 `CampaignService#requireCampaignOperator`
     * （推进章节）同一判定，错误码与 message 按发放语义写。
     */
    private void requireCampaignOperatorForGrant(String campaignId, String operatorId) {
        List<String> shops = jdbc.queryForList(
                "select shop_id from public.t_campaign where campaign_id = ?", String.class, campaignId);
        if (shops.isEmpty()) {
            throw new BizException(ErrorCode.CAMPAIGN_NOT_FOUND);                 // 40411
        }
        if (shops.get(0) != null && shops.get(0).equals(operatorId)) {
            return;
        }
        UserEntity operator = userService.findByIdOrNull(operatorId);
        if (operator != null && Roles.ADMIN.equals(operator.getUserType())) {
            return;
        }
        if (operator != null && Roles.SHOP.equals(operator.getUserType())) {
            throw new BizException(ErrorCode.NOT_OWNER, "只能给自己开的战役发放物品");  // 40302
        }
        throw new BizException(ErrorCode.FORBIDDEN, "只有本战役的店家 / 管理员能发放物品"); // 40300
    }

    /**
     * **行动者赠予物品**（契约 §158.3，D183）：把源角色的一张持有行直接转给目标角色，
     * 无需目标确认；**先算目标容量（失败一行不动）→ 扣源 → 加目标 → 同步双方的战役物品副本**。
     *
     * <p>源行必须属于源角色且是 `HELD`（`40416`）；可堆叠 `1 ≤ quantity ≤ 源行数量`、不可堆叠恒 1（`40000`）。
     * 目标容量 / 背包前置全部复用 {@link #append}（`40013` / `40014`）。
     * 外层调用方（`BattleService#campaignGiveItem`）负责邻格 / 建筑 / 视野 / 一回合一次与行动记录；
     * 本方法只搬运物品。事务由外层 + 本方法 `@Transactional` 共同保证整笔回滚。
     */
    @Transactional
    public void transferBetweenCampaignCharacters(String sourceCharacterId,
                                                  String sourceCampaignCharacterId,
                                                  String targetCharacterId,
                                                  String targetCampaignCharacterId,
                                                  String characterItemId,
                                                  int quantity) {
        if (quantity < 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "quantity 必须 ≥ 1");
        }
        // 1) 源行：真源卡 HELD 行；镜像中的 NPC 以副本行数量为准
        CharacterItemEntity sourceRow = requireRow(sourceCharacterId, characterItemId);
        requireHeld(sourceRow);
        // 用户口径「物品来自背包」：只认**散放**（equip_slot 为空）的持有行；装备在槽位上的物品不在背包里
        if (sourceRow.getEquipSlot() != null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只能赠予背包里的物品（该物品已装备在槽位上，不在背包中）");
        }
        ItemEntity item = itemService.requireItem(sourceRow.getItemId());          // 40415
        boolean stackable = isStackable(item);
        if (!stackable && quantity != 1) {
            throw new BizException(ErrorCode.PARAM_INVALID, "不可堆叠物品的 quantity 必须等于 1");
        }
        int sourceQuantity = quantityOf(sourceRow);
        if (stackable && quantity > sourceQuantity) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "赠予数量超过持有数量（持有 " + sourceQuantity + "）");
        }
        if (hasEnabledSnapshotOf(sourceCampaignCharacterId, sourceCharacterId)) {
            // 镜像源：以副本行为准（战役内的消耗 / 增减都写副本）
            List<Integer> snapQuantities = jdbc.query(
                    "select quantity from public.t_campaign_character_item_snapshot"
                            + " where campaign_character_id = ? and source_character_item_id = ? and status = ?",
                    (rs, rowNum) -> rs.getObject(1, Integer.class),
                    sourceCampaignCharacterId, characterItemId, HoldStatuses.HELD);
            if (snapQuantities.isEmpty()) {
                throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                        "这条物品记录不存在（已移除或数量不足）");                   // 40416
            }
            int mirrorQuantity = snapQuantities.get(0) == null ? 0 : snapQuantities.get(0);
            if (mirrorQuantity < 1) {
                throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                        "这条物品记录不存在（已移除或数量不足）");                   // 40416
            }
            sourceQuantity = mirrorQuantity;
            if (stackable && quantity > sourceQuantity) {
                throw new BizException(ErrorCode.PARAM_INVALID,
                        "赠予数量超过持有数量（持有 " + sourceQuantity + "）");
            }
        }
        if (!stackable && sourceQuantity < 1) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                    "这条物品记录不存在（已移除或数量不足）");                       // 40416
        }
        // 2) 目标：复用 append 的全部校验 + 落库（失败整笔回滚）
        append(targetCharacterId, item, quantity);
        // 3) 扣源（真源卡行 + 镜像副本行同步）
        LocalDateTime now = LocalDateTime.now();
        int remaining = stackable ? sourceQuantity - quantity : 0;
        if (remaining <= 0) {
            sourceRow.setStatus(HoldStatuses.REMOVED);
            sourceRow.setQuantity(0);
            sourceRow.setEquipSlot(null);
        } else {
            sourceRow.setQuantity(remaining);
        }
        sourceRow.setUpdatedAt(now);
        repository.save(sourceRow);
        // 4) 同步双方的战役物品副本（镜像才写）
        syncCampaignItemSnapshot(sourceCampaignCharacterId, sourceCharacterId);
        syncCampaignItemSnapshot(targetCampaignCharacterId, targetCharacterId);
    }

    /**
     * 把真源卡上的 `HELD` 行同步进战役物品副本（仅当该战役角色有 ENABLED 快照）：
     * 按 `source_character_item_id` 对齐——缺失则插入、已存在则更新数量 / 状态 / 槽位。
     *
     * <p>用途：发放与赠予会让真源卡出现**新的**持有行；NPC 在战役内读副本表，
     * 不补副本就看不到刚发放 / 收到的物品。只对已有镜像的 NPC 生效（玩家卡没有副本行）。
     */
    @Transactional
    public void syncCampaignItemSnapshot(String campaignCharacterId, String characterId) {
        if (campaignCharacterId == null || campaignCharacterId.isBlank()
                || characterId == null || characterId.isBlank()
                || !hasEnabledSnapshotOf(campaignCharacterId, characterId)) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        // 先处理「真源已移除、副本仍 HELD」的行（消耗 / 赠予扣光）：副本同步置 REMOVED（数量 0 保留）
        List<Map<String, Object>> snapshotHeld = jdbc.queryForList(
                "select source_character_item_id, item_id, quantity from public.t_campaign_character_item_snapshot"
                        + " where campaign_character_id = ? and status = ?",
                campaignCharacterId, HoldStatuses.HELD);
        for (Map<String, Object> snap : snapshotHeld) {
            String sourceItemId = snap.get("source_character_item_id") == null
                    ? null : String.valueOf(snap.get("source_character_item_id"));
            if (sourceItemId == null) {
                continue;
            }
            CharacterItemEntity truth = repository.findById(sourceItemId).orElse(null);
            if (truth == null || !HoldStatuses.HELD.equals(truth.getStatus())) {
                jdbc.update("update public.t_campaign_character_item_snapshot"
                                + " set quantity = 0, status = ?, equip_slot = null, updated_at = ?"
                                + " where campaign_character_id = ? and source_character_item_id = ?",
                        HoldStatuses.REMOVED, now, campaignCharacterId, sourceItemId);
            }
        }
        for (CharacterItemEntity row : heldRows(characterId)) {
            Integer count = jdbc.queryForObject(
                    "select count(*) from public.t_campaign_character_item_snapshot"
                            + " where campaign_character_id = ? and source_character_item_id = ?",
                    Integer.class, campaignCharacterId, row.getCharacterItemId());
            if (count != null && count > 0) {
                jdbc.update("update public.t_campaign_character_item_snapshot"
                                + " set quantity = ?, status = ?, equip_slot = ?, updated_at = ?"
                                + " where campaign_character_id = ? and source_character_item_id = ?",
                        quantityOf(row), HoldStatuses.HELD, row.getEquipSlot(), now,
                        campaignCharacterId, row.getCharacterItemId());
            } else {
                jdbc.update("insert into public.t_campaign_character_item_snapshot"
                                + " (campaign_character_item_snapshot_id, campaign_character_id,"
                                + " source_character_item_id, item_id, equip_slot, quantity, status,"
                                + " created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        UserService.newId(), campaignCharacterId, row.getCharacterItemId(),
                        row.getItemId(), row.getEquipSlot(), quantityOf(row), HoldStatuses.HELD,
                        row.getCreatedAt() == null ? now : row.getCreatedAt(), now);
            }
        }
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

        // 该槽已有物品（40923）：先把业务码给出，唯一约束是并发下的最终防线。
        // 背包槽例外（契约 §95.2 / 应用层校验第 91 条，2026-11-17 用户拍板）：
        // **已装备背包时允许换装容积 ≥ 当前的背包**，旧背包变为散放；容积变小 → 40019。
        CharacterItemEntity occupant = repository
                .findFirstByCharacterIdAndEquipSlotOrderByCreatedAtAsc(characterId, equipSlot)
                .filter(other -> !other.getCharacterItemId().equals(row.getCharacterItemId()))
                .orElse(null);
        CharacterItemEntity replacedBackpack = null;
        if (occupant != null) {
            replacedBackpack = requireBackpackSwap(item, equipSlot, occupant);
        }
        // 换装后旧背包变散放：先按「新背包容量」复核散放体积，超了整笔拒绝（40014）
        if (replacedBackpack != null) {
            assertLooseVolumeFitsAfterSwap(characterId, item, row, replacedBackpack);
        }

        if (replacedBackpack != null) {
            // 唯一索引不带 status、也不容两个 BACKPACK：先让旧行腾槽并落库，再给新行占槽
            replacedBackpack.setEquipSlot(null);
            replacedBackpack.setUpdatedAt(LocalDateTime.now());
            repository.saveAndFlush(replacedBackpack);
        }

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
     * 1. 背包 → **散放豁免**（它自己就是容量真源）；卡上还有散放物品时按契约 §95.3 处置：
     *    **必须人工确认**（`confirm=true`，否则 `40012`），确认后那些散放物品一并搬走
     *    （玩家卡 → 仓库，不足 `40017` 整笔回滚；NPC 卡 → 移除）；
     * 2. 其它物品 → 必须有已装备背包（`40013`）、散放体积（含本件）≤ 容量（`40014`）；
     * 3. 第 2 步的两种拒绝情形下：**玩家卡自动改道回仓库**（行 `REMOVED` + 清槽，仓库不足 `40017`
     *    整笔回滚）；**NPC 卡保持报错**。
     */
    @Transactional
    public ItemDtos.CharacterItemView unequip(String characterId,
                                              String userId,
                                              String characterItemId,
                                              boolean confirm) {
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
            // 批次 123（2026-11-23 用户口径）：「角色处于战役中时……不允许卸下背包（可以按已有口径，
            // 用容量 ≥ 当前背包的背包来替换）」。所以战役中这条分支直接拒绝，换装走 equip 的换装分支。
            requireBackpackDetachableInCampaign(character, "卸下");
            // 卸下已装备的背包：卡上还有散放物品时，它们会失去容量真源 → 必须确认后搬走（§95.3）。
            clearLooseItemsBeforeDetachingBackpack(character, confirm, "卸下");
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
     * 移除的是**已装备的背包**、且卡上还有散放物品时，按契约 §95.3 处置：**必须人工确认**
     * （`confirm=true`，否则 `40012`），确认后那些散放物品一并搬走（玩家卡 → 仓库 / NPC 卡 → 移除）。
     */
    @Transactional
    public ItemDtos.CharacterItemView remove(String characterId,
                                             String userId,
                                             String characterItemId,
                                             boolean confirm) {
        CharacterEntity character = characterService.requireOwnedByAnyKind(characterId, userId);
        CharacterItemEntity row = requireRow(characterId, characterItemId);

        ItemEntity item = itemService.requireItem(row.getItemId());

        // 已经移除 → 幂等成功（不重复改时间戳，也不把 status 改成别的东西）
        if (HoldStatuses.REMOVED.equals(row.getStatus())) {
            return ItemDtos.CharacterItemView.of(row, item);
        }
        // 移除**已装备的**背包：卡上还有散放物品时按 §95.3 处置（确认 + 搬走）。
        // 移除散放的背包不受限：它本来就不提供容量（那些散放物品靠的是另一件背包）。
        // 批次 123：战役中连「移除」也一起禁止——移除同样让角色失去容量来源，用户口径是「不允许卸下背包」。
        if (ItemTypes.BACKPACK.equals(item.getItemType()) && row.getEquipSlot() != null) {
            requireBackpackDetachableInCampaign(character, "移除");
            clearLooseItemsBeforeDetachingBackpack(character, confirm, "移除");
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

    /**
     * 一行「持有」的容量口径原料（D161 续）：实际卡行是 JPA 实体、副本行是 jdbc 读数，形状不同，
     * 但「装备中的背包容量 / 散放物品体积」的业务口径只有一份——统一投影成这个 record 后调
     * {@link #equippedBackpackOf} / {@link #looseVolumeOf}，战役内列表不复制第二份口径。
     */
    private record HeldShape(String itemId, String equipSlot, int quantity) {
    }

    /** 把实际卡持有行投影成容量口径原料（只读）。 */
    private static List<HeldShape> heldShapes(List<CharacterItemEntity> heldRows) {
        List<HeldShape> shapes = new ArrayList<>(heldRows.size());
        for (CharacterItemEntity row : heldRows) {
            shapes.add(new HeldShape(row.getItemId(), row.getEquipSlot(), quantityOf(row)));
        }
        return shapes;
    }

    /** 已装备的背包（容量真源）；没有装备背包 → `null`。 */
    private ItemEntity equippedBackpack(List<CharacterItemEntity> heldRows,
                                        Map<String, ItemEntity> items) {
        return equippedBackpackOf(heldShapes(heldRows), items);
    }

    /** 已装备的背包（实际卡行与副本行共用这一份实现，D161 续）。 */
    private ItemEntity equippedBackpackOf(List<HeldShape> heldRows,
                                          Map<String, ItemEntity> items) {
        return heldRows.stream()
                .filter(row -> EquipSlots.BACKPACK.equals(row.equipSlot()))
                .map(row -> items.get(row.itemId()))
                .filter(item -> item != null)
                .findFirst()
                .orElse(null);
    }

    /** 散放物品体积之和 `Σ(volume × quantity)`；背包类散放物品也算（它们同样占地方）。 */
    private long looseVolume(List<CharacterItemEntity> heldRows, Map<String, ItemEntity> items) {
        return looseVolumeOf(heldShapes(heldRows), items);
    }

    /** 散放物品体积之和（实际卡行与副本行共用这一份实现，D161 续）。 */
    private long looseVolumeOf(List<HeldShape> heldRows, Map<String, ItemEntity> items) {
        long sum = 0;
        for (HeldShape row : heldRows) {
            if (row.equipSlot() != null) {
                continue;
            }
            ItemEntity item = items.get(row.itemId());
            if (item == null) {
                // 引用的物品定义不在了（数据被外力改坏）：体积无从判定 → 按 0 算，不让列表炸
                continue;
            }
            sum += (long) itemVolume(item) * row.quantity();
        }
        return sum;
    }

    /**
     * **战役中不许卸下 / 移除已装备的背包**（批次 123，2026-11-23 用户口径）。
     *
     * <p>用户原话：「角色处于战役中时，……不允许卸下背包（可以按已有口径，用容量大于等于当前背包的
     * 背包来替换）」。
     *
     * <p>为什么单给一个码（40963）而不复用 40960 / 40019：40960 说的是「战役外不许改」，这条是
     * **战役内**干脆不许；40019 说的是「换小了」。三种情形的下一步动作各不相同（去战役桌面 /
     * 脱战再卸 / 换大包），合成一个码前端就没法给出准确提示。
     *
     * <p>判据是「这张卡在**未结束战役**里 ACTIVE」（`CharacterCampaignLockService#isLocked`，
     * 全项目唯一实现）：不看操作者是谁——店家在战役里同样不能把 NPC 的背包摘掉，容量来源一断，
     * 战役内所有散放物品规则都会失去依据。
     */
    private void requireBackpackDetachableInCampaign(CharacterEntity character, String action) {
        if (!campaignLockService.isLocked(character.getCharacterId())) {
            return;
        }
        throw new BizException(ErrorCode.CAMPAIGN_BACKPACK_DETACH_FORBIDDEN,
                "角色在战役中不能" + action + "背包：只能用容量 ≥ 当前的背包替换（战役结束后再" + action + "）");
    }

    /**
     * 卸下 / 移除**已装备背包**时，卡上散放物品的处置（契约 §95.3 / 应用层校验第 90 条）。
     *
     * 口径（2026-11-17 用户拍板）：已装备背包且背包内有散放物品时，**支持卸下**，但
     * **必须人工确认**；确认后散放物品**全部搬走**——玩家卡**返回仓库**，NPC 卡**移除**（店家没有仓库）。
     *
     * 判序（顺序本身是判据）：
     * 1. 卡上没有散放物品 → 什么都不做（保持既有「卸下背包」语义，不要求确认）；
     * 2. 有散放物品但没带 `confirm=true` → `40012`，**一行都不动**；
     * 3. 玩家卡 → 逐行 `warehouseService.receive`（先扣源后改行；仓库不足 `40017` 时整笔回滚，
     *    背包槽位与散放行保持原样）；NPC 卡 → 逐行 `REMOVED` + 清槽（原「丢弃」语义）。
     *
     * 为什么「先搬散放、后清背包槽」：容量的真源是那件背包，只要它还在槽上，
     * 中间态的散放数据就是有意义的；反过来先清槽会让搬运失败时的卡上数据悬空。
     */
    private void clearLooseItemsBeforeDetachingBackpack(CharacterEntity character,
                                                        boolean confirm,
                                                        String action) {
        String characterId = character.getCharacterId();
        List<CharacterItemEntity> looseRows = heldRows(characterId).stream()
                .filter(row -> row.getEquipSlot() == null)
                .toList();
        if (looseRows.isEmpty()) {
            return;
        }
        if (!confirm) {
            throw new BizException(ErrorCode.CONFIRM_REQUIRED,
                    "背包里还有 " + looseRows.size() + " 件散放物品，" + action + "背包会把它们"
                            + (isPlayerCard(character) ? "全部退回仓库" : "全部移除")
                            + "，必须经人工确认（confirm=true）后才能" + action);
        }

        boolean playerCard = isPlayerCard(character);
        LocalDateTime now = LocalDateTime.now();
        for (CharacterItemEntity loose : looseRows) {
            if (playerCard) {
                // 回仓库：先入仓、后改卡行——receive 抛 40017 时这一行与整笔事务都没动
                warehouseService.receive(character.getUserId(), loose.getItemId(), quantityOf(loose));
            }
            loose.setStatus(HoldStatuses.REMOVED);
            loose.setEquipSlot(null);
            loose.setUpdatedAt(now);
            repository.save(loose);
        }
    }

    /**
     * 背包槽「已有物品」时的判定（契约 §95.2 / 应用层校验第 91 条；2026-11-17 用户拍板）。
     *
     * - 目标槽不是背包槽（或来者不是背包）→ 照旧 `40923`（一个槽最多一件，既有规则）；
     * - 两个都是背包 → **允许换装**，但要求「新背包 `capacity` ≥ 当前已装备背包 `capacity`」，
     *   否则 `40019`。等容积允许（用户原话「容积大于等于当前背包」）；
     * - 返回**被替换下来的旧背包行**（调用方负责清它的槽，让它回到散放）。
     *
     * 为什么判定放在 `equip` 里而不是新开端点：换装是「同一件事的另一个结果」——
     * 新背包占背包槽、旧背包回散放，只需要一次写事务；另开端点就等于第二套校验。
     */
    private CharacterItemEntity requireBackpackSwap(ItemEntity item,
                                                    String equipSlot,
                                                    CharacterItemEntity occupant) {
        // 占槽行的物品定义可能已被物理删掉（脏数据）：那时按「槽被占」处理，不回 40415
        // ——否则同一件事在删定义前后返回不同业务码，前端两个提示都没法写。
        ItemEntity occupantItem = itemService.itemsById(List.of(occupant.getItemId()))
                .get(occupant.getItemId());
        boolean bothBackpacks = EquipSlots.BACKPACK.equals(equipSlot)
                && ItemTypes.BACKPACK.equals(item.getItemType())
                && occupantItem != null
                && ItemTypes.BACKPACK.equals(occupantItem.getItemType());
        if (!bothBackpacks) {
            throw new BizException(ErrorCode.EQUIP_SLOT_OCCUPIED);
        }
        int newCapacity = item.getCapacity() == null ? 0 : item.getCapacity();
        int currentCapacity = occupantItem.getCapacity() == null ? 0 : occupantItem.getCapacity();
        if (newCapacity < currentCapacity) {
            throw new BizException(ErrorCode.BACKPACK_SWAP_SHRINK_FORBIDDEN,
                    "当前背包容量 " + currentCapacity + "，要换的背包只有 " + newCapacity
                            + "：换装只能换成容量大于等于当前的背包");
        }
        return occupant;
    }

    /**
     * 换装之后按**新背包容量**复核「旧背包变散放」的体积（契约 §95.2；超了 → `40014`）。
     *
     * 算的是「换完之后」的散放集合：现有的散放行（不含要装上去的那件）+ 旧背包 + 新行（若它原本散放且不是同一件）。
     * 新行一定是要装到背包槽上的，所以它**不进**散放集合；旧背包**要进**。
     */
    /**
     * 换装之后按**新背包容量**复核「旧背包变散放」的体积（契约 §95.2；超了 → `40014`）。
     *
     * 算的是「换完之后」的散放集合，所以要做两步调整：
     * - **减掉要装上去的那一行**：它现在还是散放（在等装槽），换完就上槽、不再占散放体积；
     * - **加上被换下来的旧背包**：它换完就变成散放，体积要占新背包的容量。
     *
     * 不做这两步就会出现「明明装得下却报 40014」或反过来放过超容量——两者都是错判。
     */
    private void assertLooseVolumeFitsAfterSwap(String characterId,
                                                ItemEntity newBackpack,
                                                CharacterItemEntity newRow,
                                                CharacterItemEntity replacedBackpack) {
        List<CharacterItemEntity> rows = heldRows(characterId);
        Map<String, ItemEntity> items = itemService.itemsById(
                rows.stream().map(CharacterItemEntity::getItemId).toList());
        long after = looseVolume(rows, items);
        // 新装在等的是散放行 → 减掉它自己
        if (newRow.getEquipSlot() == null) {
            after -= (long) itemVolume(newBackpack) * quantityOf(newRow);
        }
        // 旧背包换完变散放 → 加上它
        ItemEntity replacedItem = items.get(replacedBackpack.getItemId());
        after += (long) itemVolume(replacedItem) * quantityOf(replacedBackpack);
        int capacity = newBackpack.getCapacity() == null ? 0 : newBackpack.getCapacity();
        if (after > capacity) {
            throw new BizException(ErrorCode.BACKPACK_CAPACITY_EXCEEDED,
                    "换装后旧背包变成散放，散放体积 " + after + " 超过新背包容量 " + capacity);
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
