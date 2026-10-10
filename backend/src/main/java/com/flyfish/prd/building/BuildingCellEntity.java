package com.flyfish.prd.building;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 建筑格子。对应 {@code T_BUILDING_CELL}——**建筑的形状定义**。
 *
 * {@code row_no / col_no} 是**相对建筑左上角的局部坐标**（从 0 起），与地图上的绝对坐标无关；
 * 落位时逐格复制到 {@code T_MAP_BUILDING_CELL}，绝对坐标 = 落位原点 + 这里。
 *
 * 唯一约束 {@code (building_id, row_no, col_no)} 决定了「同一建筑里局部坐标不可重复」——
 * 服务层会先查一次给出 40000，但**最终防线是这条唯一约束**。
 */
@Entity
@Table(name = "T_BUILDING_CELL")
public class BuildingCellEntity {

    @Id
    @Column(name = "BUILDING_CELL_ID", length = 32, nullable = false)
    private String buildingCellId;

    @Column(name = "BUILDING_ID", length = 32, nullable = false)
    private String buildingId;

    @Column(name = "ROW_NO")
    private Integer rowNo;

    @Column(name = "COL_NO")
    private Integer colNo;

    @Column(name = "CELL_TYPE", length = 64)
    private String cellType;

    @Column(name = "PASSABLE")
    private Integer passable;

    @Column(name = "MOVE_COST")
    private Integer moveCost;

    @Column(name = "EFFECT_DESC", length = 2000)
    private String effectDesc;

    /** 是否出入口：0 不是 / 1 是。**至少一个格子为 1**，否则建建筑时 40002。 */
    @Column(name = "IS_ENTRANCE")
    private Integer isEntrance;

    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BuildingCellEntity() {
    }

    public String getBuildingCellId() {
        return buildingCellId;
    }

    public void setBuildingCellId(String buildingCellId) {
        this.buildingCellId = buildingCellId;
    }

    public String getBuildingId() {
        return buildingId;
    }

    public void setBuildingId(String buildingId) {
        this.buildingId = buildingId;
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

    public Integer getIsEntrance() {
        return isEntrance;
    }

    public void setIsEntrance(Integer isEntrance) {
        this.isEntrance = isEntrance;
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
