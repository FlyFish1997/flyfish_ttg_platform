package com.flyfish.prd.building;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 建筑。对应 {@code T_BUILDING}——店家创建的**可复用整体**，形状在 {@link BuildingCellEntity} 里。
 *
 * 归属口径：{@code owner_id} 记的是**建筑定义**的主人（可以被转让，Q-65）。
 * 建筑落到地图上之后的编辑权**不看这里**，看地图的归属方——两者是分开的两件事。
 *
 * 形状**一经创建不可改**（§7.2）：改形状会让已经物化过的落位与模板不一致，
 * 而「不一致怎么办」还没有口径，所以 {@code PUT} 只改名称 / 说明 / 是否可摧毁。
 */
@Entity
@Table(name = "T_BUILDING")
public class BuildingEntity {

    /** 名称长度上限，与列长度一致（数据库那一层才是真防线，这里只是给人话错误码）。 */
    public static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_DESC_LENGTH = 2000;

    @Id
    @Column(name = "BUILDING_ID", length = 32, nullable = false)
    private String buildingId;

    @Column(name = "OWNER_ID", length = 32, nullable = false)
    private String ownerId;

    @Column(name = "BUILDING_NAME", length = MAX_NAME_LENGTH)
    private String buildingName;

    @Column(name = "BUILDING_DESC", length = MAX_DESC_LENGTH)
    private String buildingDesc;

    /** 是否可被摧毁：0 不可摧毁 / 1 可摧毁。摧毁落位时按**当前**的这一列判定（40906）。 */
    @Column(name = "DESTRUCTIBLE")
    private Integer destructible;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BuildingEntity() {
    }

    public String getBuildingId() {
        return buildingId;
    }

    public void setBuildingId(String buildingId) {
        this.buildingId = buildingId;
    }

    public String getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(String ownerId) {
        this.ownerId = ownerId;
    }

    public String getBuildingName() {
        return buildingName;
    }

    public void setBuildingName(String buildingName) {
        this.buildingName = buildingName;
    }

    public String getBuildingDesc() {
        return buildingDesc;
    }

    public void setBuildingDesc(String buildingDesc) {
        this.buildingDesc = buildingDesc;
    }

    public Integer getDestructible() {
        return destructible;
    }

    public void setDestructible(Integer destructible) {
        this.destructible = destructible;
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
