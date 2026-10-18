package com.flyfish.prd.shopgroup;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 店家分组。对应 {@code T_SHOP_GROUP}——真源是 {@code tools/schema/designs/t-shop-group.json}，
 * 这里只映射，不靠 JPA 反改表（{@code ddl-auto: none}）。
 *
 * 三个 {@code reserve_*} 备用列刻意不映射（与 {@code UserEntity} 同一条纪律：没用途就先别加噪声）。
 *
 * 关系：`T_USER.group_id` 指向本表主键，但**没有外键**（表设计约定 7）——
 * 「改组时组必须存在且启用」由应用层校验（应用层校验第 42 条，契约 §29.5）。
 */
@Entity
@Table(name = "T_SHOP_GROUP")
public class ShopGroupEntity {

    @Id
    @Column(name = "GROUP_ID", length = 32, nullable = false)
    private String groupId;

    /** 分组名：契约 §29.2 要求**唯一**（停用组也占名），唯一索引 `uq_t_shop_group_group_name` 兜底。 */
    @Column(name = "GROUP_NAME", length = 200)
    private String groupName;

    /** 状态，取字典 {@code ENABLE_STATUS}；停用是「注册 / 建店家下拉里不再出现」，不是删除。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected ShopGroupEntity() {
    }

    /** 新建一个分组：主键与审计时间由服务层给，状态由服务层定（启用）。 */
    static ShopGroupEntity create(String groupId, LocalDateTime now) {
        ShopGroupEntity group = new ShopGroupEntity();
        group.groupId = groupId;
        group.createdAt = now;
        group.updatedAt = now;
        return group;
    }

    public String getGroupId() {
        return groupId;
    }

    public String getGroupName() {
        return groupName;
    }

    public void setGroupName(String groupName) {
        this.groupName = groupName;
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
