package com.flyfish.prd.map;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 格类型 → 体力消耗的基础数据。对应 {@code T_CELL_TYPE_STAMINA}
 * （批次 55 / 契约 §59；真源 {@code tools/schema/designs/t-cell-type-stamina.json}）。
 *
 * 口径：
 * - **一行一个格类型**，`cell_type` 取字典 {@code MAP_CELL_TYPE} 的码值（{@link MapCellTypes} 是
 *   种子里的 5 个；批次 61 / 契约 §62 起管理员可在字典页签新增类型，本表随 GET 自动出现新行），
 *   并有唯一索引 {@code uq_t_cell_type_stamina}——所以维护接口是 upsert；
 * - `stamina_cost` = **进入该类型格子的默认体力消耗**（0~99）。建图 / 补建格子时用它填
 *   `T_MAP_CELL.move_cost`；没有这一行的格类型按 {@link CellTypeStaminaService} 里的默认值读；
 * - `reserve_1/2/3` 刻意不映射（与其它实体同一条纪律：本期没有对外的读写口径）。
 */
@Entity
@Table(name = "T_CELL_TYPE_STAMINA")
public class CellTypeStaminaEntity {

    @Id
    @Column(name = "CELL_TYPE_STAMINA_ID", length = 32, nullable = false)
    private String cellTypeStaminaId;

    /** 地图格类型（字典 {@code MAP_CELL_TYPE} 的码值）；唯一索引建在这一列上。 */
    @Column(name = "CELL_TYPE", length = 64)
    private String cellType;

    /** 进入该类型格子的默认体力消耗（0~99）。 */
    @Column(name = "STAMINA_COST")
    private Integer staminaCost;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CellTypeStaminaEntity() {
    }

    static CellTypeStaminaEntity create(String id, String cellType, LocalDateTime now) {
        CellTypeStaminaEntity row = new CellTypeStaminaEntity();
        row.cellTypeStaminaId = id;
        row.cellType = cellType;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    public String getCellTypeStaminaId() {
        return cellTypeStaminaId;
    }

    public String getCellType() {
        return cellType;
    }

    public Integer getStaminaCost() {
        return staminaCost;
    }

    public void setStaminaCost(Integer staminaCost) {
        this.staminaCost = staminaCost;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
