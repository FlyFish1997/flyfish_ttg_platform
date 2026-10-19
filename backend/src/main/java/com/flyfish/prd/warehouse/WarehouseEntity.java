package com.flyfish.prd.warehouse;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 玩家仓库。对应 {@code T_WAREHOUSE}（批次 24 / D34，契约 §31.2）——**每玩家一个**。
 *
 * 三条要读的口径：
 * - **没有 `used_volume` 列**：已占体积由物品行实时计算（`Σ(T_ITEM.volume × quantity)`，只算 HELD），
 *   存一列就是同一件事两个来源，且会和物品行漂移（§31.2 原文）。
 * - **`user_id` 有唯一索引 `uq_t_warehouse_user_id`**：懒建（`WarehouseService.ensureWarehouse`）的最终防线。
 * - **店家 / 管理员没有仓库**：只有玩家才有这一行（§31.1「不做 NPC 卡建仓库」）。
 *
 * 真源是 {@code tools/schema/designs/t-warehouse.json}，表由生成器产出，**不要反向改表**
 * （{@code ddl-auto: none}）。
 *
 * `reserve_1/2/3` 刻意不映射（本批没有读写口径，与 `CharacterItemEntity` 同一条纪律）。
 */
@Entity
@Table(name = "T_WAREHOUSE")
public class WarehouseEntity {

    @Id
    @Column(name = "WAREHOUSE_ID", length = 32, nullable = false)
    private String warehouseId;

    /** 存 `T_USER.user_id`；**每玩家一行**（唯一索引）。没有外键（表设计约定 7），存在性由服务层校验。 */
    @Column(name = "USER_ID", length = 32)
    private String userId;

    /** 仓库容量（体积上限；0~999，新建默认 100）。 */
    @Column(name = "CAPACITY")
    private Integer capacity;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected WarehouseEntity() {
        // JPA 需要
    }

    /** 新建一行仓库（**懒建**时由服务层调；容量由服务层给默认 100）。 */
    static WarehouseEntity create(String warehouseId, String userId, int capacity, LocalDateTime now) {
        WarehouseEntity warehouse = new WarehouseEntity();
        warehouse.warehouseId = warehouseId;
        warehouse.userId = userId;
        warehouse.capacity = capacity;
        warehouse.createdAt = now;
        warehouse.updatedAt = now;
        return warehouse;
    }

    public String getWarehouseId() {
        return warehouseId;
    }

    public String getUserId() {
        return userId;
    }

    public Integer getCapacity() {
        return capacity;
    }

    public void setCapacity(Integer capacity) {
        this.capacity = capacity;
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
