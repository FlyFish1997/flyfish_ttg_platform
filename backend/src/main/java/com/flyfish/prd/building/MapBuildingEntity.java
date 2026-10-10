package com.flyfish.prd.building;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 建筑落位。对应 {@code T_MAP_BUILDING}——某个建筑摆到某张地图上的**一次**摆放。
 *
 * 落位行只记「哪个建筑、摆在哪、什么状态」；真正占格子的是
 * {@link MapBuildingCellEntity}（落位那一刻逐格物化出来的绝对坐标格子）。
 *
 * 状态单向：{@code INTACT → DESTROYED / REMOVED}，两个终态都回不去（40902）。
 */
@Entity
@Table(name = "T_MAP_BUILDING")
public class MapBuildingEntity {

    @Id
    @Column(name = "MAP_BUILDING_ID", length = 32, nullable = false)
    private String mapBuildingId;

    @Column(name = "MAP_ID", length = 32, nullable = false)
    private String mapId;

    /** 摆的是哪个建筑。只是引用，不做外键（约定 7）。 */
    @Column(name = "BUILDING_ID", length = 32, nullable = false)
    private String buildingId;

    @Column(name = "ORIGIN_ROW")
    private Integer originRow;

    @Column(name = "ORIGIN_COL")
    private Integer originCol;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected MapBuildingEntity() {
    }

    public String getMapBuildingId() {
        return mapBuildingId;
    }

    public void setMapBuildingId(String mapBuildingId) {
        this.mapBuildingId = mapBuildingId;
    }

    public String getMapId() {
        return mapId;
    }

    public void setMapId(String mapId) {
        this.mapId = mapId;
    }

    public String getBuildingId() {
        return buildingId;
    }

    public void setBuildingId(String buildingId) {
        this.buildingId = buildingId;
    }

    public Integer getOriginRow() {
        return originRow;
    }

    public void setOriginRow(Integer originRow) {
        this.originRow = originRow;
    }

    public Integer getOriginCol() {
        return originCol;
    }

    public void setOriginCol(Integer originCol) {
        this.originCol = originCol;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
