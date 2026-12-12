package com.flyfish.prd.item;

import com.flyfish.prd.battle.CombatStatuses;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.character.CharacterUseAccess;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.operationlog.OperationLogActions;
import com.flyfish.prd.operationlog.OperationLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 使用消耗品（D53，契约 §39.4；应用层校验第 57 条）。
 *
 * 三条入口共用 {@link #applyUse}：
 *
 * 1. **战斗外（角色卡范围）**（{@link #use}，`POST /api/characters/{characterId}/items/{characterItemId}/use`）：
 *    目标恒为**使用者本人**；治疗后生命值 > 0 时把该角色在**所有未结束战役**里的
 *    `UNFIGHTABLE` 行置 `FIGHTABLE`（§39.4 第 5 条），并写 `T_OPERATION_LOG`（第 6 条）。
 * 2. **战斗外（战役内指名目标）**（{@link #useInCampaign}，契约 §41 新增）：
 *    消耗从**施放者卡**扣、治疗**目标卡**；治疗后 > 0 恢复该**战役**的可战斗状态；
 *    写 `ITEM_USE` 日志（detail 额外带 campaignId / 双方 campaignCharacterId）。§41.4 第 6 条：
 *    物品使用**只治疗、不产生角色状态**。
 * 3. **战斗内**（`BattleService` 的行动分支 `ITEM_USE` 调 {@link #applyUse}）：
 *    目标可以是本战斗任一参战者（含不可战斗者）；「恢复可战斗」只动**本战斗所属战役**那一行，
 *    审计写 `T_CAMPAIGN_ACTION`（不另写操作日志）。
 *
 * （批次 79 / D99 契约 §76.4 第 2 条）「作用距离」落地后，战斗内与战役层都可能是**多目标**：
 * 结算拆成两步——{@link #prepareUse}（校验 + **消耗一次**）与 {@link #healTarget}（**逐目标**治疗，
 * 含 §32 R4 闸门 / 封顶）；多目标入口是 {@link #applyUseToMany}（战斗内：已消耗的 {@link PreparedUse}
 * + 目标列表）与 {@link #useInCampaignToMany}（战役层：{@link CampaignUsePlan} + 目标列表 + 逐目标审计）。
 * {@link #applyUse} / {@link #useInCampaign} 保持原签名与原行为（既有调用方 / 测试不变）。
 *
 * ## 校验顺序（§39.4 第 1–2 条，先判后写）
 *
 * 1. 持有行存在且属于该角色（否则 `40416`）；物品定义存在（`40415`）；
 * 2. 物品条件：定义启用、`item_type = CONSUMABLE`、`heal_amount ≥ 1`（否则 `40018`）；
 * 3. 持有行 `status = HELD`、`quantity ≥ 1`（否则 `40416`）；
 * 4. 消耗 1 件、治疗、落库（失败时事务回滚，前 3 步一行都没动）。
 *
 * 第 2 步排在「持有状态」之前是有意的：契约把「物品条件」写成第 1 条、把「持有」写成第 2 条，
 * 所以「已移除的行 + 不可用的物品」报 `40018`（物品不能使用），而不是 `40416`。
 *
 * ## 消耗口径（§39.4 第 3 条）
 *
 * - 可堆叠行：`quantity − 1`；减到 0 → `status = REMOVED` 并**清空 `equip_slot`**（校验 12）；
 * - 不可堆叠行：直接 `status = REMOVED`（`quantity` 列保留原值不动，与「移除」的既有写法一致）。
 *
 * 返回的 `quantityLeft` 是**使用后剩余数量**：不可堆叠行已 REMOVED → 0。
 *
 * ## 加血闸门：鬼魂态只认「复活效果」（契约 §75.4 第 4 条 / 业务规则 §32 R4）
 *
 * 目标**生效生命值 ≤ 0（空按 0，批次 95 / 契约 §88.2 第 4 条）**（鬼魂态）时，只有
 * `T_ITEM.revive_effect = 1` 的物品能给它**增加**生命值：
 *
 * - `revive_effect` 不是 1 → **不加血**：`healthAfter` 原样保留、回执 `healAmount = 0`，
 *   物品**照常消耗**，战斗状态仍 `UNFIGHTABLE`（三条入口共用本类，所以三条一起生效）；
 * - `revive_effect = 1` → 按原治疗逻辑处理（从 0 起算、封顶到上限）；生命 > 0 后由各入口的
 *   `restoreFightable*` 恢复可战斗（不在这里，本类只管治疗数值）。
 *
 * 目标生命值 > 0 时**完全不看**这一列（普通治疗照旧）。生命值空值**按 0 → 也在鬼魂态**
 * （批次 95 / 契约 §88.2 第 4 条：D100「NULL 不算鬼魂态」旧口径废止；
 * 当前值空按 0 的既有读法保留，见 {@link #healTarget}）。
 */
@Service
public class ItemUseService {

    /**
     * 字典 `ITEM_BUFF_TIMING` 的「使用」时点（契约 §78.6 / 业务规则 §35 R7）：
     * 物品有该时点的增减益行时，治疗量 0 也允许使用（纯增减益物品）。
     */
    private static final String ITEM_BUFF_TIMING_USE = "USE";

    private final CharacterItemRepository repository;
    private final ItemService itemService;
    private final CharacterUseAccess characterUseAccess;
    private final JdbcTemplate jdbc;
    private final OperationLogService operationLogService;
    /**
     * （D95 双轨）治疗目标的「生效卡面」读写：NPC 落副本、玩家卡落实际卡。
     * 战斗外单卡使用（没有战役上下文）传 `null`，走原 `T_CHARACTER` 路径。
     */
    private final com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager;
    /** （D162，契约 §132）：固定物建筑不可被复活。只调用，不改 fixedbuilding 包。 */
    private final com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport;

    public ItemUseService(CharacterItemRepository repository,
                          ItemService itemService,
                          CharacterUseAccess characterUseAccess,
                          JdbcTemplate jdbc,
                          OperationLogService operationLogService,
                          com.flyfish.prd.campaignsnapshot.CampaignSnapshotManager campaignSnapshotManager,
                          com.flyfish.prd.fixedbuilding.FixedBuildingSupport fixedBuildingSupport) {
        this.repository = repository;
        this.itemService = itemService;
        this.characterUseAccess = characterUseAccess;
        this.jdbc = jdbc;
        this.operationLogService = operationLogService;
        this.campaignSnapshotManager = campaignSnapshotManager;
        this.fixedBuildingSupport = fixedBuildingSupport;
    }

    /** 一次使用的结算结果（两个入口共用的中间值）。 */
    public record AppliedUse(
            String itemId,
            String itemName,
            Integer healAmount,
            Integer healthBefore,
            Integer healthAfter,
            Integer quantityLeft,
            String characterItemStatus) {
    }

    /**
     * **「校验 + 消耗一次」的结果**（批次 79 / D99 契约 §76.4 第 2 条）：一次行动只消耗 1 件，
     * 多目标治疗共用这一份前置结果（见 {@link #healTarget}）。
     *
     * `reviveItem` = 是否带「复活效果」（决定鬼魂态目标能不能被这件物品加血，业务规则 §32 R4）。
     */
    public record PreparedUse(
            String itemId,
            String itemName,
            Integer healAmount,
            Integer quantityLeft,
            String characterItemStatus,
            boolean reviveItem) {
    }

    /** 一次多目标结算里的一个治疗对象（角色卡 + 战役角色卡；战斗外单卡使用传 `null` 战役角色卡）。 */
    public record UseTarget(String targetCharacterId, String targetCampaignCharacterId) {
    }

    /**
     * **战役内多目标使用的前置结果**（权限 / 物品校验 / 消耗只做一次）：
     * 权限锚点 = 作用集合排序第一条（目标卡的卡主不设限，业务规则 §17 第 3 条）。
     */
    public record CampaignUsePlan(
            String campaignId,
            String casterCampaignCharacterId,
            String casterCharacterId,
            String anchorTargetCharacterId,
            PreparedUse prepared) {
    }

    /** （D161）物品副本行：来源持有行 id 对外、物品定义与数量状态对内。 */
    private record SnapshotItemRow(String itemId, Integer quantity, String status) {
    }

    /**
     * **战斗外**使用消耗品（卡主，或该角色未结束战役的店家；目标 = 该角色本人）。
     *
     * 权限判定见 {@link CharacterUseAccess}（`40406` / `40302`）；结算见 {@link #applyUse}；
     * 之后按 §39.4 第 5 条恢复全部未结束战役的可战斗状态，并按第 6 条写操作日志。
     */
    @Transactional
    public ItemDtos.ItemUseView use(String characterId, String characterItemId, String userId) {
        characterUseAccess.requireUsable(characterId, userId, "使用物品");   // 40406 / 40302
        AppliedUse applied = applyUse(characterId, characterItemId, characterId);

        restoreFightableInOpenCampaigns(characterId);
        String combatStatus = isFightable(applied.healthAfter())
                ? CombatStatuses.FIGHTABLE : CombatStatuses.UNFIGHTABLE;
        recordUseLog(userId, characterId, applied);

        return new ItemDtos.ItemUseView(
                characterItemId, characterId, applied.itemId(), applied.itemName(),
                applied.healAmount(), applied.healthBefore(), applied.healthAfter(),
                combatStatus, applied.quantityLeft(), applied.characterItemStatus());
    }

    /**
     * **战役内**给本战役任意在用角色卡使用消耗品（§41.3 第 4 行）。
     *
     * - 归属 / 权限判定见 {@link CharacterUseAccess#requireCampaignUse}
     *   （`40000` / `40411` / `40414` / `40302`）；
     * - 消耗**施放者**持有的物品 1 件（`applyUse` 判 `40416` / `40415` / `40018`）、对**目标**治疗
     *   （封顶规则同 §39.4）；
     * - 治疗后生命值 > 0 → 把**本战役**的目标角色行置 `FIGHTABLE`（§41.3 原文：「健康 > 0 恢复该战役可战斗」）；
     * - 写 `ITEM_USE` 操作日志（target = 目标角色，detail 额外带 campaignId / 双方 campaignCharacterId）。
     *
     * 返回 `ItemUseView`：`characterId` = **目标**（生命 / 战斗状态都是目标的）；
     * `characterItemId` / `itemId` / `quantityLeft` 来自**施放者**的物品行（§41.3 视图口径）。
     */
    @Transactional
    public ItemDtos.ItemUseView useInCampaign(String campaignId,
                                              String casterCampaignCharacterId,
                                              String characterItemId,
                                              String targetCampaignCharacterId,
                                              String userId) {
        // 契约 §41.3：权限 / 归属 / 目标校验，再「一次校验 + 消耗」。
        CampaignUsePlan plan = prepareCampaignUse(campaignId, casterCampaignCharacterId,
                characterItemId, targetCampaignCharacterId, userId);
        String targetCharacterId = plan.anchorTargetCharacterId();
        List<AppliedUse> outcomes = useInCampaignToMany(plan,
                List.of(new UseTarget(targetCharacterId, targetCampaignCharacterId)), userId);
        AppliedUse applied = outcomes.get(0);
        String combatStatus = isFightable(applied.healthAfter())
                ? CombatStatuses.FIGHTABLE : CombatStatuses.UNFIGHTABLE;
        return new ItemDtos.ItemUseView(
                characterItemId, targetCharacterId, applied.itemId(), applied.itemName(),
                applied.healAmount(), applied.healthBefore(), applied.healthAfter(),
                combatStatus, applied.quantityLeft(), applied.characterItemStatus());
    }

    /**
     * **战役内使用的「权限 + 校验 + 消耗一次」前置**（批次 79 / D99，契约 §76.4 第 2 条）。
     *
     * - 归属 / 权限判定见 {@link CharacterUseAccess#requireCampaignUse}
     *   （`40000` / `40411` / `40414` / `40302`）；锚点取**作用集合排序第一条**的目标
     *   （目标卡的卡主不设限，所以锚点不影响判定结果）；
     * - 消耗行必须属于施放者（`40000`），物品校验 / 消耗一次见 {@link #prepareUse}；
     * - 逐目标治疗由 {@link #useInCampaignToMany} 做。
     */
    @Transactional
    public CampaignUsePlan prepareCampaignUse(String campaignId,
                                              String casterCampaignCharacterId,
                                              String characterItemId,
                                              String anchorTargetCampaignCharacterId,
                                              String userId) {
        CharacterUseAccess.CampaignUseContext context = characterUseAccess.requireCampaignUse(
                campaignId, casterCampaignCharacterId, anchorTargetCampaignCharacterId, userId, "使用物品");
        // （D161，批次 137）：战役内 NPC 的消耗读 / 写**物品副本**（实际卡不动、镜像卡不可调整）；
        // 玩家卡 / 未镜像角色仍走实际卡（与 D95 双轨一致）。
        if (campaignSnapshotManager.hasSnapshot(casterCampaignCharacterId)) {
            requireCasterItemSnapshotRow(casterCampaignCharacterId, characterItemId);   // 不属于施放者 → 40000
            PreparedUse prepared = prepareUseFromSnapshot(casterCampaignCharacterId, characterItemId);
            return new CampaignUsePlan(campaignId, casterCampaignCharacterId,
                    context.casterCharacterId(), context.targetCharacterId(), prepared);
        }
        requireCasterItemRow(context.casterCharacterId(), characterItemId);   // 不属于施放者 → 40000
        PreparedUse prepared = prepareUse(context.casterCharacterId(), characterItemId);
        return new CampaignUsePlan(campaignId, casterCampaignCharacterId,
                context.casterCharacterId(), context.targetCharacterId(), prepared);
    }

    /**
     * **战役内多目标使用入口**（契约 §76.4 第 2 条）：对作用集合内每个目标逐一按既有规则治疗
     * （含 §32 R4 复活闸门 / 封顶），治疗后生命值 > 0 → 把**本战役**的目标角色行置 `FIGHTABLE`，
     * 并逐目标写 `ITEM_USE` 操作日志；治疗量为 0 的目标**也照常记录**。
     */
    @Transactional
    public List<AppliedUse> useInCampaignToMany(CampaignUsePlan plan, List<UseTarget> targets,
                                                String userId) {
        List<AppliedUse> outcomes = new ArrayList<>(targets.size());
        LocalDateTime now = LocalDateTime.now();
        for (UseTarget target : targets) {
            AppliedUse applied = healTarget(plan.prepared(), target.targetCharacterId(),
                    target.targetCampaignCharacterId());
            if (isFightable(applied.healthAfter())) {
                restoreFightableInCampaign(target.targetCampaignCharacterId(), now);
            }
            recordUseLog(userId, target.targetCharacterId(), applied, new CampaignUseRef(
                    plan.campaignId(), plan.casterCampaignCharacterId(),
                    target.targetCampaignCharacterId()));
            outcomes.add(applied);
        }
        return outcomes;
    }

    /**
     * §41.4 第 8 条：战役内端点路径里的 `characterItemId` **必须属于施放者**，否则 `40000`
     * （与 character-scoped 的 `40416` 不同——新端点按「技能未装配」同类的参数错误处理）。
     */
    private void requireCasterItemRow(String casterCharacterId, String characterItemId) {
        if (characterItemId == null || characterItemId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterItemId 必填");   // 40000
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_character_item"
                        + " where character_item_id = ? and character_id = ?",
                Integer.class, characterItemId, casterCharacterId);
        if (count == null || count == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "施放者没有这条物品记录（不是他持有的物品）");                        // 40000
        }
    }

    /** （D161）战役内物品副本版：校验来源持有行属于施放者（40000）。 */
    private void requireCasterItemSnapshotRow(String campaignCharacterId, String characterItemId) {
        if (characterItemId == null || characterItemId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterItemId 必填");   // 40000
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character_item_snapshot"
                        + " where campaign_character_id = ? and source_character_item_id = ?",
                Integer.class, campaignCharacterId, characterItemId);
        if (count == null || count == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "施放者没有这条物品记录（不是他持有的物品）");                        // 40000
        }
    }

    /**
     * （D161）**战役内 NPC 的「校验 + 消耗一次」**：与 {@link #prepareUse} 逐条同判据，
     * 只把读写目标换成物品副本（扣副本数量 / 置 REMOVED，实际卡不动）。
     */
    private PreparedUse prepareUseFromSnapshot(String campaignCharacterId, String characterItemId) {
        if (characterItemId == null || characterItemId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterItemId 必填");   // 40000
        }
        List<SnapshotItemRow> rows = jdbc.query(
                "select item_id, quantity, status from public.t_campaign_character_item_snapshot"
                        + " where campaign_character_id = ? and source_character_item_id = ?",
                (rs, rowNum) -> new SnapshotItemRow(rs.getString("item_id"),
                        rs.getObject("quantity", Integer.class), rs.getString("status")),
                campaignCharacterId, characterItemId);
        if (rows.isEmpty()) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND);            // 40416
        }
        SnapshotItemRow row = rows.get(0);
        ItemEntity item = itemService.requireItem(row.itemId());                   // 40415
        if (!ItemStatuses.ENABLED.equals(item.getStatus())
                || !ItemTypes.CONSUMABLE.equals(item.getItemType())
                || ((item.getHealAmount() == null || item.getHealAmount() < 1)
                        && !hasUseBuffRows(item.getItemId()))) {
            throw new BizException(ErrorCode.ITEM_NOT_USABLE);                     // 40018
        }
        int quantity = row.quantity() == null ? 1 : row.quantity();
        if (!HoldStatuses.HELD.equals(row.status()) || quantity < 1) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                    "这条物品记录不存在（已移除或数量不足）");                 // 40416
        }
        LocalDateTime now = LocalDateTime.now();
        boolean stackable = item.getStackable() != null && item.getStackable() == 1;
        int remaining = stackable ? Math.max(0, quantity - 1) : 0;
        String statusAfter = HoldStatuses.HELD;
        if (remaining == 0) {
            statusAfter = HoldStatuses.REMOVED;
            jdbc.update("update public.t_campaign_character_item_snapshot"
                            + " set quantity = 0, status = ?, equip_slot = null, updated_at = ?"
                            + " where campaign_character_id = ? and source_character_item_id = ?",
                    statusAfter, now, campaignCharacterId, characterItemId);
        } else {
            jdbc.update("update public.t_campaign_character_item_snapshot"
                            + " set quantity = ?, updated_at = ?"
                            + " where campaign_character_id = ? and source_character_item_id = ?",
                    remaining, now, campaignCharacterId, characterItemId);
        }
        boolean reviveItem = item.getReviveEffect() != null && item.getReviveEffect() == 1;
        return new PreparedUse(item.getItemId(), item.getItemName(), item.getHealAmount(),
                remaining, statusAfter, reviveItem);
    }

    /**
     * 使用 1 件物品的**核心结算**（校验 + 消耗 + 治疗，写 `T_CHARACTER`）：
     * 战斗外与战斗内共用这一份，差别只在「谁有权调用」与「之后怎么派生 / 审计」。
     *
     * @param holderCharacterId   物品持有者（战斗内 = 行动者的角色卡）
     * @param characterItemId     持有行 id（不属于持有者 → `40416`）
     * @param healTargetCharacterId 治疗对象（战斗外 = 持有者本人；战斗内 = 目标参战者的角色卡）
     */
    @Transactional
    public AppliedUse applyUse(String holderCharacterId, String characterItemId,
                               String healTargetCharacterId) {
        return applyUse(holderCharacterId, characterItemId, healTargetCharacterId, null);
    }

    /**
     * 同上，外加**战役上下文**（D95 双轨）：给了 {@code targetCampaignCharacterId} 时，
     * 治疗目标的「读生命 / 上限、写生命」走 {@code CampaignSnapshotManager}——
     * NPC 落副本行、玩家卡落实际卡；不给（战斗外单卡使用）走原 `T_CHARACTER` 路径。
     *
     * （批次 79 / D99 契约 §76.4 第 2 条）内部拆成「校验 + 消耗一次」+「逐目标治疗」两步，
     * 本方法保持原签名与原行为（既有调用方 / 测试不变）。
     */
    @Transactional
    public AppliedUse applyUse(String holderCharacterId, String characterItemId,
                               String healTargetCharacterId, String targetCampaignCharacterId) {
        return healTarget(prepareUse(holderCharacterId, characterItemId),
                healTargetCharacterId, targetCampaignCharacterId);
    }

    /**
     * **校验 + 消耗一次**（§39.4 第 1~3 条）：持有行属于持有者（`40416`）、物品定义可用
     * （`40415` / `40018`）、持有状态与数量（`40416`）、消耗 1 件并按规则置 `REMOVED`。
     *
     * 一次行动只调一次（契约 §76.4 第 2 条：一次行动 = 一件物品）；治疗由 {@link #healTarget} 逐目标做。
     */
    @Transactional
    public PreparedUse prepareUse(String holderCharacterId, String characterItemId) {
        if (holderCharacterId == null || holderCharacterId.isBlank()) {
            throw new BizException(ErrorCode.NOT_FOUND, "使用者的角色卡不存在");
        }
        if (characterItemId == null || characterItemId.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "characterItemId 必填");   // 40000
        }

        // 1. 持有行属于这个角色（40416）；再取物品定义（40415）
        CharacterItemEntity row = repository.findById(characterItemId)
                .orElseThrow(() -> new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND));
        if (!holderCharacterId.equals(row.getCharacterId())) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND);   // 40416
        }
        ItemEntity item = itemService.requireItem(row.getItemId());        // 40415

        // 2. 物品条件（§39.4 第 1 条）：启用 + 消耗品；
        //    **（契约 §78.6 / 业务规则 §35 R7）**「治疗量 ≥ 1」放宽为「治疗量 ≥ 1 **或** 有
        //    `timing_type = USE` 的增减益行」——纯增减益物品的治疗量可以是 0；消耗品类型要求不变。
        if (!ItemStatuses.ENABLED.equals(item.getStatus())
                || !ItemTypes.CONSUMABLE.equals(item.getItemType())
                || ((item.getHealAmount() == null || item.getHealAmount() < 1)
                        && !hasUseBuffRows(item.getItemId()))) {
            throw new BizException(ErrorCode.ITEM_NOT_USABLE);            // 40018
        }

        // 3. 持有状态：HELD 且 quantity ≥ 1（§39.4 第 2 条）
        if (!HoldStatuses.HELD.equals(row.getStatus()) || quantityOf(row) < 1) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                    "这条物品记录不存在（已移除或数量不足）");                 // 40416
        }

        // 4. 消耗 1 件（§39.4 第 3 条）：减到 0 / 不可堆叠 → REMOVED 且清空 equip_slot（校验 12）
        LocalDateTime now = LocalDateTime.now();
        boolean stackable = item.getStackable() != null && item.getStackable() == 1;
        int remaining = stackable ? Math.max(0, quantityOf(row) - 1) : 0;
        if (stackable) {
            row.setQuantity(remaining);
        }
        if (remaining == 0) {
            row.setStatus(HoldStatuses.REMOVED);
            row.setEquipSlot(null);
        }
        row.setUpdatedAt(now);
        repository.save(row);

        boolean reviveItem = item.getReviveEffect() != null && item.getReviveEffect() == 1;
        return new PreparedUse(item.getItemId(), item.getItemName(), item.getHealAmount(),
                remaining, row.getStatus(), reviveItem);
    }

    /**
     * **本物品有没有「使用」时点的增减益行**（`T_ITEM_BUFF.timing_type = USE`；
     * 契约 §78.6 / 业务规则 §35 R7）。
     *
     * 有 → 「治疗量 ≥ 1」这条闸门放行（纯增减益物品治疗量为 0 也能用；消耗品类型要求不变）。
     * 没有 → 旧判据逐字不变（`40018`）。
     *
     * 只认 `USE` 时点：`HOLD` 行是「回合开始挂载」的来源，不能让一件只能持有生效的物品
     * 因为挂着 `HOLD` 行就能被使用。
     */
    private boolean hasUseBuffRows(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_item_buff where item_id = ? and timing_type = ?",
                Integer.class, itemId, ITEM_BUFF_TIMING_USE);
        return count != null && count > 0;
    }

    /**
     * **逐目标治疗**（§39.4 第 4 条；契约 §76.4 第 2 条）：读目标生命与上限 → 鬼魂态 / 复活效果闸门
     * （§32 R4）→ 从 0 起算 + 封顶 → 写回生命值。**不做消耗**（消耗在 {@link #prepareUse} 已做一次）。
     */
    @Transactional
    public AppliedUse healTarget(PreparedUse prepared, String healTargetCharacterId,
                                 String targetCampaignCharacterId) {
        // 治疗目标的生命值与上限（角色卡缺失属于数据被改坏 → 40400）
        // （D95 双轨）有战役上下文时读「生效卡面」：NPC → 副本、玩家 → 实际卡。
        CharacterHealth target;
        if (targetCampaignCharacterId != null && !targetCampaignCharacterId.isBlank()) {
            Integer health = campaignSnapshotManager.healthOf(targetCampaignCharacterId);
            target = new CharacterHealth(health, campaignSnapshotManager.maxHealthOf(targetCampaignCharacterId));
        } else {
            target = healthOf(healTargetCharacterId);
        }
        if (target == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "使用目标的角色卡不存在");
        }
        Integer targetHealth = target.healthPoint();
        // 当前生命空按 0 读（批次 95 / 契约 §88.2：数值空值一律按 0），用于「从 0 起算」与回执
        int healthBefore = targetHealth == null ? 0 : targetHealth;

        // **加血闸门**（契约 §75.4 第 4 条 / 业务规则 §32 R4；批次 95 / 契约 §88.2 第 4 条改口径）：
        //     目标处于**鬼魂态**（生效生命值 ≤ 0，空按 0）时，只有 `revive_effect = 1` 的物品能给它加血。
        //     「NULL 不算鬼魂态」（D100）旧口径已废止：空生命与 0 生命是同一件事，都进鬼魂态。
        boolean ghost = healthBefore <= 0;
        // （D162，契约 §132）：固定物建筑**不可被复活**——生命值 ≤ 0 时任何复活物品都不能给它加血。
        if (ghost && targetCampaignCharacterId != null && !targetCampaignCharacterId.isBlank()
                && fixedBuildingSupport.isFixedBuildingCampaignCharacter(targetCampaignCharacterId)
                && prepared.reviveItem()) {
            throw new BizException(ErrorCode.FIXED_BUILDING_NOT_INTERACTABLE);   // 40967
        }
        // （契约 §78.6）纯增减益物品的 `heal_amount` 可以是 0 / 空：空按 0 读，不让结算 NPE。
        int baseHealAmount = prepared.healAmount() == null ? 0 : prepared.healAmount();
        int healAmount;
        int healthAfter;
        if (ghost && !prepared.reviveItem()) {
            // 不复活：不加血（回执 healAmount = 0）；历史脏数据里的负生命也折到 0
            // （批次 121：生命值不可为负——写入口统一夹到 ≥ 0，回执与落库同值）。
            // 物品**照常消耗**（消耗已在 prepareUse 做完），战斗状态仍 UNFIGHTABLE（由 healthAfter ≤ 0 派生）。
            healAmount = 0;
            healthAfter = Math.max(0, healthBefore);
        } else {
            healAmount = baseHealAmount;
            int healed = Math.max(0, healthBefore) + baseHealAmount;
            // 上限空按 0（批次 95 / 契约 §88.2 第 3 条：资源上限空值同样按 0 参与封顶；
            // 批次 128 / D118 收口：旧的「NULL = 无上限」读法已废止）。
            int maxHealth = target.maxHealthPoint() == null ? 0 : target.maxHealthPoint();
            healthAfter = Math.min(maxHealth, healed);
        }

        // 写回生命值（§39.4 第 4 条）——（D95 双轨）有战役上下文 → 经唯一分流点写；
        // 战斗外单卡使用 → 原 T_CHARACTER 路径
        LocalDateTime now = LocalDateTime.now();
        if (targetCampaignCharacterId != null && !targetCampaignCharacterId.isBlank()) {
            campaignSnapshotManager.writeHealth(targetCampaignCharacterId, healthAfter, now);
        } else {
            jdbc.update("update public.t_character set health_point = ?, updated_at = ? where character_id = ?",
                    healthAfter, now, healTargetCharacterId);
        }

        return new AppliedUse(prepared.itemId(), prepared.itemName(), healAmount,
                healthBefore, healthAfter, prepared.quantityLeft(), prepared.characterItemStatus());
    }

    /**
     * **战斗内多目标入口**（契约 §76.4 第 2 条）：一次校验 / 消耗后，对作用集合内每个目标逐一治疗。
     * 返回与 `targets` **同序**的结算结果（战斗层据此逐目标写行动记录）。
     */
    @Transactional
    public List<AppliedUse> applyUseToMany(PreparedUse prepared, List<UseTarget> targets) {
        List<AppliedUse> outcomes = new ArrayList<>(targets.size());
        for (UseTarget target : targets) {
            outcomes.add(healTarget(prepared, target.targetCharacterId(), target.targetCampaignCharacterId()));
        }
        return outcomes;
    }

    /**
     * §39.4 第 5 条（战斗外那一半）：把该角色在**所有未结束战役**里的 `UNFIGHTABLE` 行置 `FIGHTABLE`。
     *
     * 「进行中战役」= `CAMPAIGN_STATUS ∈ {PREPARING, ONGOING}`（与 {@link CharacterUseAccess} 同一口径，
     * Lead 2026-10-21 裁定）；**终态战役（已完成 / 已取消）的行不动**。没有战役行就一条也不改。
     */
    private void restoreFightableInOpenCampaigns(String characterId) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                        + " where character_id = ? and combat_status = ?"
                        + " and campaign_id in (select campaign_id from public.t_campaign"
                        + "   where status in (?, ?, ?))",
                CombatStatuses.FIGHTABLE, now, characterId, CombatStatuses.UNFIGHTABLE,
                CampaignStatuses.OPEN.get(0), CampaignStatuses.OPEN.get(1), CampaignStatuses.OPEN.get(2));
    }

    /** §39.4 第 6 条（战斗外）：`ITEM_USE` / `target_type = CHARACTER`，detail 字段顺序固定。 */
    private void recordUseLog(String operatorId, String characterId, AppliedUse applied) {
        recordUseLog(operatorId, characterId, applied, null);
    }

    /**
     * 使用审计（§39.4 第 6 条 + §41.4 第 8 条）：角色卡范围的使用沿用（契约 §39）的 detail 五字段；
     * 战役内使用额外带 `campaignId` / 双方 `campaignCharacterId`（`target` 都是**治疗目标**）。
     */
    private void recordUseLog(String operatorId, String characterId, AppliedUse applied,
                              CampaignUseRef campaignRef) {
        Map<String, Object> detail = new LinkedHashMap<>();
        if (campaignRef != null) {
            detail.put("campaignId", campaignRef.campaignId());
            detail.put("casterCampaignCharacterId", campaignRef.casterCampaignCharacterId());
            detail.put("targetCampaignCharacterId", campaignRef.targetCampaignCharacterId());
        }
        detail.put("itemId", applied.itemId());
        detail.put("healAmount", applied.healAmount());
        detail.put("healthBefore", applied.healthBefore());
        detail.put("healthAfter", applied.healthAfter());
        detail.put("quantityLeft", applied.quantityLeft());
        operationLogService.record(operatorId, OperationLogActions.ITEM_USE,
                OperationLogActions.TARGET_CHARACTER, characterId, detail);
    }

    /**
     * §41.3：战役内使用物品时，治疗后生命值 > 0 → 把**本战役**的目标角色行置 `FIGHTABLE`
     * （与 §39.4 第 5 条的战斗内口径一致：只动这一场战役的那一行）。
     */
    private void restoreFightableInCampaign(String targetCampaignCharacterId, LocalDateTime now) {
        jdbc.update("update public.t_campaign_character set combat_status = ?, updated_at = ?"
                        + " where campaign_character_id = ?",
                CombatStatuses.FIGHTABLE, now, targetCampaignCharacterId);
    }

    /** 战役内使用日志要带的三个上下文 id（角色卡范围的使用传 {@code null}）。 */
    private record CampaignUseRef(String campaignId, String casterCampaignCharacterId,
                                  String targetCampaignCharacterId) {
    }

    /** 治疗后 > 0 即「可战斗」（§39.4 第 5 条的派生口径）。 */
    private static boolean isFightable(Integer healthAfter) {
        return healthAfter != null && healthAfter > 0;
    }

    private CharacterHealth healthOf(String characterId) {
        if (characterId == null || characterId.isBlank()) {
            return null;
        }
        return jdbc.query(
                "select health_point, max_health_point from public.t_character where character_id = ?",
                rs -> rs.next() ? new CharacterHealth(
                        rs.getObject("health_point", Integer.class),
                        rs.getObject("max_health_point", Integer.class)) : null,
                characterId);
    }

    private static int quantityOf(CharacterItemEntity row) {
        return row.getQuantity() == null ? 0 : row.getQuantity();
    }

    /** 治疗目标的两列读数（可空：NULL = 没初始化）。 */
    private record CharacterHealth(Integer healthPoint, Integer maxHealthPoint) {
    }
}
