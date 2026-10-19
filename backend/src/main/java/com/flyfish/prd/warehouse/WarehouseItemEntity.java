package com.flyfish.prd.warehouse;

import com.flyfish.prd.item.HoldStatuses;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 仓库物品行。对应 {@code T_WAREHOUSE_ITEM}（批次 24 / D34，契约 §31.2）——
 * 一行 = 「某个仓库里的某件东西」。
 *
 * 与角色物品行（{@code CharacterItemEntity}）的分工：这里**没有 `equip_slot`**——
 * 仓库里的东西不装备，只有数量与「持有中 / 已移除」两态。
 *
 * 两条必须由应用层守住的约束（数据库没有对应的唯一索引）：
 * 1. **可堆叠物品同一仓库只保留一行**（发放 / 回仓都合并数量）——`(warehouse_id, item_id)` 刻意
 *    **不建唯一索引**：不可堆叠物品允许同物品多行（§31.2 原文），一建就把合法数据拦掉；
 * 2. **已移除的行置 `REMOVED`、不物理删除**（取货扣到 0 时也一样）——留痕，且索引不承担历史负担。
 *
 * `reserve_1/2/3` 刻意不映射（本批没有读写口径）。
 */
@Entity
@Table(name = "T_WAREHOUSE_ITEM")
public class WarehouseItemEntity {

    @Id
    @Column(name = "WAREHOUSE_ITEM_ID", length = 32, nullable = false)
    private String warehouseItemId;

    /** 存 `T_WAREHOUSE.warehouse_id`。 */
    @Column(name = "WAREHOUSE_ID", length = 32)
    private String warehouseId;

    /** 存 `T_ITEM.item_id`。引用的物品定义必须真实存在（校验第 8 条）。 */
    @Column(name = "ITEM_ID", length = 32)
    private String itemId;

    /** 数量（可堆叠累加；不可堆叠恒 1）。 */
    @Column(name = "QUANTITY")
    private Integer quantity;

    /** 取字典 {@code HOLD_STATUS}（{@link HoldStatuses}）：持有中 / 已移除。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected WarehouseItemEntity() {
        // JPA 需要
    }

    /** 新建一行仓库物品（新行恒「持有中」；移除是另一个动作）。 */
    static WarehouseItemEntity create(String warehouseItemId, LocalDateTime now) {
        WarehouseItemEntity row = new WarehouseItemEntity();
        row.warehouseItemId = warehouseItemId;
        row.createdAt = now;
        row.updatedAt = now;
        row.status = HoldStatuses.HELD;
        return row;
    }

    public String getWarehouseItemId() {
        return warehouseItemId;
    }

    public String getWarehouseId() {
        return warehouseId;
    }

    public void setWarehouseId(String warehouseId) {
        this.warehouseId = warehouseId;
    }

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public void setQuantity(Integer quantity) {
        this.quantity = quantity;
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

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
