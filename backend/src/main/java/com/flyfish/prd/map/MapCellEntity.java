package com.flyfish.prd.map;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 地图格子。对应 {@code T_MAP_CELL}——**一格一行**，指落位建筑之前的地形。
 *
 * 建图时一次性生成 n×m 行，默认值见 {@link MapDefaults}（`GRASS / passable=1 / move_cost=1 / ENABLED`；
 * 通行性的默认值随类型走，见 {@link MapCellTypes#defaultPassable(String)}）。
 * `(map_id, row_no, col_no)` 上有唯一约束 `uq_t_map_cell_coord`——所以批量写格子是
 * **upsert（存在则更新、不存在则建）**，不是无脑 insert。
 *
 * 行号列号**从 0 起**：请求里给的是 `0..n-1 / 0..m-1`，越界 → 40003。
 *
 * `passable` 与 `cell_type` 是两件事：可不可到达由 `passable` 单独表达，
 * 「水域」这种类型可能可涉水、也可能不可（字典 MAP_CELL_TYPE 的口径）。
 */
@Entity
@Table(name = "T_MAP_CELL")
public class MapCellEntity {

    @Id
    @Column(name = "MAP_CELL_ID", length = 32, nullable = false)
    private String mapCellId;

    @Column(name = "MAP_ID", length = 32, nullable = false)
    private String mapId;

    @Column(name = "ROW_NO", nullable = false)
    private Integer rowNo;

    @Column(name = "COL_NO", nullable = false)
    private Integer colNo;

    @Column(name = "CELL_TYPE", length = MapDefaults.MAX_TYPE_LENGTH, nullable = false)
    private String cellType;

    /** 0 不可到达 / 1 可通行——只收这两个值，别的给 40000。 */
    @Column(name = "PASSABLE", nullable = false)
    private Integer passable;

    @Column(name = "MOVE_COST", nullable = false)
    private Integer moveCost;

    @Column(name = "EFFECT_DESC", length = MapDefaults.MAX_EFFECT_DESC_LENGTH)
    private String effectDesc;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected MapCellEntity() {
    }

    public String getMapCellId() {
        return mapCellId;
    }

    public void setMapCellId(String mapCellId) {
        this.mapCellId = mapCellId;
    }

    public String getMapId() {
        return mapId;
    }

    public void setMapId(String mapId) {
        this.mapId = mapId;
    }

    public Integer getRowNo() {
        return rowNo;
    }

    public void setRowNo(Integer rowNo) {
        this.rowNo = rowNo;
    }

    public Integer getColNo() {
        return colNo;
    }

    public void setColNo(Integer colNo) {
        this.colNo = colNo;
    }

    public String getCellType() {
        return cellType;
    }

    public void setCellType(String cellType) {
        this.cellType = cellType;
    }

    public Integer getPassable() {
        return passable;
    }

    public void setPassable(Integer passable) {
        this.passable = passable;
    }

    public Integer getMoveCost() {
        return moveCost;
    }

    public void setMoveCost(Integer moveCost) {
        this.moveCost = moveCost;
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
