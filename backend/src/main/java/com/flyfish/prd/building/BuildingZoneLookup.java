package com.flyfish.prd.building;

import com.flyfish.prd.map.MapCellTypes;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 「这一格属于哪一栋**完好**落位」的唯一判定（D150 收口，口径来自 D149 / 契约 §122）。
 *
 * <p>为什么把它从 {@code BattleService} 里搬出来：同一个判定现在有两处调用方——
 * 战斗 / 战役层的建筑交互范围（{@code 40949}）与**对话的听觉规则**
 * （{@code CampaignDialogueService}：同处一个建筑才听得见）。
 * 两份 SQL 迟早会改岔（而且改的人不会知道另一份在哪），所以判定只留这一份。
 *
 * <p><b>「完好落位」逐字口径</b>（与 {@code 40909} 的「建筑格」、战役快照的 {@code ruin_flag} 同源）：
 * <ul>
 *   <li>落位行状态 {@code INTACT}——{@code DESTROYED} / {@code REMOVED} 都不算（撤下就不占了）；</li>
 *   <li>且这一格的 {@code cell_type} 不是 {@code RUINS}——整栋被打成废墟后，
 *       落位行可能仍是 {@code INTACT}，但**废墟格不再是建筑格**（契约 §12.3）。</li>
 * </ul>
 *
 * <p>一格同时落在两栋完好落位上（脏数据 / 重叠落位）时按 {@code created_at, map_building_id}
 * 取第一条——与迁移前的实现逐字一致，不在这里另立新口径。
 */
@Component
public class BuildingZoneLookup {

    /** 一格所属的完好落位：{@code entrance} = 这一格是不是该落位的出入口格。 */
    public record Zone(String mapBuildingId, boolean entrance) {
    }

    private final JdbcTemplate jdbc;

    public BuildingZoneLookup(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 这一格属于哪一栋完好落位；{@code mapId} 为空或不在任何建筑内 → {@code null}。
     *
     * <p>{@code is_entrance} 列可能为 {@code NULL}（历史行），按 {@code 0}（非入口）读——
     * 与 {@code BattleService} 里 {@code nz} 的「数值空值按 0」同一条口径。
     */
    public Zone zoneAt(String mapId, int rowNo, int colNo) {
        if (mapId == null || mapId.isBlank()) {
            return null;
        }
        List<Zone> rows = jdbc.query(
                "select b.map_building_id, c.is_entrance from public.t_map_building b"
                        + " join public.t_map_building_cell c on c.map_building_id = b.map_building_id"
                        + " where b.map_id = ? and b.status = ? and c.row_no = ? and c.col_no = ?"
                        + "   and (c.cell_type is null or c.cell_type <> ?)"
                        + " order by b.created_at, b.map_building_id",
                (rs, i) -> new Zone(rs.getString("map_building_id"), rs.getInt("is_entrance") == 1),
                mapId, MapBuildingStatuses.INTACT, rowNo, colNo, MapCellTypes.RUINS);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
