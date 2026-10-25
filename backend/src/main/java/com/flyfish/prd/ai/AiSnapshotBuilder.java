package com.flyfish.prd.ai;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 感知快照组装（批次 39 / D28，契约 §46.2 / {@code docs/AI中心协议.md} §4）。
 *
 * **只发生成 NPC 自己能感知的信息**：以它当前所在格为中心、半径 6 格（Chebyshev 距离）内的
 * 地图格子与其它角色。玩家 OOC、隐藏数值、未揭示的地图一律不出现。
 *
 * 两处**已知的效力边界**（实现期澄清，交付时写进验证报告）：
 * - **遮挡未做逐格视线计算**：建筑内部的格子只在 NPC 自己也在建筑内时才可见，视线遮挡（墙后）不建模；
 * - **听觉未接事件流**：{@code audibleEvents} 恒为空数组——台词 / 叙述的可见性由叙事消息表的审批状态管，
 *   不在这里做「谁能听见」的推导。
 *
 * 用 JdbcTemplate 而不是新增仓库方法：只读、两张表、按坐标范围取值，写进仓库会多两个方法却更绕。
 */
@Component
public class AiSnapshotBuilder {

    /** 缺省视野半径（2026-10-18 口径）。 */
    private static final int VIEW_RADIUS = 6;

    private final JdbcTemplate jdbc;

    public AiSnapshotBuilder(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 组装感知快照。战斗内（有 mapId）给真实范围；战斗外（叙事类）只给自身数值与场景。
     */
    public Map<String, Object> snapshot(String characterId, String mapId, String actorName,
                                        String personaId, Map<String, Object> selfAttributes) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        Map<String, Object> actor = new LinkedHashMap<>();
        actor.put("characterId", characterId);
        actor.put("characterName", actorName);

        Integer row = null;
        Integer col = null;
        if (mapId != null && !mapId.isBlank()) {
            List<Map<String, Object>> positions = jdbc.queryForList(
                    "select row_no, col_no from T_CHARACTER_POSITION "
                            + "where character_id = ? and map_id = ? and status = 'ON_MAP'",
                    characterId, mapId);
            if (!positions.isEmpty()) {
                row = intOf(positions.get(0).get("ROW_NO"));
                col = intOf(positions.get(0).get("COL_NO"));
            }
        }
        actor.put("row", row);
        actor.put("col", col);
        snapshot.put("actor", actor);
        snapshot.put("visibleCells", mapId == null || row == null || col == null
                ? List.of()
                : visibleCells(mapId, row, col));
        snapshot.put("audibleEvents", List.of());
        snapshot.put("selfAttributes", selfAttributes);
        snapshot.put("knownTargets", mapId == null || row == null || col == null
                ? List.of()
                : knownTargets(mapId, row, col, characterId));
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("mapId", mapId);
        scene.put("mapName", mapName(mapId));
        scene.put("locationDesc", null);
        scene.put("timeDesc", null);
        snapshot.put("scene", scene);
        snapshot.put("personaId", personaId);
        return snapshot;
    }

    private List<Map<String, Object>> visibleCells(String mapId, int row, int col) {
        List<Map<String, Object>> cells = jdbc.queryForList(
                "select row_no, col_no, cell_type, passable from T_MAP_CELL "
                        + "where map_id = ? and status = 'ENABLED' "
                        + "and row_no between ? and ? and col_no between ? and ? "
                        + "order by row_no, col_no",
                mapId, row - VIEW_RADIUS, row + VIEW_RADIUS, col - VIEW_RADIUS, col + VIEW_RADIUS);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> cell : cells) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("row", intOf(cell.get("ROW_NO")));
            item.put("col", intOf(cell.get("COL_NO")));
            item.put("terrainCode", cell.get("CELL_TYPE"));
            item.put("passable", intOf(cell.get("PASSABLE")));
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> knownTargets(String mapId, int row, int col, String selfId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select p.character_id, p.row_no, p.col_no, c.character_name, c.character_kind "
                        + "from T_CHARACTER_POSITION p join T_CHARACTER c on c.character_id = p.character_id "
                        + "where p.map_id = ? and p.status = 'ON_MAP' and p.character_id <> ? "
                        + "and p.row_no between ? and ? and p.col_no between ? and ?",
                mapId, selfId, row - VIEW_RADIUS, row + VIEW_RADIUS, col - VIEW_RADIUS, col + VIEW_RADIUS);
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("characterId", r.get("CHARACTER_ID"));
            item.put("characterName", r.get("CHARACTER_NAME"));
            item.put("kind", r.get("CHARACTER_KIND"));
            item.put("row", intOf(r.get("ROW_NO")));
            item.put("col", intOf(r.get("COL_NO")));
            result.add(item);
        }
        return result;
    }

    private String mapName(String mapId) {
        if (mapId == null || mapId.isBlank()) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select map_name from T_MAP where map_id = ?", mapId);
        return rows.isEmpty() ? null : String.valueOf(rows.get(0).get("MAP_NAME"));
    }

    private static Integer intOf(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.valueOf(String.valueOf(value));
    }
}
