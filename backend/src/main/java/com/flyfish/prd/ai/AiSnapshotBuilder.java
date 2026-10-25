package com.flyfish.prd.ai;

import com.flyfish.prd.battle.BattleParticipantStatuses;
import com.flyfish.prd.item.EquipSlots;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemStatuses;
import com.flyfish.prd.item.ItemTypes;
import com.flyfish.prd.map.MapDefaults;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 感知快照与合法动作取值的**只读装配**（批次 39 / D28，契约 §46.2；
 * 批次 40 / D67 补 §47.4 / §47.5，协议 {@code docs/AI中心协议.md} §4 / §5）。
 *
 * **只发生成 NPC 自己能感知的信息**：以它当前所在格为中心、半径 6 格（Chebyshev 距离）内的
 * 地图格子与其它角色。玩家 OOC、隐藏数值、未揭示的地图一律不出现。
 *
 * 批次 40 把两处旧「效力边界」关掉，并补上协议 §4 的字段：
 * - **遮挡**（§47.5）：`visibleCells` 逐格做 Bresenham 超覆盖视线判定——行动者格到目标格的直线
 *   （含对角步）上只要存在**中间格** `passable = 0` 就遮挡；行动者自身格与 8 邻格**恒可见**；
 * - **听觉**（§47.5）：`audibleEvents` = 该战役最近 20 条已批准叙事消息（`status = VISIBLE`），
 *   按 `created_at` 倒序，不做距离衰减（简化口径，见契约 §47.5 / §46.9 效力边界）；
 * - **`knownTargets.combatStatus`**（§47.5）：读该战役 `T_CAMPAIGN_CHARACTER` 的 `ACTIVE` 行，
 *   没有该行时给 `null`。
 *
 * 除快照外，本类还提供**合法动作清单要用的只读取值**（契约 §47.4 的 `legalActions`）：
 * 行动者位置、可见格（含 `move_cost`）、占位坐标、已装备武器 / 已装配主动技能 / 持有消耗品。
 * 放在同一处是因为它们都只读同一组表（`T_MAP_CELL` / `T_CHARACTER_POSITION` /
 * `T_CHARACTER_ITEM` / `T_CHARACTER_SKILL` / `T_AI_NARRATIVE_MESSAGE`），
 * **ai 包里只留一份 JdbcTemplate 读侧**，免得同一事实出现两份查询口径。
 *
 * 用 JdbcTemplate 而不是新增仓库方法：只读、按坐标范围取值，写进仓库会多几个方法却更绕。
 */
@Component
public class AiSnapshotBuilder {

    /** 缺省视野半径（2026-10-18 口径）。 */
    private static final int VIEW_RADIUS = 6;

    /** 听觉事件取最近多少条（契约 §47.5：最近 20 条已批准叙事）。 */
    private static final int AUDIBLE_EVENT_LIMIT = 20;

    /** 「在图中」的位置状态（字典 `POSITION_STATUS`，与位置 / 战斗模块同一口径）。 */
    private static final String POSITION_ON_MAP = "ON_MAP";

    /** 「在用」的战役角色卡（字典 `CAMPAIGN_CHARACTER_STATUS`）。 */
    private static final String CAMPAIGN_CHARACTER_ACTIVE = "ACTIVE";

    /** 「已装配」的技能行（字典 `SKILL_HOLD_STATUS`）。 */
    private static final String SKILL_EQUIPPED = "EQUIPPED";

    /** 技能类型「主动」（字典 `SKILL_TYPE`；被动技能不得施放，§40）。 */
    private static final String SKILL_TYPE_ACTIVE = "ACTIVE";

    /** 地图底色格「启用」状态（字典 `ENABLE_STATUS`）。 */
    private static final String CELL_STATUS_ENABLED = "ENABLED";

    private final JdbcTemplate jdbc;

