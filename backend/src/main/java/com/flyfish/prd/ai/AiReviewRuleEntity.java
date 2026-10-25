package com.flyfish.prd.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * AI 审核策略规则。对应 {@code T_AI_REVIEW_RULE}（批次 39 / D28，契约 §46.5 / §46.7）——
 * 战役维度按「内容类别」或「指定 NPC」关闭人审；**默认全部人审**，自动通过必须在这里显式配置。
 *
 * 唯一键 {@code (campaign_id, scope_type, scope_value)} 保证同一范围只有一条规则；
 * 两者同时命中时**指定 NPC 优先**（契约 §46.7）。
 */
@Entity
@Table(name = "T_AI_REVIEW_RULE")
public class AiReviewRuleEntity {

    @Id
    @Column(name = "RULE_ID", length = 32, nullable = false)
    private String ruleId;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "SCOPE_TYPE", length = 64, nullable = false)
    private String scopeType;

    @Column(name = "SCOPE_VALUE", length = 64, nullable = false)
    private String scopeValue;

    @Column(name = "AUTO_APPROVE")
    private Integer autoApprove;

    @Column(name = "NOTE", length = 200)
    private String note;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AiReviewRuleEntity() {
    }

    public String getRuleId() {
        return ruleId;
    }

    public void setRuleId(String ruleId) {
        this.ruleId = ruleId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getScopeType() {
        return scopeType;
    }

    public void setScopeType(String scopeType) {
        this.scopeType = scopeType;
    }

    public String getScopeValue() {
        return scopeValue;
    }

    public void setScopeValue(String scopeValue) {
        this.scopeValue = scopeValue;
    }

    public Integer getAutoApprove() {
        return autoApprove;
    }

    public void setAutoApprove(Integer autoApprove) {
        this.autoApprove = autoApprove;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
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
