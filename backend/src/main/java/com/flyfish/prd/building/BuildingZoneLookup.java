package com.flyfish.prd.building;

import com.flyfish.prd.campaignsnapshot.CampaignMirrorReader;
import com.flyfish.prd.map.MapCellTypes;
import org.springframework.stereotype.Component;

/**
 * 「这一格属于哪一栋**完好**落位」的唯一判定（D150 收口，口径来自 D149 / 契约 §122）。
 *
 * <p>为什么把它从 {@code BattleService} 里搬出来：同一个判定现在有两处调用方——
 * 战斗 / 战役层的建筑交互范围（{@code 40949}）与**对话的听觉规则**
 * （{@code CampaignDialogueService}：同处一个建筑才听得见）。
 * 两份 SQL 迟早会改岔（而且改的人不会知道另一份在哪），所以判定只留这一份。
 *
 * <p><b>（批次 159 / 契约 §149.3）只读战役镜像</b>：判定材料 = 本战役镜像地图的**生效地形格**
 * （{@code T_CAMPAIGN_MAP_CELL_SNAPSHOT}）——{@code map_building_id} / {@code is_entrance} /
 * {@code cell_type} 都是镜像时刻的落位物化值，实际地图 / 建筑被删除后判定照常成立。
 * 调用方必须给 {@code campaignId}（战役上下文里只有它能定位镜像行）。
 *
 * <p><b>「完好落位」逐字口径</b>（与 {@code 40909} 的「建筑格」、战役快照的 {@code ruin_flag} 同源）：
 * <ul>
 *   <li>格子来自**生效落位**（完好 ∪ 已摧毁；撤下 {@code REMOVED} 不镜像，天然不出现）；</li>
 *   <li>且这一格的 {@code cell_type} 不是 {@code RUINS}——整栋被打成废墟后格子全部是废墟，
 *       **废墟格不再是建筑格**（契约 §12.3）。</li>
 * </ul>
 *
 * <p>脏数据下一格可能落两栋生效落位：镜像建表时逐格只会有一行落位覆盖（后写覆盖同坐标），
 * 所以这里不需要旧的 {@code order by created_at} 兜底。
 */
@Component
public class BuildingZoneLookup {

    /** 一格所属的完好落位：{@code entrance} = 这一格是不是该落位的出入口格。 */
    public record Zone(String mapBuildingId, boolean entrance) {
    }

    private final CampaignMirrorReader mirror;

    public BuildingZoneLookup(CampaignMirrorReader mirror) {
        this.mirror = mirror;
    }

    /**
     * 这一格属于哪一栋完好落位；{@code campaignId} / {@code mapId} 为空、图不在本战役、
     * 或不在任何建筑内 → {@code null}。
     *
     * <p>{@code is_entrance} 列可能为 {@code NULL}（历史行），按 {@code 0}（非入口）读——
     * 与 {@code BattleService} 里 {@code nz} 的「数值空值按 0」同一条口径。
     *
     * @param campaignId 本战役（镜像行按战役隔离）
     * @param mapId      来源地图 id（位置行 / 对外 {@code /board.mapId} 用的那个）
     */
    public Zone zoneAt(String campaignId, String mapId, int rowNo, int colNo) {
        if (campaignId == null || mapId == null || mapId.isBlank()) {
            return null;
        }
        CampaignMirrorReader.MapRef map = mirror.mapOfSourceMap(campaignId, mapId);
        if (map == null) {
            return null;
        }
        CampaignMirrorReader.Cell cell = mirror.cellAt(map.mapSnapshotId(), rowNo, colNo);
        if (cell == null || cell.sourceMapBuildingId() == null
                || MapCellTypes.RUINS.equals(cell.cellType())) {
            return null;
        }
        return new Zone(cell.sourceMapBuildingId(),
                cell.isEntrance() != null && cell.isEntrance() == 1);
    }
}
