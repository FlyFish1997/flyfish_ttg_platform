package com.flyfish.prd.building;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 建筑授权。对应 {@code T_BUILDING_SHARE}——建筑所有者允许别的店家**复制**自己的建筑。
 *
 * 与剧本分享同一套范式（见 {@code shelf.ScenarioShareService}）：
 * - **单向授权、即刻生效**：给出即可，接收方不需要同意；
 * - 唯一约束 {@code (building_id, to_user_id)} 决定撤回之后再授权给同一个人**不能插新行**，
 *   只能把已有那行改回「有效」→ 所以授权是 upsert；
 * - 授权是否**有效**在**读取时**判定：状态为「有效」**且** `from_user_id` 等于建筑**当前**所有者。
 *   后半句就是「建筑转让之后，旧所有者给的授权自动失效」——不依赖转让时有没有顺手清理数据。
 */
@Entity
@Table(name = "T_BUILDING_SHARE")
public class BuildingShareEntity {

    @Id
    @Column(name = "SHARE_ID", length = 32, nullable = false)
    private String shareId;

    @Column(name = "BUILDING_ID", length = 32, nullable = false)
    private String buildingId;

    /** 授权者。按口径应当等于**当时的**建筑所有者（读取时判定会检查这一条）。 */
    @Column(name = "FROM_USER_ID", length = 32, nullable = false)
    private String fromUserId;

    @Column(name = "TO_USER_ID", length = 32, nullable = false)
    private String toUserId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected BuildingShareEntity() {
    }

    public String getShareId() {
        return shareId;
    }

    public void setShareId(String shareId) {
        this.shareId = shareId;
    }

    public String getBuildingId() {
        return buildingId;
    }

    public void setBuildingId(String buildingId) {
        this.buildingId = buildingId;
    }

    public String getFromUserId() {
        return fromUserId;
    }

    public void setFromUserId(String fromUserId) {
        this.fromUserId = fromUserId;
    }

    public String getToUserId() {
        return toUserId;
    }

    public void setToUserId(String toUserId) {
        this.toUserId = toUserId;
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
