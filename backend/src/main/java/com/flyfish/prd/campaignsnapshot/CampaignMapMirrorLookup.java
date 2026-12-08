package com.flyfish.prd.campaignsnapshot;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 「这张实际地图是否已被任一战役镜像」的只读判定（契约 §149.4 / 业务规则 §90 R3，批次 159）。
 *
 * <p>删除地图时 {@code MapService#deleteMap} 要按这个判定分流：命中 → 图上角色位置行**保持原样**
 * （战役继续可玩）；未命中 → 维持批次 158 的离场清理。
 *
 * <p>做成包内只读组件而不是给 {@code MapService} 注入 {@code CampaignSnapshotManager}
 * （那个类还承担数值双轨写入，非删除地图所需）：本组件只依赖 {@code JdbcTemplate}，
 * 不依赖任何业务 bean，因此 map → campaignsnapshot 这条边不会与既有
 * campaignsnapshot → map 的方向组成 Spring bean 环。
 *
 * <p>表知识的唯一出口仍在地图快照写入处（{@link CampaignSnapshotManager#materializeMapIfNeeded}）；
 * 这里只做一次存在性查询，不复制任何镜像行为。
 */
@Component
public class CampaignMapMirrorLookup {

    private final JdbcTemplate jdbc;

    public CampaignMapMirrorLookup(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 这张来源地图是否被任一战役镜像（命中 {@code T_CAMPAIGN_MAP_SNAPSHOT.source_map_id}）。
     *
     * @param mapId 实际地图 id；{@code null} 按未命中处理（调用方已先判过归属，不会传空）
     */
    public boolean isMapMirrored(String mapId) {
        if (mapId == null) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "select count(*) from public.t_campaign_map_snapshot where source_map_id = ?",
                Integer.class, mapId);
        return count != null && count > 0;
    }
}
