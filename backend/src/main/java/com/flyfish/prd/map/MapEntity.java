package com.flyfish.prd.map;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 地图。对应 {@code T_MAP}——**挂在章节上**（一个章节一张地图，唯一约束 `uq_t_map_chapter`）。
 *
 * 地图本身只存元信息 + 网格尺寸（`row_count × col_count`），**格子单独存 `T_MAP_CELL`**：
 * 一格一行，建图时一次性生成 n×m 行（见 {@link MapService#create}）。
 *
 * 两处刻意依赖数据库而不是应用代码：
 * 1. **一个章节一张图**由唯一约束 `uq_t_map_chapter` 兜底（先查后插在并发下可能双双通过）；
 * 2. 所有文本列长度以 {@code schema.sql} 为准——应用层提前校验只是为了给 40000 而不是 500。
 *
 * ⚠️ **本期不开放 `T_ATTR_VALUE`**（Q-60 已定形态、Q-67 未定语义）：地图与格子的战斗数值
 * 没有写入口，所以这里也**不映射属性表**。
 */
@Entity
@Table(name = "T_MAP")
public class MapEntity {

    @Id
    @Column(name = "MAP_ID", length = 32, nullable = false)
    private String mapId;

    @Column(name = "CHAPTER_ID", length = 32, nullable = false)
    private String chapterId;

    @Column(name = "MAP_NAME", length = MapDefaults.MAX_NAME_LENGTH, nullable = false)
    private String mapName;

    @Column(name = "ROW_COUNT", nullable = false)
    private Integer rowCount;

    @Column(name = "COL_COUNT", nullable = false)
    private Integer colCount;

    @Column(name = "MAP_TYPE", length = MapDefaults.MAX_TYPE_LENGTH, nullable = false)
    private String mapType;

    @Column(name = "EFFECT_DESC", length = MapDefaults.MAX_EFFECT_DESC_LENGTH)
    private String effectDesc;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected MapEntity() {
    }

    public String getMapId() {
        return mapId;
    }

    public void setMapId(String mapId) {
        this.mapId = mapId;
    }

    public String getChapterId() {
        return chapterId;
    }

    public void setChapterId(String chapterId) {
        this.chapterId = chapterId;
    }

    public String getMapName() {
        return mapName;
    }

    public void setMapName(String mapName) {
        this.mapName = mapName;
    }

    public Integer getRowCount() {
        return rowCount;
    }

    public void setRowCount(Integer rowCount) {
        this.rowCount = rowCount;
    }

    public Integer getColCount() {
        return colCount;
    }

    public void setColCount(Integer colCount) {
        this.colCount = colCount;
    }

    public String getMapType() {
        return mapType;
    }

    public void setMapType(String mapType) {
        this.mapType = mapType;
    }

    public String getEffectDesc() {
        return effectDesc;
    }

    public void setEffectDesc(String effectDesc) {
        this.effectDesc = effectDesc;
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
