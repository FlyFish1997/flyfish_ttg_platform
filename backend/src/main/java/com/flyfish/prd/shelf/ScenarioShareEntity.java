package com.flyfish.prd.shelf;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 剧本分享。对应 {@code T_SCENARIO_SHARE}——作者把剧本授权给别的店家上架。
 *
 * **单向授权、即刻生效**：不需要接收方同意（与「转让」同一套风格）。
 *
 * **唯一约束 `(scenario_id, to_user_id)` 带来同样的后果**：撤回之后再分享给同一个人，
 * 不能插新行，只能把已有那行改回「有效」。所以分享也是 upsert。
 */
@Entity
@Table(name = "T_SCENARIO_SHARE")
public class ScenarioShareEntity {

    @Id
    @Column(name = "SHARE_ID", length = 32, nullable = false)
    private String shareId;

    @Column(name = "SCENARIO_ID", length = 32, nullable = false)
    private String scenarioId;

    /** 分享者。按口径应当是**当时的剧本作者**（应用层校验第 4 条）。 */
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

    protected ScenarioShareEntity() {
    }

    public String getShareId() {
        return shareId;
    }

    public void setShareId(String shareId) {
        this.shareId = shareId;
    }

    public String getScenarioId() {
        return scenarioId;
    }

    public void setScenarioId(String scenarioId) {
        this.scenarioId = scenarioId;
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
