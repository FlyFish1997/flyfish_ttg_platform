package com.flyfish.prd.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * AI 行动调用留痕（决策协议 v2.0）。对应 {@code T_AI_ACTION_CALL}：每次 HTTP 请求尝试一行。
 * 只增不改；记录从请求到工具调用、执行或失败的结果，不替代战役行动流水与审计日志。
 */
@Entity
@Table(name = "T_AI_ACTION_CALL")
public class AiActionCallEntity {

    @Id
    @Column(name = "CALL_ID", length = 32, nullable = false)
    private String callId;

    /** 单次 HTTP 请求唯一，与 AI 中心的 request_id 对应；最长 64。 */
    @Column(name = "REQUEST_ID", length = 64)
    private String requestId;

    @Column(name = "CAMPAIGN_ID", length = 32)
    private String campaignId;

    @Column(name = "CAMPAIGN_CHARACTER_ID", length = 32)
    private String campaignCharacterId;

    @Column(name = "CHARACTER_ID", length = 32)
    private String characterId;

    /** AI 中心侧人格 ID（由本地绑定人格的 ai_center_persona_id 解析得到）。 */
    @Column(name = "PERSONA_ID", length = 32)
    private String personaId;

    @Column(name = "ROUND_NO")
    private Integer roundNo;

    @Column(name = "STEP_NO")
    private Integer stepNo;

    @Column(name = "ATTEMPT_NO")
    private Integer attemptNo;

    @Column(name = "TOOL_NAME", length = 64)
    private String toolName;

    @Column(name = "TOOL_ARGUMENTS", length = 4000)
    private String toolArguments;

    /** 取字典 AI_ACTION_CALL_STATUS（见 {@link AiActionCallStatuses}）。 */
    @Column(name = "STATUS", length = 64)
    private String status;

    @Column(name = "REJECT_REASON", length = 500)
    private String rejectReason;

    @Column(name = "ACTION_ID", length = 32)
    private String actionId;

    @Column(name = "FAILURE_REASON", length = 1000)
    private String failureReason;

    @Column(name = "DURATION_MS")
    private Integer durationMs;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AiActionCallEntity() {
    }

    public String getCallId() { return callId; }
    public void setCallId(String callId) { this.callId = callId; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getCampaignId() { return campaignId; }
    public void setCampaignId(String campaignId) { this.campaignId = campaignId; }
    public String getCampaignCharacterId() { return campaignCharacterId; }
    public void setCampaignCharacterId(String campaignCharacterId) { this.campaignCharacterId = campaignCharacterId; }
    public String getCharacterId() { return characterId; }
    public void setCharacterId(String characterId) { this.characterId = characterId; }
    public String getPersonaId() { return personaId; }
    public void setPersonaId(String personaId) { this.personaId = personaId; }
    public Integer getRoundNo() { return roundNo; }
    public void setRoundNo(Integer roundNo) { this.roundNo = roundNo; }
    public Integer getStepNo() { return stepNo; }
    public void setStepNo(Integer stepNo) { this.stepNo = stepNo; }
    public Integer getAttemptNo() { return attemptNo; }
    public void setAttemptNo(Integer attemptNo) { this.attemptNo = attemptNo; }
    public String getToolName() { return toolName; }
    public void setToolName(String toolName) { this.toolName = toolName; }
    public String getToolArguments() { return toolArguments; }
    public void setToolArguments(String toolArguments) { this.toolArguments = toolArguments; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getRejectReason() { return rejectReason; }
    public void setRejectReason(String rejectReason) { this.rejectReason = rejectReason; }
    public String getActionId() { return actionId; }
    public void setActionId(String actionId) { this.actionId = actionId; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public Integer getDurationMs() { return durationMs; }
    public void setDurationMs(Integer durationMs) { this.durationMs = durationMs; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
