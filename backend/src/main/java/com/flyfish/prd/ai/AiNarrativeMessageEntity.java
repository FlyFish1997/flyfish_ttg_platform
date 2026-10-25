package com.flyfish.prd.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * AI 叙事消息。对应 {@code T_AI_NARRATIVE_MESSAGE}（批次 39 / D28，契约 §46.5）——
 * 已批准并执行的台词 / 叙述；玩家只读 {@code VISIBLE}，店家回滚后置 {@code ROLLED_BACK}（行保留）。
 */
@Entity
@Table(name = "T_AI_NARRATIVE_MESSAGE")
public class AiNarrativeMessageEntity {

    @Id
    @Column(name = "MESSAGE_ID", length = 32, nullable = false)
    private String messageId;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "DECISION_ID", length = 32, nullable = false)
    private String decisionId;

    @Column(name = "CHARACTER_ID", length = 32, nullable = false)
    private String characterId;

    @Column(name = "MESSAGE_TYPE", length = 64, nullable = false)
    private String messageType;

    @Column(name = "CONTENT", length = 4000)
    private String content;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AiNarrativeMessageEntity() {
    }

    public String getMessageId() {
        return messageId;
    }

    public void setMessageId(String messageId) {
        this.messageId = messageId;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getDecisionId() {
        return decisionId;
    }

    public void setDecisionId(String decisionId) {
        this.decisionId = decisionId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
    }

    public String getMessageType() {
        return messageType;
    }

    public void setMessageType(String messageType) {
        this.messageType = messageType;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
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
