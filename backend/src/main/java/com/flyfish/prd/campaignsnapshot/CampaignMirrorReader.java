package com.flyfish.prd.campaignsnapshot;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * **战役上下文的镜像只读口**（契约 §149.3 / 业务规则 §90 R2，批次 159）。
 *
 * <p>把「战役里的一切都读快照表」收成一份 SQL：剧本名 / 章节 / 地图 / 格子 / 建筑全部从
 * {@code T_CAMPAIGN_SCENARIO_SNAPSHOT} / {@code T_CAMPAIGN_MAP_SNAPSHOT} /
 * {@code T_CAMPAIGN_MAP_CELL_SNAPSHOT} / {@code T_CAMPAIGN_BUILDING_SNAPSHOT} 读，
 * **不回查** {@code T_SCENARIO} / {@code T_CHAPTER} / {@code T_MAP} / {@code T_MAP_CELL} /
 * {@code T_MAP_BUILDING} / {@code T_BUILDING}。
 *
 * <p>为什么单独一个组件：桌面 / 默认地图 / 战役层动作 / 视野 / 移动 / 建筑分区 / 增减益 / AI 快照
 * 九个读口都要同一份「镜像 → 视图」映射；各写一份 SQL 迟早漂移，而本批的口径恰恰是
 * 「实际物删除后战役照常可读」——漂移的代价不是显示错，是整张桌面打不开。
 *
 * <p>写入口仍只在 {@link CampaignSnapshotManager}（镜像的建与判的唯一写入口）；本类只读，
 * 不缓存、不判权限、不做业务校验。
 *
 * <p>对外 id 语义（契约 §149.3 收口）：
 * <ul>
 *   <li>{@link MapRef#sourceMapId()} = **来源地图 id**——位置行仍按它匹配，前端契约不变；</li>
 *   <li>{@link MapRef#mapSnapshotId()} = 快照内部 id，格子 / 建筑按它读；</li>
 *   <li>格子 / 建筑的 {@code mapCellId} / {@code mapBuildingId} 仍是**来源 id**（增减益实例、
 *       位置行的 {@code map_building_id} 都按来源 id 存）。</li>
 * </ul>
 */
@Component
public class CampaignMirrorReader {

    /** 镜像行 / 章节行的「启用」状态（字典 ENABLE_STATUS 的同一码值，不作为运行时依赖）。 */
    private static final String ENABLED = "ENABLED";

    private final JdbcTemplate jdbc;

    public CampaignMirrorReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==================== 剧本 / 章节 ====================

    /** 一章的镜像（对外 {@code chapterId} = 来源章节 id）。 */
    public record Chapter(String chapterId, Integer chapterNo, String chapterName) {
    }

    /** 本战役**章节镜像行**（{@code chapter_id} 非空、启用），按 {@code chapter_no} 升序。 */
    public List<Chapter> chapters(String campaignId) {
        if (campaignId == null) {
            return List.of();
        }
        return jdbc.query(
                "select chapter_id, chapter_no, chapter_name from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id is not null and status = ?"
                        + " order by chapter_no, chapter_id",
                (rs, rowNum) -> new Chapter(rs.getString("chapter_id"),
                        rs.getObject("chapter_no", Integer.class), rs.getString("chapter_name")),
                campaignId, ENABLED);
    }

    /** 本战役第 {@code chapterNo} 章的镜像行；没有这一章 → {@code null}。 */
    public Chapter chapterOf(String campaignId, Integer chapterNo) {
        if (campaignId == null || chapterNo == null) {
            return null;
        }
        List<Chapter> rows = jdbc.query(
                "select chapter_id, chapter_no, chapter_name from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id is not null and status = ?"
                        + " and chapter_no = ?",
                (rs, rowNum) -> new Chapter(rs.getString("chapter_id"),
                        rs.getObject("chapter_no", Integer.class), rs.getString("chapter_name")),
                campaignId, ENABLED, chapterNo);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 按来源章节 id 取本战役的章节镜像行；不属于本战役 → {@code null}。 */
    public Chapter chapterOfId(String campaignId, String chapterId) {
        if (campaignId == null || chapterId == null) {
            return null;
        }
        List<Chapter> rows = jdbc.query(
                "select chapter_id, chapter_no, chapter_name from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id = ? and status = ?",
                (rs, rowNum) -> new Chapter(rs.getString("chapter_id"),
                        rs.getObject("chapter_no", Integer.class), rs.getString("chapter_name")),
                campaignId, chapterId, ENABLED);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 本战役剧本级镜像行的剧本名；没有剧本镜像行 → {@code null}。 */
    public String scenarioName(String campaignId) {
        if (campaignId == null) {
            return null;
        }
        List<String> names = jdbc.queryForList(
                "select scenario_name from public.t_campaign_scenario_snapshot"
                        + " where campaign_id = ? and chapter_id is null",
                String.class, campaignId);
        return names.isEmpty() ? null : names.get(0);
    }

    /**
     * 批量取「战役 id → 剧本镜像名」（列表 / 详情用，不 N+1）。
     *
     * <p>历史战役若没有剧本镜像行（批次 75 之前建的老数据）→ 该战役不在结果里，调用方按
     * {@code null} 展示；**不回查实际剧本**（业务规则 §90 R2：战役上下文不回查实际物）。
     */
    public Map<String, String> scenarioNamesOfCampaigns(Collection<String> campaignIds) {
        Map<String, String> names = new HashMap<>();
        if (campaignIds == null || campaignIds.isEmpty()) {
            return names;
        }
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(campaignIds));
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        jdbc.query("select campaign_id, scenario_name from public.t_campaign_scenario_snapshot"
                        + " where chapter_id is null and campaign_id in (" + placeholders + ")",
                rs -> {
                    names.put(rs.getString("campaign_id"), rs.getString("scenario_name"));
                }, ids.toArray());
        return names;
    }

    /**
     * 批量取「来源章节 id → 章节镜像名」（场次进度章节名用）。
     *
     * <p>只按章节镜像行查：同一章节只可能属于一个战役剧本，但**不同战役**可以有各自的副本；
     * 同一 {@code chapter_id} 的多份副本名称在冻结后互不影响——场次只会属于其中一个战役，
     * 调用方拿第一条即可（名称一致是常态，不一致时也以镜像为准）。
     */
    public Map<String, String> chapterNamesOfIds(Collection<String> chapterIds) {
        Map<String, String> names = new HashMap<>();
        if (chapterIds == null || chapterIds.isEmpty()) {
            return names;
        }
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(chapterIds));
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        jdbc.query("select chapter_id, chapter_name from public.t_campaign_scenario_snapshot"
                        + " where chapter_id in (" + placeholders + ")",
                rs -> {
                    names.putIfAbsent(rs.getString("chapter_id"), rs.getString("chapter_name"));
                }, ids.toArray());
        return names;
    }

    // ==================== 地图 ====================

    /**
     * 一张地图的镜像。
     *
     * @param mapSnapshotId 快照内部 id（格子 / 建筑按它读）
     * @param sourceMapId   来源地图 id（对外 {@code mapId}，位置行按它匹配）
     * @param chapterNo     来源章节在本战役镜像里的序号（join 不到时为 {@code null}）
     */
    public record MapRef(String mapSnapshotId, String sourceMapId, String chapterId,
                         Integer chapterNo, String mapName, int rowCount, int colCount,
                         String mapType) {
    }

    /** 本战役全部启用地图镜像（按章节号升序；join 不到章节号的行排最后）。 */
    public List<MapRef> maps(String campaignId) {
        if (campaignId == null) {
            return List.of();
        }
        return jdbc.query(
                "select m.map_snapshot_id, m.source_map_id, m.chapter_id, m.map_name,"
                        + " m.row_count, m.col_count, m.map_type, s.chapter_no"
                        + " from public.t_campaign_map_snapshot m"
                        + " left join public.t_campaign_scenario_snapshot s"
                        + "   on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + " where m.campaign_id = ? and m.status = ?"
                        + " order by case when s.chapter_no is null then 1 else 0 end, s.chapter_no, m.source_map_id",
                (rs, rowNum) -> new MapRef(
                        rs.getString("map_snapshot_id"), rs.getString("source_map_id"),
                        rs.getString("chapter_id"), rs.getObject("chapter_no", Integer.class),
                        rs.getString("map_name"),
                        rs.getObject("row_count", Integer.class) == null ? 0 : rs.getInt("row_count"),
                        rs.getObject("col_count", Integer.class) == null ? 0 : rs.getInt("col_count"),
                        rs.getString("map_type")),
                campaignId, ENABLED);
    }

    /** 本战役某章节（来源章节 id）的地图镜像；该章没有图 → {@code null}。 */
    public MapRef mapOfChapter(String campaignId, String chapterId) {
        if (campaignId == null || chapterId == null) {
            return null;
        }
        List<MapRef> rows = jdbc.query(
                "select m.map_snapshot_id, m.source_map_id, m.chapter_id, m.map_name,"
                        + " m.row_count, m.col_count, m.map_type, s.chapter_no"
                        + " from public.t_campaign_map_snapshot m"
                        + " left join public.t_campaign_scenario_snapshot s"
                        + "   on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + " where m.campaign_id = ? and m.chapter_id = ? and m.status = ?",
                MAP_ROW_MAPPER,
                campaignId, chapterId, ENABLED);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 本战役第 {@code chapterNo} 章的地图镜像；该章没有图 / 不属于本战役 → {@code null}。 */
    public MapRef mapOfChapterNo(String campaignId, Integer chapterNo) {
        if (campaignId == null || chapterNo == null) {
            return null;
        }
        List<MapRef> rows = jdbc.query(
                "select m.map_snapshot_id, m.source_map_id, m.chapter_id, m.map_name,"
                        + " m.row_count, m.col_count, m.map_type, s.chapter_no"
                        + " from public.t_campaign_map_snapshot m"
                        + " join public.t_campaign_scenario_snapshot s"
                        + "   on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + " where m.campaign_id = ? and s.chapter_no = ?"
                        + "   and m.status = ? and s.status = ?",
                MAP_ROW_MAPPER,
                campaignId, chapterNo, ENABLED, ENABLED);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 按**来源地图 id** 取本战役的地图镜像（位置行 → 镜像地图的唯一桥梁）。 */
    public MapRef mapOfSourceMap(String campaignId, String sourceMapId) {
        if (campaignId == null || sourceMapId == null) {
            return null;
        }
        List<MapRef> rows = jdbc.query(
                "select m.map_snapshot_id, m.source_map_id, m.chapter_id, m.map_name,"
                        + " m.row_count, m.col_count, m.map_type, s.chapter_no"
                        + " from public.t_campaign_map_snapshot m"
                        + " left join public.t_campaign_scenario_snapshot s"
                        + "   on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + " where m.campaign_id = ? and m.source_map_id = ? and m.status = ?",
                MAP_ROW_MAPPER,
                campaignId, sourceMapId, ENABLED);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 地图镜像行的 RowMapper（三处查询共用，避免列清单写三份）。 */
    private static final org.springframework.jdbc.core.RowMapper<MapRef> MAP_ROW_MAPPER = (rs, rowNum) ->
            new MapRef(
                    rs.getString("map_snapshot_id"), rs.getString("source_map_id"),
                    rs.getString("chapter_id"), rs.getObject("chapter_no", Integer.class),
                    rs.getString("map_name"),
                    rs.getObject("row_count", Integer.class) == null ? 0 : rs.getInt("row_count"),
                    rs.getObject("col_count", Integer.class) == null ? 0 : rs.getInt("col_count"),
                    rs.getString("map_type"));

    // ==================== 格子 ====================

    /**
     * 一格**生效地形**（落位物化格已覆盖：{@code cellType / passable / moveCost} 就是这一格的实际值）。
     *
     * @param sourceMapCellId       来源地图格 id（增减益实例的 {@code target_id} 按它存）
     * @param sourceMapBuildingId   来源落位 id（空 = 不是落位物化格）
     * @param sourceMapBuildingCellId 来源落位格 id（空 = 不是落位物化格；格子加成按它读
     *                              {@code T_ATTR_VALUE} 的 {@code owner_type = MAP_BUILDING_CELL}）
     */
    public record Cell(String sourceMapCellId, int rowNo, int colNo, String cellType,
                       Integer passable, Integer moveCost, Integer isEntrance,
                       String sourceMapBuildingId, String sourceMapBuildingCellId, Integer ruinFlag) {
    }

    /** 一张镜像地图的全部格子（按行列升序）。 */
    public List<Cell> cells(String mapSnapshotId) {
        if (mapSnapshotId == null) {
            return List.of();
        }
        return jdbc.query(
                "select source_map_cell_id, row_no, col_no, cell_type, passable, move_cost,"
                        + " is_entrance, map_building_id, source_map_building_cell_id, ruin_flag"
                        + " from public.t_campaign_map_cell_snapshot"
                        + " where map_snapshot_id = ? order by row_no, col_no",
                (rs, rowNum) -> new Cell(
                        rs.getString("source_map_cell_id"),
                        rs.getInt("row_no"), rs.getInt("col_no"),
                        rs.getString("cell_type"),
                        rs.getObject("passable", Integer.class),
                        rs.getObject("move_cost", Integer.class),
                        rs.getObject("is_entrance", Integer.class),
                        rs.getString("map_building_id"),
                        rs.getString("source_map_building_cell_id"),
                        rs.getObject("ruin_flag", Integer.class)),
                mapSnapshotId);
    }

    /** 镜像地图上某一格（不存在 → {@code null}）。 */
    public Cell cellAt(String mapSnapshotId, int rowNo, int colNo) {
        if (mapSnapshotId == null) {
            return null;
        }
        List<Cell> rows = jdbc.query(
                "select source_map_cell_id, row_no, col_no, cell_type, passable, move_cost,"
                        + " is_entrance, map_building_id, source_map_building_cell_id, ruin_flag"
                        + " from public.t_campaign_map_cell_snapshot"
                        + " where map_snapshot_id = ? and row_no = ? and col_no = ?",
                (rs, rowNum) -> new Cell(
                        rs.getString("source_map_cell_id"),
                        rs.getInt("row_no"), rs.getInt("col_no"),
                        rs.getString("cell_type"),
                        rs.getObject("passable", Integer.class),
                        rs.getObject("move_cost", Integer.class),
                        rs.getObject("is_entrance", Integer.class),
                        rs.getString("map_building_id"),
                        rs.getString("source_map_building_cell_id"),
                        rs.getObject("ruin_flag", Integer.class)),
                mapSnapshotId, rowNo, colNo);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 一张镜像地图上属于某栋建筑（来源落位 id）的全部物化格（按行列升序）。 */
    public List<Cell> buildingCells(String mapSnapshotId, String sourceMapBuildingId) {
        if (mapSnapshotId == null || sourceMapBuildingId == null) {
            return List.of();
        }
        return jdbc.query(
                "select source_map_cell_id, row_no, col_no, cell_type, passable, move_cost,"
                        + " is_entrance, map_building_id, source_map_building_cell_id, ruin_flag"
                        + " from public.t_campaign_map_cell_snapshot"
                        + " where map_snapshot_id = ? and map_building_id = ?"
                        + " order by row_no, col_no",
                (rs, rowNum) -> new Cell(
                        rs.getString("source_map_cell_id"),
                        rs.getInt("row_no"), rs.getInt("col_no"),
                        rs.getString("cell_type"),
                        rs.getObject("passable", Integer.class),
                        rs.getObject("move_cost", Integer.class),
                        rs.getObject("is_entrance", Integer.class),
                        rs.getString("map_building_id"),
                        rs.getString("source_map_building_cell_id"),
                        rs.getObject("ruin_flag", Integer.class)),
                mapSnapshotId, sourceMapBuildingId);
    }

    // ==================== 建筑 ====================

    /**
     * 一栋落位镜像。
     *
     * <p>{@code status} 是**派生的显示状态**：镜像表只记「镜像行启用」（不区分落位生命周期），
     * 而整栋摧毁会把该落位**全部格子**改成 {@code RUINS}（{@code MapBuildingService#destroy}）——
     * 所以「全部物化格都是废墟 → DESTROYED，否则 INTACT」与冻结时的真实状态一致；
     * 逐格废墟（部分格 RUINS）仍是 INTACT。前端契约（{@code MAP_BUILDING_STATUS}）形状不变。
     */
    public record Building(String sourceMapBuildingId, String buildingName, String status) {
    }

    /** 一张镜像地图上的全部落位镜像（名称 / 状态），按镜像时刻与来源 id 稳定排序。 */
    public List<Building> buildings(String campaignId, String mapSnapshotId) {
        if (campaignId == null || mapSnapshotId == null) {
            return List.of();
        }
        return jdbc.query(
                "select bs.source_map_building_id, bs.building_name,"
                        + " case when exists (select 1 from public.t_campaign_map_cell_snapshot cs"
                        + "                   where cs.map_snapshot_id = bs.map_snapshot_id"
                        + "                     and cs.map_building_id = bs.source_map_building_id"
                        + "                     and (cs.ruin_flag is null or cs.ruin_flag = 0))"
                        + "      then 'INTACT' else 'DESTROYED' end as live_status"
                        + " from public.t_campaign_building_snapshot bs"
                        + " where bs.campaign_id = ? and bs.map_snapshot_id = ? and bs.status = ?"
                        + " order by bs.created_at, bs.source_map_building_id",
                (rs, rowNum) -> new Building(
                        rs.getString("source_map_building_id"), rs.getString("building_name"),
                        rs.getString("live_status")),
                campaignId, mapSnapshotId, ENABLED);
    }
}
