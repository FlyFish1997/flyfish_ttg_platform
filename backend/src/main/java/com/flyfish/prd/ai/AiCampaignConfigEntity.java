package com.flyfish.prd.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * 战役 AI 托管配置。对应 {@code T_AI_CAMPAIGN_CONFIG}（批次 39 / D28，契约 §46.5）——
 * 每个战役最多一行，`ai_enabled = 1` 才允许发起 AI 决策（否则 {@code 40941}）。
 *
 * AI 中心的地址与共享密钥**不在这张表**：它们是配置项（口径「共享密钥、配置项控制」）。
 */
@Entity
@Table(name = "T_AI_CAMPAIGN_CONFIG")
public class AiCampaignConfigEntity {

    @Id
    @Column(name = "CONFIG_ID", length = 32, nullable = false)
    private String configId;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "AI_ENABLED")
    private Integer aiEnabled;

    @Column(name = "NOTE", length = 200)
    private String note;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AiCampaignConfigEntity() {
    }

    public String getConfigId() {
        return configId;
    }

    public void setConfigId(String configId) {
        this.configId = configId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public Integer getAiEnabled() {
        return aiEnabled;
    }

    public void setAiEnabled(Integer aiEnabled) {
        this.aiEnabled = aiEnabled;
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