    public AiSnapshotBuilder(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 行动者在某张地图上的坐标；没有「在图中」的位置行时用 {@code null} 表示（不是 0,0）。 */
    public record ActorCell(int row, int col) {
    }

    /**
     * 一个可见格。
     *
     * `moveCost` 只服务 `legalActions.MOVE.allowedCells` 的裁剪（契约 §47.4），
     * **不进快照**——协议 §4 的 `visibleCells` 元素仍只有 `{row, col, terrainCode, passable}`。
     */
    public record VisibleCell(int row, int col, String terrainCode, int passable, int moveCost) {
    }

    /** 一个可见的其它角色（协议 §4 的 `knownTargets`；批次 40 补 `combatStatus`）。 */
    public record KnownTarget(String characterId, String characterName, String kind,
                              int row, int col, String combatStatus) {
    }

    /**
     * 组装感知快照。战斗内（有 mapId）给真实范围；战斗外（叙事类）只给自身数值与场景。
     *
     * @param campaignId 用于 `audibleEvents` 与 `knownTargets.combatStatus`；战斗外也传
     */
    public Map<String, Object> snapshot(String campaignId, String characterId, String mapId,
                                        String actorName, String personaId,
                                        Map<String, Object> selfAttributes) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        ActorCell actorCell = actorCell(characterId, mapId);
        Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("characterId", characterId);
        actor.put("characterName", actorName);
        actor.put("row", actorCell == null ? null : actorCell.row());
        actor.put("col", actorCell == null ? null : actorCell.col());
        snapshot.put("actor", actor);
        snapshot.put("visibleCells", visibleCells(characterId, mapId).stream()
                .map(this::cellView).toList());
        snapshot.put("audibleEvents", audibleEvents(campaignId));
        snapshot.put("selfAttributes", selfAttributes);
        snapshot.put("knownTargets", knownTargets(campaignId, characterId, mapId).stream()
                .map(this::targetView).toList());
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("mapId", mapId);
        scene.put("mapName", mapName(mapId));
        // 契约 §47.5：locationDesc / timeDesc 仍留空（字段留位，本批不做）
        scene.put("locationDesc", null);
        scene.put("timeDesc", null);
        snapshot.put("scene", scene);
        snapshot.put("personaId", personaId);
        return snapshot;
    }

    // ============================================================ 听觉（§47.5）

