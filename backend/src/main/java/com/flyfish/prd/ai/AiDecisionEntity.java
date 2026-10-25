package com.flyfish.prd.ai;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * AI 决策记录。对应 {@code T_AI_DECISION}（批次 39 / D28，契约 §46.3 / §46.5）——
 * 三段式（请求快照 / 回执原文 / 审核轨迹）+ 异议 + 回滚，**一次尝试一行**。
 *
 * 归组键是 {@code (request_id, attempt_no)}（唯一）；`request_id` 也是发给 AI 中心的幂等键。
 * 历史行只增不改（约定 2）：状态变更只改状态与轨迹字段，不改写请求 / 回执原文。
 */
@Entity
@Table(name = "T_AI_DECISION")
public class AiDecisionEntity {

    @Id
    @Column(name = "DECISION_ID", length = 32, nullable = false)
    private String decisionId;

    @Column(name = "REQUEST_ID", length = 32, nullable = false)
    private String requestId;

    @Column(name = "ATTEMPT_NO")
    private Integer attemptNo;

    @Column(name = "CAMPAIGN_ID", length = 32, nullable = false)
    private String campaignId;

    @Column(name = "BATTLE_ID", length = 32)
    private String battleId;

    @Column(name = "CHARACTER_ID", length = 32, nullable = false)
    private String characterId;

    @Column(name = "PERSONA_ID", length = 128)
    private String personaId;

    @Column(name = "ROUND_NO")
    private Integer roundNo;

    @Column(name = "STATUS", length = 64, nullable = false)
    private String status;

    @Column(name = "ACTION_TYPE", length = 64)
    private String actionType;

    @Column(name = "REQUEST_PAYLOAD", length = 20000)
    private String requestPayload;

    @Column(name = "RESPONSE_PAYLOAD", length = 20000)
    private String responsePayload;

    @Column(name = "ACTION_PARAMS", length = 4000)
    private String actionParams;

    @Column(name = "DIALOGUE_TEXT", length = 4000)
    private String dialogueText;

    @Column(name = "REASON", length = 500)
    private String reason;

    @Column(name = "FEEDBACK", length = 500)
    private String feedback;

    @Column(name = "REVIEWER_USER_ID", length = 32)
    private String reviewerUserId;

    @Column(name = "REVIEWED_AT")
    private LocalDateTime reviewedAt;

    @Column(name = "AUTO_APPROVED")
    private Integer autoApproved;

    @Column(name = "REVIEW_DEADLINE_AT")
    private LocalDateTime reviewDeadlineAt;

    @Column(name = "EXECUTED_AT")
    private LocalDateTime executedAt;

    @Column(name = "EXECUTION_REF", length = 64)
    private String executionRef;

    @Column(name = "OBJECTION_BY", length = 32)
    private String objectionBy;

    @Column(name = "OBJECTED_AT")
    private LocalDateTime objectedAt;

    @Column(name = "OBJECTION_REASON", length = 500)
    private String objectionReason;

    @Column(name = "ROLLED_BACK_AT")
    private LocalDateTime rolledBackAt;

    @Column(name = "ROLLED_BACK_BY", length = 32)
    private String rolledBackBy;

    @Column(name = "ROLLBACK_REASON", length = 500)
    private String rollbackReason;

    @Column(name = "CREATED_AT")
    private LocalDateTime createdAt;

    @Column(name = "UPDATED_AT")
    private LocalDateTime updatedAt;

    protected AiDecisionEntity() {
    }

    public String getDecisionId() {
        return decisionId;
    }

    public void setDecisionId(String decisionId) {
        this.decisionId = decisionId;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public Integer getAttemptNo() {
        return attemptNo;
    }

    public void setAttemptNo(Integer attemptNo) {
        this.attemptNo = attemptNo;
    }

    public String getCampaignId() {
        return campaignId;
    }

    public void setCampaignId(String campaignId) {
        this.campaignId = campaignId;
    }

    public String getBattleId() {
        return battleId;
    }

    public void setBattleId(String battleId) {
        this.battleId = battleId;
    }

    public String getCharacterId() {
        return characterId;
    }

    public void setCharacterId(String characterId) {
        this.characterId = characterId;
    }

    public String getPersonaId() {
        return personaId;
    }

    public void setPersonaId(String personaId) {
        this.personaId = personaId;
    }

    public Integer getRoundNo() {
        return roundNo;
    }

    public void setRoundNo(Integer roundNo) {
        this.roundNo = roundNo;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
    }

    public String getRequestPayload() {
        return requestPayload;
    }

    public void setRequestPayload(String requestPayload) {
        this.requestPayload = requestPayload;
    }

    public String getResponsePayload() {
        return responsePayload;
    }

    public void setResponsePayload(String responsePayload) {
        this.responsePayload = responsePayload;
    }

    public String getActionParams() {
        return actionParams;
    }

    public void setActionParams(String actionParams) {
        this.actionParams = actionParams;
    }

    public String getDialogueText() {
        return dialogueText;
    }

    public void setDialogueText(String dialogueText) {
        this.dialogueText = dialogueText;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public String getFeedback() {
        return feedback;
    }

    public void setFeedback(String feedback) {
        this.feedback = feedback;
    }

    public String getReviewerUserId() {
        return reviewerUserId;
    }

    public void setReviewerUserId(String reviewerUserId) {
        this.reviewerUserId = reviewerUserId;
    }

    public LocalDateTime getReviewedAt() {
        return reviewedAt;
    }

    public void setReviewedAt(LocalDateTime reviewedAt) {
        this.reviewedAt = reviewedAt;
    }

    public Integer getAutoApproved() {
        return autoApproved;
    }

    public void setAutoApproved(Integer autoApproved) {
        this.autoApproved = autoApproved;
    }

    public LocalDateTime getReviewDeadlineAt() {
        return reviewDeadlineAt;
    }

    public void setReviewDeadlineAt(LocalDateTime reviewDeadlineAt) {
        this.reviewDeadlineAt = reviewDeadlineAt;
    }

    public LocalDateTime getExecutedAt() {
        return executedAt;
    }

    public void setExecutedAt(LocalDateTime executedAt) {
        this.executedAt = executedAt;
    }

    public String getExecutionRef() {
        return executionRef;
    }

    public void setExecutionRef(String executionRef) {
        this.executionRef = executionRef;
    }

    public String getObjectionBy() {
        return objectionBy;
    }

    public void setObjectionBy(String objectionBy) {
        this.objectionBy = objectionBy;
    }

    public LocalDateTime getObjectedAt() {
        return objectedAt;
    }

    public void setObjectedAt(LocalDateTime objectedAt) {
        this.objectedAt = objectedAt;
    }

    public String getObjectionReason() {
        return objectionReason;
    }

    public void setObjectionReason(String objectionReason) {
        this.objectionReason = objectionReason;
    }

    public LocalDateTime getRolledBackAt() {
        return rolledBackAt;
    }

    public void setRolledBackAt(LocalDateTime rolledBackAt) {
        this.rolledBackAt = rolledBackAt;
    }

    public String getRolledBackBy() {
        return rolledBackBy;
    }

    public void setRolledBackBy(String rolledBackBy) {
        this.rolledBackBy = rolledBackBy;
    }

    public String getRollbackReason() {
        return rollbackReason;
    }

    public void setRollbackReason(String rollbackReason) {
        this.rollbackReason = rollbackReason;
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
