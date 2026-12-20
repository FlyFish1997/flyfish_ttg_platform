package com.flyfish.prd.ai.decision;

import com.flyfish.prd.battle.BattleActionTypes;
import com.flyfish.prd.building.BuildingZoneLookup;
import com.flyfish.prd.campaign.VisionService;
import com.flyfish.prd.campaignsnapshot.CampaignMirrorReader;
import com.flyfish.prd.campaignsnapshot.CampaignSnapshotReader;
import com.flyfish.prd.campaignskillcooldown.CampaignSkillCooldownService;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.characterability.SkillCastService;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.item.EquipSlots;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.movement.MovementDtos;
import com.flyfish.prd.movement.MovementManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 决策协议 v2.0 的工具目录生成（PRD-06 基础工具 + PRD-07 物品与技能工具）。
 *
 * <p>每次调用按当前状态重新生成 OpenAI {@code tools} 数组；只包含此刻真实可执行的动作。
 * 规则复用行动引擎的公开实现或同一数据口径：
 * <ul>
 *   <li>移动路径 / 体力：{@link MovementManager#resolveMove} + {@link VisionService#exploredCells}（与 BattleService 同判据）</li>
 *   <li>视野与可见目标：{@link VisionService#actorBoardVision}（阵营并集 + 排除目标自己）</li>
 *   <li>建筑交互 / 距离：{@link BuildingZoneLookup} + 切比雪夫距离，与 BattleService 同规则</li>
 *   <li>技能冷却：{@link CampaignSkillCooldownService#requireReady}</li>
 *   <li>技能可放性：{@link SkillCastService#requireStateEffects}</li>
 *   <li>已用次数 / 0 血仅结束回合：当前回合行动记录 + 生效生命值</li>
 * </ul>
 */
@Component
public class AiDecisionToolCatalogBuilder {

    private static final String POSITION_ON_MAP = "ON_MAP";
    private static final String ACTIVE = "ACTIVE";
    private static final String ENABLED = "ENABLED";
    private static final String ITEM_BUFF_TIMING_USE = "USE";

    private final JdbcTemplate jdbc;
    private final CampaignSnapshotReader snapshotReader;
    private final CampaignMirrorReader mirror;
    private final MovementManager movementManager;
    private final VisionService visionService;
    private final BuildingZoneLookup buildingZoneLookup;
    private final AiDecisionVisionReader visionReader;
    private final AiDecisionStateReader stateReader;
    private final CampaignSkillCooldownService cooldownService;
    private final SkillCastService skillCastService;

    public AiDecisionToolCatalogBuilder(JdbcTemplate jdbc,
                                        CampaignSnapshotReader snapshotReader,
                                        CampaignMirrorReader mirror,
                                        MovementManager movementManager,
                                        VisionService visionService,
                                        BuildingZoneLookup buildingZoneLookup,
                                        AiDecisionVisionReader visionReader,
                                        AiDecisionStateReader stateReader,
                                        CampaignSkillCooldownService cooldownService,
                                        SkillCastService skillCastService) {
        this.jdbc = jdbc;
        this.snapshotReader = snapshotReader;
        this.mirror = mirror;
        this.movementManager = movementManager;
        this.visionService = visionService;
        this.buildingZoneLookup = buildingZoneLookup;
        this.visionReader = visionReader;
        this.stateReader = stateReader;
        this.cooldownService = cooldownService;
        this.skillCastService = skillCastService;
    }

    private record Position(int row, int col) {
    }

    private record ActiveChar(String campaignCharacterId, String characterId, String kind,
                              Integer row, Integer col, boolean hasOtherMap, boolean self) {
    }

    private record WeaponOption(String characterItemId, String name, int attackRange) {
    }

    private record HeldItem(String characterItemId, String itemId, String name, int quantity,
                            String itemType, Integer stackable, Integer healAmount,
                            Integer useRange, Integer effectRange, String itemStatus) {
        int useRangeOrDefault() {
            return useRange == null ? 1 : useRange;
        }

        int effectRangeOrZero() {
            return effectRange == null ? 0 : Math.max(0, effectRange);
        }

        boolean isStackable() {
            return stackable != null && stackable == 1;
        }
    }

    private record CostRow(String skillCostId, String costType, Integer costAmount, String amountMode,
                           String itemId, String itemType) {
    }

    private record CostChoice(String skillName, String skillCostId, List<String> candidateItemIds) {
    }

    private record SkillOption(String skillId, String name, int useRange, int effectRange, boolean area,
                               List<String> legalTargets, List<Map<String, Object>> legalReleaseCells,
                               List<CostChoice> mandatoryChoices) {
    }

    /**
     * 生成本次可用的工具定义列表（固定顺序：move, attack, use_item, use_skill, dialogue, explore, give_item, end_turn）。
     */
    public List<Map<String, Object>> build(String campaignId, String campaignCharacterId) {
        CampaignSnapshotReader.EffectiveStats stats = snapshotReader.statsOf(campaignCharacterId);
        if (stats == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "AI 工具目录缺少生效角色数值：" + campaignCharacterId);
        }
        List<Map<String, Object>> tools = new ArrayList<>();
        // 0 血（鬼魂态）只提供 end_turn，与 BattleService 的鬼魂闸同口径。
        if (stats.healthPoint() <= 0) {
            tools.add(endTurnTool());
            return List.copyOf(tools);
        }
        int roundNo = cooldownService.campaignRoundNo(campaignId);
        Set<String> acted = stateReader.actedTypesThisRound(campaignId, campaignCharacterId, roundNo);
        AiDecisionVisionReader.ActorVision vision = visionReader.visionOf(campaignId, campaignCharacterId);
        String actorCharacterId = actorCharacterId(campaignCharacterId);
        boolean mirrorMode = stats.source() == CampaignSnapshotReader.EffectiveStats.Source.SNAPSHOT;
        Position actorPos = vision.actorRow() == null || vision.actorCol() == null
                ? null : new Position(vision.actorRow(), vision.actorCol());
        List<ActiveChar> activeChars = activeChars(campaignId, campaignCharacterId, vision.mapId());

        // 1. move
        Map<String, Object> move = buildMove(campaignId, campaignCharacterId, actorCharacterId, stats, vision, actorPos);
        if (move != null) {
            tools.add(move);
        }

        // 2. attack
        if (!acted.contains(BattleActionTypes.WEAPON_DAMAGE)) {
            Map<String, Object> attack = buildAttack(campaignId, campaignCharacterId, actorCharacterId,
                    vision, actorPos, activeChars, mirrorMode);
            if (attack != null) {
                tools.add(attack);
            }
        }

        // 3. use_item
        List<HeldItem> bag = bagItems(campaignCharacterId, actorCharacterId, mirrorMode);
        List<HeldItem> usable = usableItems(bag);
        Map<String, Object> useItem = buildUseItem(campaignId, campaignCharacterId, actorCharacterId,
                vision, actorPos, activeChars, usable);
        if (useItem != null) {
            tools.add(useItem);
        }

        // 4. use_skill
        Map<String, Object> useSkill = buildUseSkill(campaignId, campaignCharacterId, actorCharacterId,
                stats, vision, actorPos, activeChars, bag, roundNo);
        if (useSkill != null) {
            tools.add(useSkill);
        }

        // 5. dialogue（本回合未对话即可；目标可省略 = 自言自语）
        if (!acted.contains(BattleActionTypes.SAY)) {
            tools.add(buildDialogue(campaignId, vision, actorPos, actorCharacterId, activeChars));
        }

        // 6. explore
        if (!acted.contains(BattleActionTypes.EXPLORE)) {
            tools.add(noArgTool("explore", "探索当前地图。每回合一次；本回合已探索后不再提供该工具。"));
        }

        // 7. give_item
        if (!acted.contains(BattleActionTypes.GIVE_ITEM)) {
            Map<String, Object> give = buildGiveItem(campaignId, vision, actorPos, actorCharacterId,
                    activeChars, bag);
            if (give != null) {
                tools.add(give);
            }
        }

        // 8. end_turn 始终提供
        tools.add(endTurnTool());
        return List.copyOf(tools);
    }

    private String actorCharacterId(String campaignCharacterId) {
        List<String> ids = jdbc.queryForList(
                "select character_id from public.t_campaign_character where campaign_character_id = ?",
                String.class, campaignCharacterId);
        if (ids.isEmpty() || ids.get(0) == null) {
            throw new BizException(ErrorCode.PARAM_INVALID, "AI 工具目录找不到战役角色：" + campaignCharacterId);
        }
        return ids.get(0);
    }

    // ==================== 基础工具 ====================

    private Map<String, Object> buildMove(String campaignId, String campaignCharacterId, String actorCharacterId,
                                          CampaignSnapshotReader.EffectiveStats stats,
                                          AiDecisionVisionReader.ActorVision vision, Position actorPos) {
        if (!vision.hasMap() || actorPos == null) {
            return null;
        }
        List<CampaignMirrorReader.Cell> cells = mirror.cells(vision.map().mapSnapshotId());
        Set<VisionService.Cell> explored = new HashSet<>(visionService.exploredCells(campaignId, vision.mapId()));
        int stamina = stats.staminaPoint();
        List<Map<String, Object>> legal = new ArrayList<>();
        List<String> pairs = new ArrayList<>();
        for (CampaignMirrorReader.Cell cell : cells) {
            int row = cell.rowNo();
            int col = cell.colNo();
            if (row == actorPos.row() && col == actorPos.col()) {
                continue;
            }
            MovementDtos.MoveResolution resolution;
            try {
                resolution = movementManager.resolveMove(campaignId, vision.mapId(), actorCharacterId,
                        actorPos.row(), actorPos.col(), row, col, null);
            } catch (BizException e) {
                continue;
            }
            if (resolution.staminaCost() > stamina) {
                continue;
            }
            if (!pathExplored(campaignId, vision, actorPos, resolution.path(), explored)) {
                continue;
            }
            Map<String, Object> destination = new LinkedHashMap<>();
            destination.put("row", row);
            destination.put("col", col);
            destination.put("staminaCost", resolution.staminaCost());
            legal.add(destination);
            pairs.add("(" + row + "," + col + ")");
        }
        if (legal.isEmpty()) {
            return null;
        }
        Set<Integer> rows = new TreeSet<>();
        Set<Integer> cols = new TreeSet<>();
        List<String> costParts = new ArrayList<>();
        for (Map<String, Object> m : legal) {
            rows.add((Integer) m.get("row"));
            cols.add((Integer) m.get("col"));
            costParts.add("(" + m.get("row") + "," + m.get("col") + ")=" + m.get("staminaCost"));
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("toRowNo", intEnumProperty(rows, "目标行号（0 起）；合法行见 tool 描述与落点清单。"));
        props.put("toColNo", intEnumProperty(cols, "目标列号（0 起）；必须与行号组成可到达且已探索的落点。"));
        String description = "移动到一个可到达的格（8 邻最短路径，不传路径）。当前体力 " + stamina
                + "；可移动格：" + String.join("、", pairs) + "。体力消耗：" + String.join("、", costParts) + "。";
        return tool("move", description, props, List.of("toRowNo", "toColNo"));
    }

    private boolean pathExplored(String campaignId, AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                 List<MovementDtos.PathCell> path, Set<VisionService.Cell> explored) {
        if (!vision.hasMap() || path == null || path.isEmpty()) {
            return true;
        }
        BuildingZoneLookup.Zone actorZone = buildingZoneLookup.zoneAt(
                campaignId, vision.mapId(), actorPos.row(), actorPos.col());
        Set<String> knownBuildings = new HashSet<>();
        Set<String> exploredKeys = new HashSet<>();
        for (VisionService.Cell c : explored) {
            exploredKeys.add(c.rowNo() + ":" + c.colNo());
        }
        for (MovementDtos.PathCell cell : path) {
            if (cell.rowNo() == null || cell.colNo() == null) {
                continue;
            }
            int row = cell.rowNo();
            int col = cell.colNo();
            boolean known = exploredKeys.contains(row + ":" + col) || vision.isCellVisible(row, col);
            BuildingZoneLookup.Zone zone = buildingZoneLookup.zoneAt(campaignId, vision.mapId(), row, col);
            boolean insideKnownBuilding = zone != null && knownBuildings.contains(zone.mapBuildingId());
            if (!known && !insideKnownBuilding) {
                return false;
            }
            if (known && zone != null && zone.entrance()) {
                knownBuildings.add(zone.mapBuildingId());
            }
        }
        return true;
    }

    private Map<String, Object> buildAttack(String campaignId, String campaignCharacterId, String actorCharacterId,
                                            AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                            List<ActiveChar> activeChars, boolean mirrorMode) {
        List<WeaponOption> weapons = equippedWeapons(campaignCharacterId, actorCharacterId, mirrorMode);
        List<String> legalTargets = new ArrayList<>();
        List<String> targetDescriptions = new ArrayList<>();
        for (ActiveChar target : activeChars) {
            if (target.self()) {
                continue;
            }
            boolean reachable = false;
            // 空手射程 1。
            if (weaponTargetLegal(campaignId, vision, actorPos, actorCharacterId, target, 1)) {
                reachable = true;
            }
            for (WeaponOption weapon : weapons) {
                if (!reachable && weaponTargetLegal(campaignId, vision, actorPos, actorCharacterId, target,
                        weapon.attackRange())) {
                    reachable = true;
                }
            }
            if (reachable) {
                legalTargets.add(target.campaignCharacterId());
                targetDescriptions.add(target.campaignCharacterId() + "（" + targetName(target.campaignCharacterId()) + "）");
            }
        }
        if (legalTargets.isEmpty()) {
            return null;
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("targetCampaignCharacterId", stringEnumProperty(legalTargets,
                "攻击目标（战役角色 ID）；合法目标：" + String.join("、", targetDescriptions) + "。"));
        List<String> weaponIds = new ArrayList<>();
        List<String> weaponDescriptions = new ArrayList<>();
        for (WeaponOption weapon : weapons) {
            weaponIds.add(weapon.characterItemId());
            weaponDescriptions.add(weapon.characterItemId() + "（" + weapon.name() + "，攻击距离 " + weapon.attackRange() + "）");
        }
        if (!weaponIds.isEmpty()) {
            props.put("characterItemId", stringEnumProperty(weaponIds,
                    "选用的已装备武器（characterItemId）；省略 = 空手（攻击距离 1）。合法武器："
                            + String.join("、", weaponDescriptions) + "。"));
        }
        String description = "进行武器攻击（空手也算），每回合一次。目标必须可见且在所选武器攻击距离内。"
                + "合法目标：" + String.join("、", targetDescriptions) + "。"
                + (weaponIds.isEmpty() ? "当前没有已装备武器，只能空手。"
                : "已装备武器：" + String.join("、", weaponDescriptions) + "；省略 characterItemId 表示空手。");
        return tool("attack", description, props, List.of("targetCampaignCharacterId"));
    }

    private boolean weaponTargetLegal(String campaignId, AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                      String actorCharacterId, ActiveChar target, int range) {
        if (!vision.hasMap() || actorPos == null) {
            return true;
        }
        if (target.row() == null) {
            return !target.hasOtherMap();     // 无位置不判；在其它图有位置则不能交互
        }
        if (!buildingInteractionAllowed(campaignId, vision, actorPos, target.row(), target.col())) {
            return false;
        }
        if (!targetVisible(vision, target)) {
            return false;
        }
        return chebyshev(actorPos.row(), actorPos.col(), target.row(), target.col()) <= range;
    }

    private List<WeaponOption> equippedWeapons(String campaignCharacterId, String characterId, boolean mirrorMode) {
        String sql;
        Object[] args;
        if (mirrorMode) {
            sql = "select ci.source_character_item_id as row_id, i.item_name, i.attack_range"
                    + " from public.t_campaign_character_item_snapshot ci"
                    + " join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.campaign_character_id = ? and ci.status = ? and ci.equip_slot in (?, ?)"
                    + "   and i.status = ? and i.item_type = ?"
                    + " order by case ci.equip_slot when 'LEFT_HAND' then 1 else 2 end, ci.source_character_item_id";
            args = new Object[] {campaignCharacterId, HoldStatuses.HELD, EquipSlots.LEFT_HAND,
                    EquipSlots.RIGHT_HAND, ItemStatuses.ENABLED, ItemTypes.WEAPON};
        } else {
            sql = "select ci.character_item_id as row_id, i.item_name, i.attack_range"
                    + " from public.t_character_item ci"
                    + " join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.character_id = ? and ci.status = ? and ci.equip_slot in (?, ?)"
                    + "   and i.status = ? and i.item_type = ?"
                    + " order by case ci.equip_slot when 'LEFT_HAND' then 1 else 2 end, ci.character_item_id";
            args = new Object[] {characterId, HoldStatuses.HELD, EquipSlots.LEFT_HAND,
                    EquipSlots.RIGHT_HAND, ItemStatuses.ENABLED, ItemTypes.WEAPON};
        }
        List<WeaponOption> list = new ArrayList<>();
        jdbc.query(sql, rs -> {
            Integer range = rs.getObject("attack_range", Integer.class);
            String name = rs.getString("item_name");
            list.add(new WeaponOption(rs.getString("row_id"), name == null ? "未知武器" : name,
                    range == null ? 1 : range));
        }, args);
        return list;
    }

    private Map<String, Object> buildDialogue(String campaignId, AiDecisionVisionReader.ActorVision vision,
                                              Position actorPos, String actorCharacterId, List<ActiveChar> activeChars) {
        List<String> targets = new ArrayList<>();
        List<String> descriptions = new ArrayList<>();
        for (ActiveChar target : activeChars) {
            if (target.self() || CharacterKinds.FIXED_BUILDING.equals(target.kind())) {
                continue;
            }
            if (adjacentAndVisible(campaignId, vision, actorPos, target)) {
                targets.add(target.campaignCharacterId());
                descriptions.add(target.campaignCharacterId() + "（" + targetName(target.campaignCharacterId()) + "）");
            }
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("sayText", new LinkedHashMap<>(Map.of(
                "type", "string",
                "description", "要说的话，trim 后 1~100 字。")));
        if (!targets.isEmpty()) {
            props.put("targetCampaignCharacterId", stringEnumProperty(targets,
                    "对话对象（战役角色 ID，可选）；必须可见、8 邻且可交互。合法对象："
                            + String.join("、", descriptions) + "。省略 = 自言自语。"));
        }
        String description = "说话（每回合一次）。targetCampaignCharacterId 可省略 = 自言自语；"
                + (targets.isEmpty() ? "当前没有可选的邻格对话对象。" : "合法对象：" + String.join("、", descriptions) + "。");
        return tool("dialogue", description, props, List.of("sayText"));
    }

    private boolean adjacentAndVisible(String campaignId, AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                       ActiveChar target) {
        if (!vision.hasMap() || actorPos == null) {
            return true;
        }
        if (target.row() == null) {
            return !target.hasOtherMap();
        }
        if (!targetVisible(vision, target)) {
            return false;
        }
        if (chebyshev(actorPos.row(), actorPos.col(), target.row(), target.col()) > 1) {
            return false;
        }
        return buildingInteractionAllowed(campaignId, vision, actorPos, target.row(), target.col());
    }

    private Map<String, Object> buildGiveItem(String campaignId, AiDecisionVisionReader.ActorVision vision,
                                              Position actorPos, String actorCharacterId,
                                              List<ActiveChar> activeChars, List<HeldItem> bag) {
        List<String> itemIds = new ArrayList<>();
        List<String> itemDescriptions = new ArrayList<>();
        int maxQuantity = 1;
        for (HeldItem item : bag) {
            if (item.quantity() < 1) {
                continue;
            }
            itemIds.add(item.characterItemId());
            int max = item.isStackable() ? item.quantity() : 1;
            maxQuantity = Math.max(maxQuantity, max);
            itemDescriptions.add(item.characterItemId() + "（" + item.name() + "，可赠 " + max + "）");
        }
        List<String> targets = new ArrayList<>();
        List<String> targetDescriptions = new ArrayList<>();
        for (ActiveChar target : activeChars) {
            if (target.self() || CharacterKinds.FIXED_BUILDING.equals(target.kind())) {
                continue;
            }
            if (!adjacentAndVisible(campaignId, vision, actorPos, target)) {
                continue;
            }
            CampaignSnapshotReader.EffectiveStats targetStats = snapshotReader.statsOf(target.campaignCharacterId());
            if (targetStats == null || targetStats.healthPoint() <= 0) {
                continue;       // 不可向死亡状态角色赠予物品
            }
            targets.add(target.campaignCharacterId());
            targetDescriptions.add(target.campaignCharacterId() + "（" + targetName(target.campaignCharacterId()) + "）");
        }
        if (itemIds.isEmpty() || targets.isEmpty()) {
            return null;
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("characterItemId", stringEnumProperty(itemIds,
                "要赠予的背包物品持有行 ID（必须未装备）；合法物品：" + String.join("、", itemDescriptions) + "。"));
        props.put("targetCampaignCharacterId", stringEnumProperty(targets,
                "赠予对象（战役角色 ID）；必须存活、可见、8 邻且可交互。合法对象：" + String.join("、", targetDescriptions) + "。"));
        Map<String, Object> qty = new LinkedHashMap<>();
        qty.put("type", "integer");
        qty.put("minimum", 1);
        qty.put("maximum", maxQuantity);
        qty.put("description", "赠予数量，1 起且不得超过所选物品源行数量；不可堆叠物品只能为 1。");
        props.put("quantity", qty);
        String description = "赠予背包里的物品给 8 邻内存活的其他角色，每回合一次。"
                + "合法物品：" + String.join("、", itemDescriptions) + "。合法对象：" + String.join("、", targetDescriptions) + "。";
        return tool("give_item", description, props, List.of("characterItemId", "targetCampaignCharacterId", "quantity"));
    }

    // ==================== 物品工具 ====================

    private List<HeldItem> bagItems(String campaignCharacterId, String characterId, boolean mirrorMode) {
        String sql;
        Object[] args;
        if (mirrorMode) {
            sql = "select ci.source_character_item_id as row_id, ci.item_id, coalesce(ci.quantity, 1) as quantity,"
                    + " i.item_name, i.item_type, i.stackable, i.heal_amount, i.use_range, i.effect_range, i.status as item_status"
                    + " from public.t_campaign_character_item_snapshot ci"
                    + " join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.campaign_character_id = ? and ci.status = ? and ci.equip_slot is null";
            args = new Object[] {campaignCharacterId, HoldStatuses.HELD};
        } else {
            sql = "select ci.character_item_id as row_id, ci.item_id, coalesce(ci.quantity, 1) as quantity,"
                    + " i.item_name, i.item_type, i.stackable, i.heal_amount, i.use_range, i.effect_range, i.status as item_status"
                    + " from public.t_character_item ci"
                    + " join public.t_item i on i.item_id = ci.item_id"
                    + " where ci.character_id = ? and ci.status = ? and ci.equip_slot is null";
            args = new Object[] {characterId, HoldStatuses.HELD};
        }
        sql += " order by i.item_name, row_id";
        List<HeldItem> list = new ArrayList<>();
        jdbc.query(sql, rs -> {
            list.add(new HeldItem(rs.getString("row_id"), rs.getString("item_id"),
                    rs.getString("item_name") == null ? "未知物品" : rs.getString("item_name"),
                    rs.getInt("quantity"), rs.getString("item_type"),
                    rs.getObject("stackable", Integer.class), rs.getObject("heal_amount", Integer.class),
                    rs.getObject("use_range", Integer.class), rs.getObject("effect_range", Integer.class),
                    rs.getString("item_status")));
        }, args);
        return list;
    }

    private List<HeldItem> usableItems(List<HeldItem> bag) {
        List<HeldItem> usable = new ArrayList<>();
        for (HeldItem item : bag) {
            if (item.quantity() < 1 || !ItemStatuses.ENABLED.equals(item.itemStatus())
                    || !ItemTypes.CONSUMABLE.equals(item.itemType())) {
                continue;
            }
            boolean heal = item.healAmount() != null && item.healAmount() >= 1;
            if (!heal && !hasUseBuffRows(item.itemId())) {
                continue;
            }
            usable.add(item);
        }
        return usable;
    }

    private boolean hasUseBuffRows(String itemId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_item_buff where item_id = ? and timing_type = ?",
                Integer.class, itemId, ITEM_BUFF_TIMING_USE);
        return count != null && count > 0;
    }

    private Map<String, Object> buildUseItem(String campaignId, String campaignCharacterId, String actorCharacterId,
                                             AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                             List<ActiveChar> activeChars, List<HeldItem> usable) {
        if (usable.isEmpty()) {
            return null;
        }
        List<String> itemIds = new ArrayList<>();
        List<String> itemDescriptions = new ArrayList<>();
        Set<String> targetUnion = new LinkedHashSet<>();
        Map<String, String> targetNames = new LinkedHashMap<>();
        List<Map<String, Object>> releaseUnion = new ArrayList<>();
        for (HeldItem item : usable) {
            itemIds.add(item.characterItemId());
            List<String> legalTargets = new ArrayList<>();
            List<String> targetLabels = new ArrayList<>();
            for (ActiveChar target : activeChars) {
                if (target.self()) {
                    legalTargets.add(target.campaignCharacterId());
                    targetLabels.add(target.campaignCharacterId() + "（自己）");
                    continue;
                }
                if (itemTargetLegal(campaignId, vision, actorPos, actorCharacterId, target, item.useRangeOrDefault())) {
                    legalTargets.add(target.campaignCharacterId());
                    targetLabels.add(target.campaignCharacterId() + "（" + targetName(target.campaignCharacterId()) + "）");
                }
            }
            for (String id : legalTargets) {
                targetUnion.add(id);
                targetNames.put(id, targetName(id));
            }
            List<Map<String, Object>> releases = vision.hasMap() && actorPos != null
                    ? legalReleaseCells(campaignId, vision, actorPos, activeChars, item.useRangeOrDefault(),
                            item.effectRangeOrZero()) : List.of();
            releaseUnion.addAll(releases);
            itemDescriptions.add(item.characterItemId() + "（" + item.name() + "，使用距离 " + item.useRangeOrDefault()
                    + "，作用距离 " + item.effectRangeOrZero() + "，数量 " + item.quantity()
                    + "；合法目标：" + (targetLabels.isEmpty() ? "无" : String.join("、", targetLabels)) + "）");
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("characterItemId", stringEnumProperty(itemIds,
                "要使用的消耗品持有行 ID；合法物品：" + String.join("；", itemDescriptions) + "。"));
        if (!targetUnion.isEmpty()) {
            props.put("targetCampaignCharacterId", stringEnumProperty(new ArrayList<>(targetUnion),
                    "使用目标（战役角色 ID，可选）；省略 = 自己。合法目标：" + joinTargetLabels(targetNames) + "。"));
        }
        if (!releaseUnion.isEmpty()) {
            addReleaseProperties(props, releaseUnion, "可选的地图释放点，必须成对给；省略时按主目标所在格确定。"
                    + "仅当目标在释放距离内且在视野内时合法；releaseRowNo / releaseColNo 的合法组合见可释放格清单。");
        }
        String description = "使用一件可用消耗品（每回合可用多件，由物品规则决定治疗或增减益）。"
                + "characterItemId 必填；targetCampaignCharacterId 省略 = 自己。"
                + "物品与合法目标：" + String.join("；", itemDescriptions) + "。";
        if (!releaseUnion.isEmpty()) {
            description += "可释放格：" + releaseCellList(releaseUnion) + "。";
        }
        return tool("use_item", description, props, List.of("characterItemId"));
    }

    private boolean itemTargetLegal(String campaignId, AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                    String actorCharacterId, ActiveChar target, int useRange) {
        if (!vision.hasMap() || actorPos == null) {
            return true;
        }
        if (target.row() == null) {
            return !target.hasOtherMap();
        }
        if (!targetVisible(vision, target)) {
            return false;
        }
        int distance = chebyshev(actorPos.row(), actorPos.col(), target.row(), target.col());
        if (distance != 0 && distance > useRange) {
            return false;
        }
        return buildingInteractionAllowed(campaignId, vision, actorPos, target.row(), target.col());
    }

    private List<Map<String, Object>> legalReleaseCells(String campaignId, AiDecisionVisionReader.ActorVision vision,
                                                        Position actorPos, List<ActiveChar> activeChars,
                                                        int useRange, int effectRange) {
        List<Map<String, Object>> legal = new ArrayList<>();
        if (!vision.hasMap() || actorPos == null) {
            return legal;
        }
        for (CampaignMirrorReader.Cell cell : mirror.cells(vision.map().mapSnapshotId())) {
            int row = cell.rowNo();
            int col = cell.colNo();
            if (!vision.isCellVisible(row, col)) {
                continue;
            }
            int distance = chebyshev(actorPos.row(), actorPos.col(), row, col);
            if (distance != 0 && distance > useRange) {
                continue;
            }
            if (!buildingInteractionAllowed(campaignId, vision, actorPos, row, col)) {
                continue;
            }
            if (!hasEffectTarget(campaignId, vision, actorPos, activeChars, row, col, effectRange)) {
                continue;
            }
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("row", row);
            point.put("col", col);
            legal.add(point);
        }
        return legal;
    }

    private boolean hasEffectTarget(String campaignId, AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                    List<ActiveChar> activeChars, int releaseRow, int releaseCol, int effectRange) {
        for (ActiveChar target : activeChars) {
            if (target.row() == null || target.col() == null) {
                continue;
            }
            if (chebyshev(releaseRow, releaseCol, target.row(), target.col()) > effectRange) {
                continue;
            }
            if (actorPos != null && !buildingInteractionAllowed(campaignId, vision, actorPos, target.row(), target.col())) {
                continue;
            }
            return true;
        }
        return false;
    }

    // ==================== 技能工具 ====================

    private Map<String, Object> buildUseSkill(String campaignId, String campaignCharacterId, String actorCharacterId,
                                              CampaignSnapshotReader.EffectiveStats stats,
                                              AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                              List<ActiveChar> activeChars, List<HeldItem> bag, int roundNo) {
        List<SkillOption> available = new ArrayList<>();
        jdbc.query(
                "select cs.skill_id, s.skill_name, s.skill_type, s.cooldown_rounds, s.use_range, s.effect_range,"
                        + " s.range_type, s.buff_duration_rounds, s.damage_value"
                        + " from public.t_character_skill cs"
                        + " join public.t_skill s on s.skill_id = cs.skill_id"
                        + " where cs.character_id = ? and cs.status = 'EQUIPPED' and s.status = 'ENABLED'"
                        + "   and s.skill_type <> 'PASSIVE'"
                        + " order by s.skill_name, cs.skill_id",
                rs -> {
                    String skillId = rs.getString("skill_id");
                    String skillName = rs.getString("skill_name");
                    try {
                        cooldownService.requireReady(campaignId, campaignCharacterId, skillId, roundNo);
                    } catch (BizException onCooldown) {
                        return;
                    }
                    try {
                        // 可放性：必须至少有属性效果 / 增减益行 / 伤害值之一（与执行时的 40938 同一实现）。
                        skillCastService.requireStateEffects(skillId, rs.getObject("buff_duration_rounds", Integer.class));
                    } catch (BizException notCastable) {
                        return;
                    }
                    Integer useRangeRaw = rs.getObject("use_range", Integer.class);
                    Integer effectRangeRaw = rs.getObject("effect_range", Integer.class);
                    int useRange = useRangeRaw == null ? 1 : useRangeRaw;
                    int effectRange = effectRangeRaw == null ? 0 : Math.max(0, effectRangeRaw);
                    String rangeType = rs.getString("range_type");
                    boolean area = "AREA".equals(rangeType) || (rangeType == null && effectRange > 0);
                    List<CostRow> costs = skillCosts(skillId);
                    List<CostChoice> choices = new ArrayList<>();
                    if (!resourcesSufficient(stats, skillName, costs, bag, choices)) {
                        return;
                    }
                    List<String> legalTargets = new ArrayList<>();
                    for (ActiveChar target : activeChars) {
                        if (target.self()) {
                            legalTargets.add(target.campaignCharacterId());
                            continue;
                        }
                        if (skillTargetLegal(campaignId, vision, actorPos, actorCharacterId, target, useRange, area)) {
                            legalTargets.add(target.campaignCharacterId());
                        }
                    }
                    List<Map<String, Object>> releases = area && vision.hasMap() && actorPos != null
                            ? legalReleaseCells(campaignId, vision, actorPos, activeChars, useRange, effectRange)
                            : List.of();
                    available.add(new SkillOption(skillId, skillName == null ? "未知技能" : skillName,
                            useRange, effectRange, area, legalTargets, releases, choices));
                },
                actorCharacterId);
        if (available.isEmpty()) {
            return null;
        }
        List<String> skillIds = new ArrayList<>();
        List<String> skillDescriptions = new ArrayList<>();
        Set<String> targetUnion = new LinkedHashSet<>();
        Map<String, String> targetNames = new LinkedHashMap<>();
        List<Map<String, Object>> releaseUnion = new ArrayList<>();
        List<CostChoice> allChoices = new ArrayList<>();
        for (SkillOption skill : available) {
            skillIds.add(skill.skillId());
            List<String> labels = new ArrayList<>();
            for (String targetId : skill.legalTargets()) {
                targetUnion.add(targetId);
                targetNames.put(targetId, targetName(targetId));
                labels.add(targetId + "（" + targetName(targetId) + "）");
            }
            releaseUnion.addAll(skill.legalReleaseCells());
            allChoices.addAll(skill.mandatoryChoices());
            skillDescriptions.add(skill.skillId() + "（" + skill.name() + "，"
                    + (skill.area() ? "范围" : "单体") + "，使用距离 " + skill.useRange()
                    + "，作用距离 " + skill.effectRange() + "，可选目标："
                    + (labels.isEmpty() ? "无" : String.join("、", labels)) + "）");
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("skillId", stringEnumProperty(skillIds,
                "要使用的技能 ID（仅已装配、未冷却、资源足够且有合法目标的主动技能）；合法技能："
                        + String.join("；", skillDescriptions) + "。"));
        if (!targetUnion.isEmpty()) {
            props.put("targetCampaignCharacterId", stringEnumProperty(new ArrayList<>(targetUnion),
                    "技能目标（战役角色 ID，可选）；省略 = 自己。合法目标（跨技能并集）："
                            + joinTargetLabels(targetNames) + "；每个技能的具体合法目标见 skillId 描述。"));
        }
        if (!releaseUnion.isEmpty()) {
            addReleaseProperties(props, releaseUnion,
                    "可选的地图释放点，必须成对给；仅范围（AREA）技能可指定，单体技能不得给。"
                            + "释放点必须在视野内、与自身距离不超过技能使用距离且作用范围内至少有一名角色。");
        }
        if (!allChoices.isEmpty()) {
            Map<String, Object> choiceItemProps = new LinkedHashMap<>();
            choiceItemProps.put("skillCostId", new LinkedHashMap<>(Map.of(
                    "type", "string", "description", "技能消耗行 ID。")));
            choiceItemProps.put("characterItemId", new LinkedHashMap<>(Map.of(
                    "type", "string", "description", "所选的背包物品持有行 ID。")));
            Map<String, Object> choiceItem = new LinkedHashMap<>();
            choiceItem.put("type", "object");
            choiceItem.put("properties", choiceItemProps);
            choiceItem.put("required", List.of("skillCostId", "characterItemId"));
            choiceItem.put("additionalProperties", false);
            Map<String, Object> costItems = new LinkedHashMap<>();
            costItems.put("type", "array");
            costItems.put("items", choiceItem);
            costItems.put("description", "消耗物品选择；当所选技能存在多件候选消耗品时必填。需要选择的技能："
                    + costChoiceDescriptions(allChoices));
            props.put("costItems", costItems);
        }
        List<String> required = new ArrayList<>();
        required.add("skillId");
        if (!allChoices.isEmpty()) {
            // 协议 §6.2：存在多候选物品消耗时由 schema 要求；其它技能忽略该字段即可（可传空数组）。
            required.add("costItems");
        }
        String description = "使用已装配的主动技能（每回合可多次，受冷却与资源限制）。"
                + "合法技能：" + String.join("；", skillDescriptions) + "。"
                + (allChoices.isEmpty() ? "" : "需要 costItems 的技能：" + costChoiceDescriptions(allChoices) + "。");
        if (!releaseUnion.isEmpty()) {
            description += "可释放格（范围技能）：" + releaseCellList(releaseUnion) + "。";
        }
        return tool("use_skill", description, props, required);
    }

    private List<CostRow> skillCosts(String skillId) {
        return jdbc.query(
                "select skill_cost_id, cost_type, cost_amount, amount_mode, item_id, item_type"
                        + " from public.t_skill_cost where skill_id = ? order by sort_no, skill_cost_id",
                (rs, rowNum) -> new CostRow(rs.getString("skill_cost_id"), rs.getString("cost_type"),
                        rs.getObject("cost_amount", Integer.class), rs.getString("amount_mode"),
                        rs.getString("item_id"), rs.getString("item_type")),
                skillId);
    }

    private boolean resourcesSufficient(CampaignSnapshotReader.EffectiveStats stats, String skillName,
                                        List<CostRow> costs, List<HeldItem> bag, List<CostChoice> mandatoryChoices) {
        for (CostRow row : costs) {
            int raw = row.costAmount() == null ? 0 : row.costAmount();
            int amount = raw;
            if ("PERCENT".equals(row.amountMode())) {
                if (!"HEALTH".equals(row.costType()) && !"SPIRIT".equals(row.costType())) {
                    return false;
                }
                int cap = "HEALTH".equals(row.costType()) ? stats.maxHealthPoint() : stats.maxSpiritPoint();
                amount = Math.max(1, (cap * raw) / 100);
            }
            if (amount <= 0) {
                continue;
            }
            String type = row.costType();
            switch (type == null ? "" : type) {
                case "PROFESSION" -> {
                    if (stats.professionPoint() < amount) return false;
                }
                case "MIND" -> {
                    if (stats.mindPoint() < amount) return false;
                }
                case "SPIRIT" -> {
                    if (stats.spiritPoint() < amount) return false;
                }
                case "STAMINA" -> {
                    if (stats.staminaPoint() < amount) return false;
                }
                case "HEALTH" -> {
                    if (stats.healthPoint() <= amount) return false;
                }
                case "ITEM" -> {
                    List<String> candidates = new ArrayList<>();
                    for (HeldItem item : bag) {
                        if (item.quantity() < amount) continue;
                        boolean matches = row.itemId() != null
                                ? row.itemId().equals(item.itemId())
                                : row.itemType() != null && row.itemType().equals(item.itemType());
                        if (matches) {
                            candidates.add(item.characterItemId());
                        }
                    }
                    if (candidates.isEmpty()) {
                        return false;
                    }
                    if (candidates.size() > 1) {
                        mandatoryChoices.add(new CostChoice(skillName, row.skillCostId(), candidates));
                    }
                }
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean skillTargetLegal(String campaignId, AiDecisionVisionReader.ActorVision vision, Position actorPos,
                                     String actorCharacterId, ActiveChar target, int useRange, boolean area) {
        if (!vision.hasMap() || actorPos == null) {
            return true;
        }
        if (target.row() == null) {
            return !target.hasOtherMap();
        }
        if (!area && !targetVisible(vision, target)) {
            return false;
        }
        if (area && !vision.isCellVisible(target.row(), target.col())) {
            // 范围技能：主目标格作为释放点时也必须在阵营当前视野内（与 requireReleasePointInVision 同口径）。
            return false;
        }
        int distance = chebyshev(actorPos.row(), actorPos.col(), target.row(), target.col());
        if (distance != 0 && distance > useRange) {
            return false;
        }
        return buildingInteractionAllowed(campaignId, vision, actorPos, target.row(), target.col());
    }

    private String costChoiceDescriptions(List<CostChoice> choices) {
        List<String> parts = new ArrayList<>();
        for (CostChoice c : choices) {
            parts.add("技能「" + c.skillName() + "」的 skillCostId=" + c.skillCostId()
                    + " 必须从 [" + String.join(", ", c.candidateItemIds()) + "] 中选一件");
        }
        return String.join("；", parts);
    }

    // ==================== 公共辅助 ====================

    private List<ActiveChar> activeChars(String campaignId, String actorCampaignCharacterId, String actorMapId) {
        Map<String, ActiveAccumulator> map = new LinkedHashMap<>();
        jdbc.query(
                "select cc.campaign_character_id, cc.character_id, c.character_kind, p.map_id, p.row_no, p.col_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " left join public.t_character_position p on p.character_id = cc.character_id and p.status = ?"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + " order by cc.campaign_character_id, p.map_id",
                rs -> {
                    String ccId = rs.getString("campaign_character_id");
                    String characterId = rs.getString("character_id");
                    String kind = rs.getString("character_kind");
                    ActiveAccumulator acc = map.computeIfAbsent(ccId, k -> new ActiveAccumulator(
                            ccId, characterId, kind));
                    String mapId = rs.getString("map_id");
                    if (mapId != null) {
                        if (actorMapId != null && actorMapId.equals(mapId)) {
                            acc.row = rs.getObject("row_no", Integer.class);
                            acc.col = rs.getObject("col_no", Integer.class);
                        } else {
                            acc.hasOtherMap = true;
                        }
                    }
                }, POSITION_ON_MAP, campaignId, ACTIVE);
        List<ActiveChar> list = new ArrayList<>();
        for (ActiveAccumulator acc : map.values()) {
            list.add(new ActiveChar(acc.ccId, acc.characterId, acc.kind, acc.row, acc.col,
                    acc.hasOtherMap, acc.ccId.equals(actorCampaignCharacterId)));
        }
        return list;
    }

    private static final class ActiveAccumulator {
        final String ccId;
        final String characterId;
        final String kind;
        Integer row;
        Integer col;
        boolean hasOtherMap;

        ActiveAccumulator(String ccId, String characterId, String kind) {
            this.ccId = ccId;
            this.characterId = characterId;
            this.kind = kind;
        }
    }

    private boolean targetVisible(AiDecisionVisionReader.ActorVision vision, ActiveChar target) {
        if (target.self()) {
            return true;
        }
        if (!vision.hasMap() || target.row() == null) {
            return true;
        }
        return vision.isTargetVisible(target.campaignCharacterId());
    }

    private boolean buildingInteractionAllowed(String campaignId, AiDecisionVisionReader.ActorVision vision,
                                               Position actorPos, int rowNo, int colNo) {
        if (vision.mapId() == null || actorPos == null) {
            return true;
        }
        BuildingZoneLookup.Zone zone = buildingZoneLookup.zoneAt(
                campaignId, vision.mapId(), actorPos.row(), actorPos.col());
        BuildingZoneLookup.Zone target = buildingZoneLookup.zoneAt(campaignId, vision.mapId(), rowNo, colNo);
        if (zone == null) {
            return target == null || target.entrance();
        }
        if (target != null && target.mapBuildingId().equals(zone.mapBuildingId())) {
            return true;
        }
        return zone.entrance() && target == null
                && chebyshev(actorPos.row(), actorPos.col(), rowNo, colNo) <= 1;
    }

    private String targetName(String campaignCharacterId) {
        List<String> rows = jdbc.query(
                "select coalesce(s.character_name, c.character_name) as name"
                        + " from public.t_campaign_character cc"
                        + " left join public.t_character c on c.character_id = cc.character_id"
                        + " left join public.t_campaign_character_snapshot s"
                        + "   on s.campaign_character_id = cc.campaign_character_id and s.status = 'ENABLED'"
                        + " where cc.campaign_character_id = ?",
                (rs, rowNum) -> rs.getString(1), campaignCharacterId);
        return rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank() ? "未知角色" : rows.get(0);
    }

    private String joinTargetLabels(Map<String, String> names) {
        List<String> labels = new ArrayList<>();
        for (Map.Entry<String, String> entry : names.entrySet()) {
            labels.add(entry.getKey() + "（" + entry.getValue() + "）");
        }
        return String.join("、", labels);
    }

    private void addReleaseProperties(Map<String, Object> props, List<Map<String, Object>> cells, String description) {
        Set<Integer> rows = new TreeSet<>();
        Set<Integer> cols = new TreeSet<>();
        for (Map<String, Object> cell : cells) {
            rows.add((Integer) cell.get("row"));
            cols.add((Integer) cell.get("col"));
        }
        props.put("releaseRowNo", intEnumProperty(rows, description + " 合法行号集合：" + rows + "。"));
        props.put("releaseColNo", intEnumProperty(cols, "释放点列号（0 起），必须与 releaseRowNo 成对。合法列号集合：" + cols + "。"));
    }

    private String releaseCellList(List<Map<String, Object>> cells) {
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> cell : cells) {
            parts.add("(" + cell.get("row") + "," + cell.get("col") + ")");
        }
        return String.join("、", parts);
    }

    private static long key(int row, int col) {
        return row * 100000L + col;
    }

    private static int chebyshev(int r1, int c1, int r2, int c2) {
        return Math.max(Math.abs(r1 - r2), Math.abs(c1 - c2));
    }

    // ==================== JSON Schema 构造 ====================

    private static Map<String, Object> tool(String name, String description,
                                            Map<String, Object> properties, List<String> required) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", name);
        function.put("description", description);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", required);
        parameters.put("additionalProperties", false);
        function.put("parameters", parameters);
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("type", "function");
        wrapper.put("function", function);
        return wrapper;
    }

    private static Map<String, Object> noArgTool(String name, String description) {
        return tool(name, description, new LinkedHashMap<>(), List.of());
    }

    private static Map<String, Object> endTurnTool() {
        return noArgTool("end_turn", "结束当前角色的回合。没有想做的事情时选择本操作；始终可用。");
    }

    private static Map<String, Object> stringEnumProperty(List<String> values, String description) {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "string");
        if (!values.isEmpty()) {
            prop.put("enum", List.copyOf(values));
        }
        prop.put("description", description);
        return prop;
    }

    private static Map<String, Object> intEnumProperty(Set<Integer> values, String description) {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "integer");
        prop.put("enum", List.copyOf(values));
        prop.put("description", description);
        return prop;
    }
}
