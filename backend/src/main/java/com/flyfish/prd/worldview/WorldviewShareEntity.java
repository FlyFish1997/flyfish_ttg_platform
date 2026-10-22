package com.flyfish.prd.worldview;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 世界观授权。对应 {@code T_WORLDVIEW_SHARE}（批次 35 / D31，契约 §42.2）——
 * 创建者把世界观**逐个授权给同组店家**，被授权者才能在自己剧本里挂载（§42.4.5）。
 *
 * 唯一约束 `(worldview_id, to_user_id)` 带来与剧本分享同样的后果：撤回之后再授权给同一个人，
 * 不能插新行，只能把已有那行置回 {@link WorldviewStatuses#SHARE_ACTIVE}。所以授权是 upsert。
 *
 * **有效授权的判定在读取时做**：`status = ACTIVE` 且 `from_user_id` = 世界观**当前** `creator_id`
 * ——转让之后旧授权自动失效，不依赖授权 / 转让时有没有顺手清理数据。
 */
@Entity
@Table(name = "T_WORLDVIEW_SHARE")
public class WorldviewShareEntity {

    @Id
    @Column(name = "SHARE_ID", length = 32, nullable = false)
    private String shareId;

    @Column(name = "WORLDVIEW_ID", length = 32, nullable = false)
    private String worldviewId;

    /** 授权者。取值应当是**当时的创建者**；读取时要求等于世界观当前创建者（§42.4.5）。 */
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

    protected WorldviewShareEntity() {
    }

    public String getShareId() {
        return shareId;
    }

    public void setShareId(String shareId) {
        this.shareId = shareId;
    }

    public String getWorldviewId() {
        return worldviewId;
    }

    public void setWorldviewId(String worldviewId) {
        this.worldviewId = worldviewId;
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