    /**
     * 该战役**最近 20 条已批准叙事消息**，按 `created_at` 倒序（同一时刻按消息 ID 兜底，保证可重放）。
     *
     * 口径：听觉范围 = 本战役已批准叙事，**不做距离过滤**（契约 §47.5 的简化口径）；
     * 战斗外同样适用。`type` 取消息类型（`SAY` / `NARRATE`），`text` = 正文。
     */
    public List<Map<String, Object>> audibleEvents(String campaignId) {
        if (campaignId == null || campaignId.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select message_type, content, character_id from public.t_ai_narrative_message"
                        + " where campaign_id = ? and status = ?"
                        + " order by created_at desc, message_id desc limit " + AUDIBLE_EVENT_LIMIT,
                campaignId, AiCodes.NARRATIVE_VISIBLE);
        List<Map<String, Object>> events = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", row.get("MESSAGE_TYPE"));
            event.put("text", row.get("CONTENT"));
            event.put("fromCharacterId", row.get("CHARACTER_ID"));
            events.add(event);
        }
        return events;
    }

    // ============================================================ 可见格（§47.5 遮挡）

    /**
     * 行动者能看见的格子：半径 6 格内、`T_MAP_CELL` 启用的格子中，**未被遮挡**的那些。
     *
     * 遮挡口径（契约 §47.5）：
     * 1. 行动者自身格与其 **8 邻格恒可见**（避免贴着墙反而看不见自己周围）；
     * 2. 其余格做 Bresenham **超覆盖**视线判定（含对角步）：直线上除起点 / 终点外的
     *    **中间格**若有 `passable = 0` → 该格不可见；
     * 3. 直线经过的格子若在 `T_MAP_CELL` 里缺行（数据缺格），按"不遮挡"处理——
     *    契约只把 `passable = 0` 当遮挡，缺行没有可判定的通行性。
     *
     * 结果按 `(row_no, col_no)` 升序，与旧实现一致（可重放）。
     */
    public List<VisibleCell> visibleCells(String characterId, String mapId) {
        ActorCell actor = actorCell(characterId, mapId);
        if (actor == null) {
            return List.of();
        }
        List<VisibleCell> box = cellsInBox(mapId, actor.row(), actor.col());
        Map<ActorCell, VisibleCell> byCoord = new HashMap<>();
        for (VisibleCell cell : box) {
            byCoord.put(new ActorCell(cell.row(), cell.col()), cell);
        }
        List<VisibleCell> visible = new ArrayList<>();
        for (VisibleCell cell : box) {
            if (isAlwaysVisible(actor, cell) || lineOfSightClear(actor, cell, byCoord)) {
                visible.add(cell);
            }
        }
        return visible;
    }

    /** 行动者自身格与 8 邻格恒可见（契约 §47.5）：Chebyshev 距离 ≤ 1，**含对角**。 */
    private static boolean isAlwaysVisible(ActorCell actor, VisibleCell cell) {
        int rowGap = Math.abs(cell.row() - actor.row());
        int colGap = Math.abs(cell.col() - actor.col());
        return Math.max(rowGap, colGap) <= 1;
    }

    /** 起点格与终点格之间（**不含两端**）是否所有超覆盖格都可通行。 */
    private static boolean lineOfSightClear(ActorCell actor, VisibleCell target,
                                            Map<ActorCell, VisibleCell> byCoord) {
        List<ActorCell> line = superCover(actor.row(), actor.col(), target.row(), target.col());
        for (int i = 1; i < line.size() - 1; i++) {
            VisibleCell cell = byCoord.get(line.get(i));
            if (cell != null && cell.passable() == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Bresenham **超覆盖**直线（supercover）：返回线段穿过的所有格坐标，**含对角步**。
     *
     * 整数判别式 {@code (1+2i)·dy − (1+2j)·dx}：为 0 走对角、小于 0 走行、大于 0 走列。
     * 线段恰好穿过格点时只记对角步（"含对角步"的字面读法），不再额外补两侧正交格。
     * 返回列表首尾分别是起点与终点。
     */
    private static List<ActorCell> superCover(int row0, int col0, int row1, int col1) {
        List<ActorCell> points = new ArrayList<>();
        int deltaRow = row1 - row0;
        int deltaCol = col1 - col0;
        int rowSteps = Math.abs(deltaRow);
        int colSteps = Math.abs(deltaCol);
        int rowStep = Integer.signum(deltaRow);
        int colStep = Integer.signum(deltaCol);
        int row = row0;
        int col = col0;
        points.add(new ActorCell(row, col));
        int rowStepped = 0;
        int colStepped = 0;
        while (rowStepped < rowSteps || colStepped < colSteps) {
            long decision = (1L + 2L * rowStepped) * colSteps
                    - (1L + 2L * colStepped) * rowSteps;
            if (decision == 0) {
                row += rowStep;
                col += colStep;
                rowStepped++;
                colStepped++;
            } else if (decision < 0) {
                row += rowStep;
                rowStepped++;
            } else {
                col += colStep;
                colStepped++;
            }
            points.add(new ActorCell(row, col));
        }
        return points;
    }

    /** 半径 6 格内的地图底色格（`T_MAP_CELL` 启用行）。 */
    private List<VisibleCell> cellsInBox(String mapId, int row, int col) {
        if (mapId == null || mapId.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select row_no, col_no, cell_type, passable, move_cost from public.t_map_cell"
                        + " where map_id = ? and status = ?"
                        + " and row_no between ? and ? and col_no between ? and ?"
                        + " order by row_no, col_no",
                mapId, CELL_STATUS_ENABLED,
                row - VIEW_RADIUS, row + VIEW_RADIUS, col - VIEW_RADIUS, col + VIEW_RADIUS);
        List<VisibleCell> cells = new ArrayList<>();
        for (Map<String, Object> cell : rows) {
            cells.add(new VisibleCell(
                    intOf(cell.get("ROW_NO")),
                    intOf(cell.get("COL_NO")),
                    cell.get("CELL_TYPE") == null ? null : String.valueOf(cell.get("CELL_TYPE")),
                    intOrDefault(cell.get("PASSABLE"), MapDefaults.PASSABLE),
                    intOrDefault(cell.get("MOVE_COST"), MapDefaults.MOVE_COST)));
        }
        return cells;
    }

    // ============================================================ 目标（§47.5 combatStatus）

    /**
     * 可见的其它角色（半径 6 格、`status = ON_MAP`、排除自己）。
     *
     * `combatStatus` 读**该战役** `T_CAMPAIGN_CHARACTER` 的 `ACTIVE` 行；没有该行（未加入本战役 /
     * 已停用）→ `null`（契约 §47.5）。左连接把"没有行"与"行里值为空"统一成 `null`，
     * 调用方无需再判。
     */
    public List<KnownTarget> knownTargets(String campaignId, String characterId, String mapId) {
        ActorCell actor = actorCell(characterId, mapId);
        if (actor == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select p.character_id, p.row_no, p.col_no, c.character_name, c.character_kind,"
                        + " cc.combat_status"
                        + " from public.t_character_position p"
                        + " join public.t_character c on c.character_id = p.character_id"
                        + " left join public.t_campaign_character cc"
                        + "   on cc.campaign_id = ? and cc.character_id = p.character_id"
                        + "   and cc.status = ?"
                        + " where p.map_id = ? and p.status = ? and p.character_id <> ?"
                        + " and p.row_no between ? and ? and p.col_no between ? and ?"
                        + " order by p.row_no, p.col_no, p.character_id",
                campaignId, CAMPAIGN_CHARACTER_ACTIVE, mapId, POSITION_ON_MAP, characterId,
                actor.row() - VIEW_RADIUS, actor.row() + VIEW_RADIUS,
                actor.col() - VIEW_RADIUS, actor.col() + VIEW_RADIUS);
        List<KnownTarget> targets = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            targets.add(new KnownTarget(
                    stringOf(row.get("CHARACTER_ID")),
                    stringOf(row.get("CHARACTER_NAME")),
                    stringOf(row.get("CHARACTER_KIND")),
                    intOf(row.get("ROW_NO")),
                    intOf(row.get("COL_NO")),
                    stringOf(row.get("COMBAT_STATUS"))));
        }
        return targets;
    }

    // ============================================================ 合法动作取值（§47.4）

    /** 行动者在某张图上的坐标；没有位置行 / 没有地图时返回 {@code null}。 */
    public ActorCell actorCell(String characterId, String mapId) {
        if (characterId == null || mapId == null || mapId.isBlank()) {
            return null;
        }
        List<ActorCell> rows = jdbc.query(
                "select row_no, col_no from public.t_character_position"
                        + " where character_id = ? and map_id = ? and status = ?",
                (rs, rowNum) -> new ActorCell(intColumn(rs, "row_no"), intColumn(rs, "col_no")),
                characterId, mapId, POSITION_ON_MAP);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 同一张图上**其它角色**占用的坐标（`T_CHARACTER_POSITION` 的 `ON_MAP` 行，排除自己）。
     *
     * 供 `MOVE.allowedCells` 的「无其它角色占位」裁剪（契约 §47.4）；与执行阶段
     * `BattleService.occupiedByOther` / `PositionService.assertCellNotOccupied` 同一判据
     * （同图、同坐标、`ON_MAP`、不是自己）。
     */
    public Set<ActorCell> occupiedCells(String mapId, String excludeCharacterId) {
        if (mapId == null || mapId.isBlank()) {
            return Set.of();
        }
        List<ActorCell> rows = jdbc.query(
                "select row_no, col_no from public.t_character_position"
                        + " where map_id = ? and status = ? and character_id <> ?",
                (rs, rowNum) -> new ActorCell(intColumn(rs, "row_no"), intColumn(rs, "col_no")),
                mapId, POSITION_ON_MAP, excludeCharacterId);
        return new HashSet<>(rows);
    }

    /**
     * 本场战斗**在战**参战者的角色卡 ID 集合（`T_BATTLE_PARTICIPANT` → `T_CAMPAIGN_CHARACTER`）。
     *
     * 「在战」的判据与 {@link BattleParticipantStatuses#isActive} 唯一口径一致：
     * `participant_status = LEFT` 才算退出，**历史 NULL 行按在战处理**（§38.2）。
     * 供 `ATTACK.targets` / `USE_ITEM.targets` 收紧到本场战斗（Lead 2026-10-26 裁定）：
     * 战役内但不在本场战斗的角色给出去也执行不了（`40413`），所以在枚举阶段就剔掉。
     */
    public Set<String> battleParticipantCharacterIds(String battleId) {
        if (battleId == null || battleId.isBlank()) {
            return Set.of();
        }
        List<String> rows = jdbc.query(
                "select cc.character_id from public.t_battle_participant p"
                        + " join public.t_campaign_character cc"
                        + "   on cc.campaign_character_id = p.campaign_character_id"
                        + " where p.battle_id = ?"
                        + " and (p.participant_status is null or p.participant_status <> ?)",
                (rs, rowNum) -> rs.getString(1),
                battleId, BattleParticipantStatuses.LEFT);
        return new HashSet<>(rows);
    }

    /**
     * 行动者**已装备在左手 / 右手槽**的启用武器（`T_CHARACTER_ITEM.character_item_id`）。
     *
     * 与执行阶段 `BattleService.requireHeldWeapon` 同一组条件（持有中 + 定义启用 + 类型武器 +
     * 左右手槽），所以 `ATTACK.itemIds` 列出来的每个 id 执行时都能过武器校验（契约 §47.4）。
     */
    public List<String> equippedWeaponItemIds(String characterId) {
        if (characterId == null) {
            return List.of();
        }
        return jdbc.query(
                "select ci.character_item_id from public.t_character_item ci"
                        + " join public.t_item i on i.item_id = ci.item_id"
                        + " where ci.character_id = ? and ci.status = ?"
                        + " and ci.equip_slot in (?, ?) and i.item_type = ? and i.status = ?"
                        + " order by ci.character_item_id",
                (rs, rowNum) -> rs.getString(1),
                characterId, HoldStatuses.HELD,
                EquipSlots.LEFT_HAND, EquipSlots.RIGHT_HAND,
                ItemTypes.WEAPON, ItemStatuses.ENABLED);
    }

    /**
     * 行动者**已装配的主动技能**（`T_CHARACTER_SKILL.skill_id`）。
     *
     * 口径逐字取契约 §47.4：`status = EQUIPPED` + 技能定义 `skill_type = ACTIVE`（被动技能不可施放，
     * §40）。技能定义是否停用**本批不剔除**——契约只要求"已装配的主动技能"，
     * 执行阶段 `BattleService.requireEquippedSkill` 也只判"技能存在 + 已装配"。
     */
    public List<String> equippedActiveSkillIds(String characterId) {
        if (characterId == null) {
            return List.of();
        }
        return jdbc.query(
                "select cs.skill_id from public.t_character_skill cs"
                        + " join public.t_skill s on s.skill_id = cs.skill_id"
                        + " where cs.character_id = ? and cs.status = ? and s.skill_type = ?"
                        + " order by cs.skill_id",
                (rs, rowNum) -> rs.getString(1),
                characterId, SKILL_EQUIPPED, SKILL_TYPE_ACTIVE);
    }

    /**
     * 行动者**持有中**且可用于治疗的消耗品：`HELD` + 定义启用 + `CONSUMABLE` + `heal_amount ≥ 1`
     * （契约 §47.4 逐字）；元素 `{characterItemId, itemName}`。
     *
     * 与执行阶段 `ItemUseService.applyUse` 的物品条件同一组判据，所以列出来的每件都能用。
     */
    public List<Map<String, Object>> heldConsumableItems(String characterId) {
        if (characterId == null) {
            return List.of();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select ci.character_item_id, i.item_name from public.t_character_item ci"
                        + " join public.t_item i on i.item_id = ci.item_id"
                        + " where ci.character_id = ? and ci.status = ?"
                        + " and i.status = ? and i.item_type = ? and i.heal_amount >= 1"
                        + " order by ci.character_item_id",
                characterId, HoldStatuses.HELD, ItemStatuses.ENABLED, ItemTypes.CONSUMABLE);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("characterItemId", row.get("CHARACTER_ITEM_ID"));
            item.put("itemName", row.get("ITEM_NAME"));
            items.add(item);
        }
        return items;
    }

    // ============================================================ 视图 / 小工具

    private Map<String, Object> cellView(VisibleCell cell) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("row", cell.row());
        item.put("col", cell.col());
        item.put("terrainCode", cell.terrainCode());
        item.put("passable", cell.passable());
        return item;
    }

    private Map<String, Object> targetView(KnownTarget target) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("characterId", target.characterId());
        item.put("characterName", target.characterName());
        item.put("kind", target.kind());
        item.put("row", target.row());
        item.put("col", target.col());
        item.put("combatStatus", target.combatStatus());
        return item;
    }

    private String mapName(String mapId) {
        if (mapId == null || mapId.isBlank()) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select map_name from public.t_map where map_id = ?", mapId);
        return rows.isEmpty() ? null : stringOf(rows.get(0).get("MAP_NAME"));
    }

    private static int intColumn(ResultSet rs, String column) throws SQLException {
        return rs.getInt(column);
    }

    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int intOrDefault(Object value, int fallback) {
        Integer parsed = intOrNull(value);
        return parsed == null ? fallback : parsed;
    }

    private static Integer intOrNull(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.valueOf(String.valueOf(value).trim());
    }

    private static int intOf(Object value) {
        Integer parsed = intOrNull(value);
        return parsed == null ? 0 : parsed;
    }
}
