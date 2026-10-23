package com.flyfish.prd.character;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * NPC 复制授权。对应 {@code T_CHARACTER_SHARE}（批次 36 / D61，契约 §43.2）——
 * 卡主**一次性**授权同组店家复制自己的 NPC；复制成功即置「已使用」，可再次授权。
 *
 * 与剧本分享 / 建筑复制授权同一套范式，多出的两处是「一次性」带来的：
 * - {@link #usedAt}：复制成功那一刻；未使用为空；
 * - `USED` 之后卡主**再次授权**（upsert 复用同一行）会把它置回 `ACTIVE` 并**清空** `used_at`
 *   （唯一约束 `(character_id, to_user_id)` 决定同一「卡 + 店家」只有一行，不保留历史）。
 *
 * **有效授权的判定在读取时做**：`status = ACTIVE` 且 `from_user_id` = NPC **当前**卡主
 * ——所以卡片转让之后旧授权自动失效（与剧本分享 / 建筑授权同一条做法）。
 */
@Entity
@Table(name = "T_CHARACTER_SHARE")
public class CharacterShareEntity {

    @Id
    @Column(name = "SHARE_ID", length = 32, nullable = false)
    private String shareId;

    @Column(name = "CHARACTER_ID", length = 32, nullable = false)
    private String characterId;

    /** 授权者。按口径应当是**当时的卡主**；读取时要求等于 NPC 当前卡主（§43.4 第 2 条）。 */
    @Column(name = "FROM_USER_ID", length = 32, nullable = false)
    private String fromUserId;

    /** 被授权者：必须是同组店家（§43.4 第 1 条）。 */
    @Column(name = "TO_USER_ID", length = 32, nullable = false)
    private String toUserId;

    /** 状态，取字典 {@code CHARACTER_SHARE_STATUS}（{@link CharacterShareStatuses}）。 */
    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    /** 被使用时间（复制成功那一刻）；未使用为空。 */
    @Column(name = "USED_AT")
    private LocalDateTime usedAt;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CharacterShareEntity() {
    }

    public String getShareId() {
        return shareId;
    }

    public void setShareId(String shareId) {
        this.shareId = shareId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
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

    public LocalDateTime getUsedAt() {
        return usedAt;
    }

    public void setUsedAt(LocalDateTime usedAt) {
        this.usedAt = usedAt;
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
