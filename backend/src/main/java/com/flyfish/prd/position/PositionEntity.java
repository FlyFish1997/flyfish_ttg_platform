package com.flyfish.prd.position;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 角色在地图上的位置。对应 {@code T_CHARACTER_POSITION}。
 *
 * 真源是 {@code tools/schema/designs/t-character-position.json}，这里只映射，不靠 JPA 反改表。
 *
 * 两个关键语义（都来自表注释，不是这里发明的）：
 * - **`map_building_id` 非空 = 在建筑内**；为空 = 不在任何建筑内。所以"在不在建筑里"不是一个
 *   独立字段，而是由这一列表达——**不会出现"建筑内外"与它两处不一致**；
 * - **离场不删行**（约定 2）：`status = OFF_MAP` 表达"这个角色曾经在这张图上，现在不在"。
 *
 * ⚠️ 本模块**不映射角色的数值列，也没有任何扣体力/消耗字段**——「移动扣体力」
 * （应用层校验第 27 条）属 Q-67，明确不在本批。
 */
@Entity
@Table(name = "T_CHARACTER_POSITION")
public class PositionEntity {

    @Id
    @Column(name = "POSITION_ID", length = 32, nullable = false)
    private String positionId;

    /** 角色卡（存 `T_CHARACTER.character_id`）。 */
    @Column(name = "CHARACTER_ID", length = 32, nullable = false)
    private String characterId;

    @Column(name = "MAP_ID", length = 32, nullable = false)
    private String mapId;

    /** 地图上的**绝对**行号。 */
    @Column(name = "ROW_NO")
    private Integer rowNo;

    /** 地图上的**绝对**列号。 */
    @Column(name = "COL_NO")
    private Integer colNo;

    /**
     * 所在建筑落位。为空 = 不在任何建筑内；非空 = 在该地图上一栋**完好**落位里。
     *
     * 「完好」是服务端在读写时重新判定的（落位被摧毁后这一列可能已经过期），
     * 所以**不能只看这一列非空就断定"在建筑内"**，见 {@link PositionService}。
     */
    @Column(name = "MAP_BUILDING_ID", length = 32)
    private String mapBuildingId;

    /** 取字典 {@code POSITION_STATUS}：{@code ON_MAP} / {@code OFF_MAP}。 */
    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    /** 进入当前建筑的时间；不在建筑内时为空。 */
    @Column(name = "ENTERED_AT")
    private LocalDateTime enteredAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected PositionEntity() {
    }

    public String getPositionId() {
        return positionId;
    }

    public void setPositionId(String positionId) {
        this.positionId = positionId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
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

    public String getMapBuildingId() {
        return mapBuildingId;
    }

    public void setMapBuildingId(String mapBuildingId) {
        this.mapBuildingId = mapBuildingId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getEnteredAt() {
        return enteredAt;
    }

    public void setEnteredAt(LocalDateTime enteredAt) {
        this.enteredAt = enteredAt;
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
