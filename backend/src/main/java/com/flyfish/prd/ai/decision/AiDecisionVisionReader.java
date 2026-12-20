package com.flyfish.prd.ai.decision;

import com.flyfish.prd.campaign.VisionService;
import com.flyfish.prd.campaignsnapshot.CampaignMirrorReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * AI 上下文的战场视野取数：当前地图、可见格、可见角色。
 *
 * <p>地图解析与行动引擎同一口径：先取行动者的有效站位地图，取不到回退当前进度章节镜像图（见
 * {@code CampaignDefaultMap} 的规则）。可见格与可见角色直接复用 {@link VisionService#actorBoardVision}
 * （阵营并集视野 + 建筑分区 + 遮挡），不在这里另写半径或视线算法。
 */
@Component
public class AiDecisionVisionReader {

    private static final String POSITION_ON_MAP = "ON_MAP";
    private static final String ACTIVE = "ACTIVE";
    private static final String ENABLED = "ENABLED";

    private final JdbcTemplate jdbc;
    private final VisionService visionService;
    private final CampaignMirrorReader mirror;

    public AiDecisionVisionReader(JdbcTemplate jdbc, VisionService visionService, CampaignMirrorReader mirror) {
        this.jdbc = jdbc;
        this.visionService = visionService;
        this.mirror = mirror;
    }

    /** 一次请求内复用的视野快照。actorRow / actorCol 为空表示行动者在解析出的地图上没有站位行。 */
    public record ActorVision(
            String mapId,
            CampaignMirrorReader.MapRef map,
            Integer actorRow,
            Integer actorCol,
            VisionService.ActorVisionResult result,
            Set<VisionService.Cell> visibleCells) {

        public boolean hasMap() {
            return map != null;
        }

        /** 合并后的当前视野是否包含该格（含行动者自己与同阵营观察者）。 */
        public boolean isCellVisible(int row, int col) {
            return visibleCells != null && visibleCells.contains(new VisionService.Cell(row, col));
        }

        /** 该格是否在行动者阵营的当前视野内。 */
        public boolean isTargetVisible(String targetCampaignCharacterId) {
            if (result == null || result.targets() == null) {
                return false;
            }
            for (VisionService.TargetVisibility target : result.targets()) {
                if (target.campaignCharacterId().equals(targetCampaignCharacterId)) {
                    return target.visible();
                }
            }
            return false;
        }
    }

    /** 当前地图解析结果（行动者站位 + 战役镜像地图）。 */
    private record ResolvedMap(CampaignMirrorReader.MapRef map, Integer actorRow, Integer actorCol) {
    }

    private record ActorPosition(String mapId, Integer rowNo, Integer colNo) {
    }

    /** 解析行动者的当前地图与阵营视野。 */
    public ActorVision visionOf(String campaignId, String campaignCharacterId) {
        ResolvedMap resolved = resolveMap(campaignId, campaignCharacterId);
        if (resolved == null) {
            return new ActorVision(null, null, null, null, null, Set.of());
        }
        CampaignMirrorReader.MapRef map = resolved.map();
        VisionService.ActorVisionResult result = visionService.actorBoardVision(
                campaignId, map.sourceMapId(), map.rowCount(), map.colCount(), campaignCharacterId);
        Set<VisionService.Cell> visible = new TreeSet<>(
                Comparator.comparingInt(VisionService.Cell::rowNo).thenComparingInt(VisionService.Cell::colNo));
        if (result != null && result.visibleRows() != null) {
            for (VisionService.MaskRow row : result.visibleRows()) {
                String mask = row.mask() == null ? "" : row.mask();
                for (int col = 0; col < mask.length(); col++) {
                    if (mask.charAt(col) == '1') {
                        visible.add(new VisionService.Cell(row.rowNo(), col));
                    }
                }
            }
        }
        return new ActorVision(map.sourceMapId(), map, resolved.actorRow(), resolved.actorCol(), result, visible);
    }

    /**
     * 地图解析：行动者在战役镜像地图上的站位（当前进度章优先、章节号大优先、来源 map_id 稳定定序）；
     * 没有可用站位时回退当前进度章节的镜像地图，行动者坐标留空。
     */
    private ResolvedMap resolveMap(String campaignId, String campaignCharacterId) {
        int currentChapterNo = currentChapterNo(campaignId);
        List<ActorPosition> positions = jdbc.query(
                "select m.source_map_id, p.row_no, p.col_no"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + " join public.t_campaign_map_snapshot m"
                        + "   on m.campaign_id = ? and m.source_map_id = p.map_id"
                        + " join public.t_campaign_scenario_snapshot s"
                        + "   on s.campaign_id = m.campaign_id and s.chapter_id = m.chapter_id"
                        + " where cc.campaign_character_id = ? and cc.campaign_id = ?"
                        + "   and p.status = ? and m.status = ? and s.status = ?"
                        + "   and s.chapter_no is not null and s.chapter_no <= ?"
                        + " order by case when s.chapter_no = ? then 0 else 1 end, s.chapter_no desc, m.source_map_id",
                (rs, rowNum) -> new ActorPosition(rs.getString("source_map_id"),
                        rs.getObject("row_no", Integer.class), rs.getObject("col_no", Integer.class)),
                campaignId, campaignCharacterId, campaignId, POSITION_ON_MAP, ENABLED, ENABLED,
                currentChapterNo, currentChapterNo);
        for (ActorPosition position : positions) {
            CampaignMirrorReader.MapRef map = mirror.mapOfSourceMap(campaignId, position.mapId());
            if (map != null) {
                return new ResolvedMap(map, position.rowNo(), position.colNo());
            }
        }
        CampaignMirrorReader.MapRef fallback = mirror.mapOfChapterNo(campaignId, currentChapterNo);
        return fallback == null ? null : new ResolvedMap(fallback, null, null);
    }

    private int currentChapterNo(String campaignId) {
        List<Integer> rows = jdbc.query(
                "select current_chapter_no from public.t_campaign where campaign_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), campaignId);
        if (rows.isEmpty()) {
            return 1;
        }
        Integer value = rows.get(0);
        return value == null ? 1 : value;
    }

    /** 当前可见格 → 协议 §5.2 visionCells（按行、列升序，地形取战役镜像格）。 */
    public List<AiDecisionContext.VisionCell> visionCells(ActorVision vision) {
        if (vision == null || vision.map() == null || vision.visibleCells().isEmpty()) {
            return List.of();
        }
        Map<Long, CampaignMirrorReader.Cell> cells = new HashMap<>();
        for (CampaignMirrorReader.Cell cell : mirror.cells(vision.map().mapSnapshotId())) {
            cells.put(key(cell.rowNo(), cell.colNo()), cell);
        }
        List<AiDecisionContext.VisionCell> result = new ArrayList<>();
        for (VisionService.Cell visible : vision.visibleCells()) {
            CampaignMirrorReader.Cell cell = cells.get(key(visible.rowNo(), visible.colNo()));
            result.add(new AiDecisionContext.VisionCell(
                    visible.rowNo(), visible.colNo(),
                    cell == null ? null : cell.cellType(),
                    cell != null && cell.passable() != null && cell.passable() == 1));
        }
        return List.copyOf(result);
    }

    /** 当前可见的其他战役角色（不含行动者自己；名字取战役镜像优先）。 */
    public List<AiDecisionContext.VisibleCharacter> visibleCharacters(String campaignId, String actorCampaignCharacterId,
                                                                     ActorVision vision) {
        if (vision == null || vision.map() == null || vision.result() == null) {
            return List.of();
        }
        Map<String, Boolean> visibility = new LinkedHashMap<>();
        if (vision.result().targets() != null) {
            for (VisionService.TargetVisibility target : vision.result().targets()) {
                visibility.put(target.campaignCharacterId(), target.visible());
            }
        }
        List<AiDecisionContext.VisibleCharacter> result = new ArrayList<>();
        jdbc.query(
                "select cc.campaign_character_id, c.character_kind, p.row_no, p.col_no,"
                        + " s.character_name as snapshot_name, c.character_name as actual_name"
                        + " from public.t_campaign_character cc"
                        + " join public.t_character c on c.character_id = cc.character_id"
                        + " join public.t_character_position p on p.character_id = cc.character_id"
                        + "   and p.map_id = ? and p.status = ?"
                        + " left join public.t_campaign_character_snapshot s"
                        + "   on s.campaign_character_id = cc.campaign_character_id and s.status = ?"
                        + " where cc.campaign_id = ? and cc.status = ?"
                        + " order by p.row_no, p.col_no, cc.campaign_character_id",
                rs -> {
                    String id = rs.getString("campaign_character_id");
                    if (id == null || id.equals(actorCampaignCharacterId) || !Boolean.TRUE.equals(visibility.get(id))) {
                        return;
                    }
                    String name = rs.getString("snapshot_name");
                    if (name == null || name.isBlank()) {
                        name = rs.getString("actual_name");
                    }
                    result.add(new AiDecisionContext.VisibleCharacter(
                            id, name == null || name.isBlank() ? "未知角色" : name,
                            rs.getString("character_kind"), rs.getInt("row_no"), rs.getInt("col_no")));
                },
                vision.mapId(), POSITION_ON_MAP, ENABLED, campaignId, ACTIVE);
        return List.copyOf(result);
    }

    private static long key(int row, int col) {
        return ((long) row << 32) ^ (col & 0xffffffffL);
    }
}
