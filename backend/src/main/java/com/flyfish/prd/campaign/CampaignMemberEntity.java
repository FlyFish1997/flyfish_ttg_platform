package com.flyfish.prd.campaign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役成员。对应 {@code T_CAMPAIGN_MEMBER}——**只记玩家**，主持人就是店家
 * （`T_CAMPAIGN.shop_id`，不进成员表）。
 *
 * 唯一约束 `(campaign_id, user_id)` 带来一个后果：**退团后再拉回来不能插新行**，
 * 只能把已有那行改回「在团」（与"下架后再上架"是同一类 upsert）。
 */
@Entity
@Table(name = "T_CAMPAIGN_MEMBER")
public class CampaignMemberEntity {

    @Id
    @Column(name = "MEMBER_ID", length = 32, nullable = false)
    private String memberId;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "USER_ID", length = 32, nullable = false)
    private String userId;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected CampaignMemberEntity() {
    }

    public String getMemberId() {
        return memberId;
    }

    public void setMemberId(String memberId) {
        this.memberId = memberId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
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
