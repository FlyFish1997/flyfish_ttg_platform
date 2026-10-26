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
 *
 * # 批次 45（D71，契约 §51.4）新增两列
 *
 * - {@code auto_rotation_enabled}：该战役是否参与**自动轮转**（缺省 0 = 关；只有
 *   {@code ai_enabled = 1} 时才有意义）。它是**每战役**的开关，与配置项
 *   {@code app.ai-center.auto-rotation.enabled}（调度器总开关）是两件事。
 * - {@code auto_rotation_interval_seconds}：非战斗叙事两轮发起之间的**最小间隔秒数**
 *   （1..60，缺省 3）。战斗内发起不节流（§51.2 只给非战斗节流）。
 *
 * 两列都**可空**（旧库重建后由演示 / 接口写入）：读侧把 `null` 归一为「关」/ 3；
 * 写侧由 {@code AiDecisionService#putConfig} 校验取值。设计源没有列默认值，
 * 「缺省 0 / 3」是**应用层**口径（契约 §51.5「PUT 仍是整体替换，缺省 = false / 3」）。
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

    /** 是否开启自动轮转：0 关 / 1 开（缺省 `null` 读作关；批次 45 / 契约 §51.4）。 */
    @Column(name = "AUTO_ROTATION_ENABLED")
    private Integer autoRotationEnabled;

    /** 自动轮转间隔秒数（1..60；缺省 `null` 读作 3；批次 45 / 契约 §51.4）。 */
    @Column(name = "AUTO_ROTATION_INTERVAL_SECONDS")
    private Integer autoRotationIntervalSeconds;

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

    public Integer getAutoRotationEnabled() {
        return autoRotationEnabled;
    }

    public void setAutoRotationEnabled(Integer autoRotationEnabled) {
        this.autoRotationEnabled = autoRotationEnabled;
    }

    public Integer getAutoRotationIntervalSeconds() {
        return autoRotationIntervalSeconds;
    }

    public void setAutoRotationIntervalSeconds(Integer autoRotationIntervalSeconds) {
        this.autoRotationIntervalSeconds = autoRotationIntervalSeconds;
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
