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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 使用消耗品（批次 32 / D53，契约 §39.4；应用层校验第 57 条）。
 *
 * 两条入口共用 {@link #applyUse}：
 *
 * 1. **战斗外**（本类的 {@link #use}，`POST /api/characters/{characterId}/items/{characterItemId}/use`）：
 *    目标恒为**使用者本人**；治疗后生命值 > 0 时把该角色在**所有未结束战役**里的
 *    `UNFIGHTABLE` 行置 `FIGHTABLE`（§39.4 第 5 条），并写 `T_OPERATION_LOG`（第 6 条）。
 * 2. **战斗内**（`BattleService` 的行动分支 `ITEM_USE` 调 {@link #applyUse}）：
 *    目标可以是本战斗任一参战者（含不可战斗者）；「恢复可战斗」只动**本战斗所属战役**那一行，
 *    审计写 `T_BATTLE_ACTION`（不另写操作日志）。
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
 */
@Service
public class ItemUseService {

    private final CharacterItemRepository repository;
    private final ItemService itemService;
    private final CharacterUseAccess characterUseAccess;
    private final JdbcTemplate jdbc;
    private final OperationLogService operationLogService;

    public ItemUseService(CharacterItemRepository repository,
                          ItemService itemService,
                          CharacterUseAccess characterUseAccess,
                          JdbcTemplate jdbc,
                          OperationLogService operationLogService) {
        this.repository = repository;
        this.itemService = itemService;
        this.characterUseAccess = characterUseAccess;
        this.jdbc = jdbc;
        this.operationLogService = operationLogService;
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

        // 2. 物品条件（§39.4 第 1 条）：启用 + 消耗品 + heal_amount ≥ 1，否则 40018
        if (!ItemStatuses.ENABLED.equals(item.getStatus())
                || !ItemTypes.CONSUMABLE.equals(item.getItemType())
                || item.getHealAmount() == null || item.getHealAmount() < 1) {
            throw new BizException(ErrorCode.ITEM_NOT_USABLE);            // 40018
        }

        // 3. 持有状态：HELD 且 quantity ≥ 1（§39.4 第 2 条）
        if (!HoldStatuses.HELD.equals(row.getStatus()) || quantityOf(row) < 1) {
            throw new BizException(ErrorCode.CHARACTER_ITEM_NOT_FOUND,
                    "这条物品记录不存在（已移除或数量不足）");                 // 40416
        }

        // 4. 治疗目标的生命值与上限（角色卡缺失属于数据被改坏 → 40400）
        CharacterHealth target = healthOf(healTargetCharacterId);
        if (target == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "使用目标的角色卡不存在");
        }
        int healthBefore = target.healthPoint() == null ? 0 : target.healthPoint();
        int healed = Math.max(0, healthBefore) + item.getHealAmount();
        // 上限 = T_CHARACTER.max_health_point；历史行上限为 NULL 时按「无上限」处理（不封顶也不出错）
        int healthAfter = target.maxHealthPoint() == null
                ? healed : Math.min(target.maxHealthPoint(), healed);

        // 5. 消耗 1 件（§39.4 第 3 条）：减到 0 / 不可堆叠 → REMOVED 且清空 equip_slot（校验 12）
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

        // 6. 写回生命值（§39.4 第 4 条）
        jdbc.update("update public.t_character set health_point = ?, updated_at = ? where character_id = ?",
                healthAfter, now, healTargetCharacterId);

        return new AppliedUse(item.getItemId(), item.getItemName(), item.getHealAmount(),
                healthBefore, healthAfter, remaining, row.getStatus());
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
                        + "   where status in (?, ?))",
                CombatStatuses.FIGHTABLE, now, characterId, CombatStatuses.UNFIGHTABLE,
                CampaignStatuses.OPEN.get(0), CampaignStatuses.OPEN.get(1));
    }

    /** §39.4 第 6 条（战斗外）：`ITEM_USE` / `target_type = CHARACTER`，detail 字段顺序固定。 */
    private void recordUseLog(String operatorId, String characterId, AppliedUse applied) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("itemId", applied.itemId());
        detail.put("healAmount", applied.healAmount());
        detail.put("healthBefore", applied.healthBefore());
        detail.put("healthAfter", applied.healthAfter());
        detail.put("quantityLeft", applied.quantityLeft());
        operationLogService.record(operatorId, OperationLogActions.ITEM_USE,
                OperationLogActions.TARGET_CHARACTER, characterId, detail);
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
