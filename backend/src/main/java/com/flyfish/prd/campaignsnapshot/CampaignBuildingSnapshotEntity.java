package com.flyfish.prd.campaignsnapshot;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役建筑镜像。对应 {@code T_CAMPAIGN_BUILDING_SNAPSHOT}（契约 §149.2 / 业务规则 §90 R1，批次 159）。
 *
 * ## 一行 = 「某个战役的某张镜像地图上，一栋生效落位对应的建筑定义」
 *
 * - **随地图镜像一起复制**：{@link CampaignSnapshotManager#materializeMapIfNeeded} 写地图快照与格子快照后，
 *   按该图**生效落位**（{@code INTACT} / {@code DESTROYED}，{@code REMOVED} 不镜像）join
 *   {@code T_BUILDING} 取名称 / 说明 / 可摧毁，逐条插入本表；{@code map_snapshot_id} 指本次地图快照。
 * - **之后实际建筑怎么删改都不进战役**：镜像幂等（唯一键
 *   {@code uq_t_campaign_building_snapshot (campaign_id, source_map_building_id)} 命中即跳过，
 *   不刷新既有行）；战役读口只读本表（名称 / 说明 / 可摧毁），建筑形状与物化格在地图格快照里。
 * - {@code source_map_building_id} / {@code building_id} **只作溯源**，运行时读本表不回查
 *   {@code T_MAP_BUILDING} / {@code T_BUILDING}（业务规则 §90 R2）。
 * - {@code reserve_1/2/3} 刻意不映射（与包内其余快照实体同一条纪律）。
 */
@Entity
@Table(name = "T_CAMPAIGN_BUILDING_SNAPSHOT")
public class CampaignBuildingSnapshotEntity {

    @Id
    @Column(name = "CAMPAIGN_BUILDING_SNAPSHOT_ID", length = 32, nullable = false)
    private String campaignBuildingSnapshotId;

    /** 所属战役。镜像行**按战役隔离**：同一栋建筑在不同战役里是两份副本。 */
    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    /** 所属地图快照（{@code T_CAMPAIGN_MAP_SNAPSHOT.map_snapshot_id}）。 */
    @Column(name = "MAP_SNAPSHOT_ID", length = 32)
    private String mapSnapshotId;

    /** 来源落位（{@code T_MAP_BUILDING.map_building_id}；只作溯源）。 */
    @Column(name = "SOURCE_MAP_BUILDING_ID", length = 32)
    private String sourceMapBuildingId;

    /** 来源建筑（{@code T_BUILDING.building_id}；只作溯源）。 */
    @Column(name = "BUILDING_ID", length = 32)
    private String buildingId;

    @Column(name = "BUILDING_NAME", length = 200)
    private String buildingName;

    @Column(name = "BUILDING_DESC", length = 2000)
    private String buildingDesc;

    /** 镜像时是否可被摧毁：0 不可摧毁 / 1 可摧毁。 */
    @Column(name = "DESTRUCTIBLE")
    private Integer destructible;

    /** 镜像行状态（字典 ENABLE_STATUS；建战役时写 {@code ENABLED}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    /** JPA 需要无参构造；业务侧请用 {@link #create}。 */
    protected CampaignBuildingSnapshotEntity() {
    }

    private CampaignBuildingSnapshotEntity(String campaignBuildingSnapshotId, String campaignId,
                                           String mapSnapshotId, String sourceMapBuildingId,
                                           String buildingId, String buildingName, String buildingDesc,
                                           Integer destructible, LocalDateTime now) {
        this.campaignBuildingSnapshotId = campaignBuildingSnapshotId;
        this.campaignId = campaignId;
        this.mapSnapshotId = mapSnapshotId;
        this.sourceMapBuildingId = sourceMapBuildingId;
        this.buildingId = buildingId;
        this.buildingName = buildingName;
        this.buildingDesc = buildingDesc;
        this.destructible = destructible;
        this.status = "ENABLED";
        this.createdAt = now;
        this.updatedAt = now;
    }

    /**
     * 新建一行的唯一出口（镜像行创建后**不更新**，所以没有 set 业务字段的入口）。
     *
     * <p>{@code campaignSnapshotManager} 的写入口目前走 jdbc（与地图 / 格子快照同一形制）；
     * 本工厂供后续需要走 JPA 的调用方使用，并保证「初始状态 = 启用」这条口径只有一处。
     */
    public static CampaignBuildingSnapshotEntity create(String campaignBuildingSnapshotId,
                                                        String campaignId, String mapSnapshotId,
                                                        String sourceMapBuildingId, String buildingId,
                                                        String buildingName, String buildingDesc,
                                                        Integer destructible, LocalDateTime now) {
        return new CampaignBuildingSnapshotEntity(campaignBuildingSnapshotId, campaignId, mapSnapshotId,
                sourceMapBuildingId, buildingId, buildingName, buildingDesc, destructible, now);
    }

    public String getCampaignBuildingSnapshotId() {
        return campaignBuildingSnapshotId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public String getMapSnapshotId() {
        return mapSnapshotId;
    }

    public String getSourceMapBuildingId() {
        return sourceMapBuildingId;
    }

    public String getBuildingId() {
        return buildingId;
    }

    public String getBuildingName() {
        return buildingName;
    }

    public String getBuildingDesc() {
        return buildingDesc;
    }

    public Integer getDestructible() {
        return destructible;
    }

    public String getStatus() {
        return status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
