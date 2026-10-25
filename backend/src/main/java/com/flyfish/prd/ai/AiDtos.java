package com.flyfish.prd.ai;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * AI 托管接口的请求 / 响应形状（批次 39 / D28，契约 §46.4）。
 *
 * 全部用 record：与项目其它模块保持一致（DTO 不带行为）。
 */
public final class AiDtos {

    // ---------- 托管配置 ----------

    public record RuleRequest(String scopeType, String scopeValue, Boolean autoApprove, String note) {
    }

    public record SaveConfigRequest(Boolean aiEnabled, String note, List<RuleRequest> rules) {
    }

    public record RuleView(String scopeType, String scopeValue, Boolean autoApprove, String note) {
    }

    public record ConfigView(Boolean aiEnabled, String note, List<RuleView> rules, boolean aiCenterEnabled) {
    }

    // ---------- 决策 ----------

    public record TriggerRequest(String characterId, String battleId, Integer roundNo) {
    }

    public record ReviewRequest(String feedback) {
    }

    public record OverrideRequest(String actionType, Map<String, Object> params,
                                  String dialogueText, String reason) {
    }

    public record ReasonRequest(String reason) {
    }

    public record DecisionView(String decisionId, String requestId, Integer attemptNo,
                               String campaignId, String battleId, String characterId, String characterName,
                               String personaId, Integer roundNo, String status, String actionType,
                               String dialogueText, String reason, String feedback, Boolean autoApproved,
                               LocalDateTime reviewDeadlineAt, LocalDateTime reviewedAt,
                               LocalDateTime executedAt, String executionRef,
                               String objectionBy, String objectionReason, LocalDateTime objectedAt,
                               LocalDateTime rolledBackAt, String rollbackReason,
                               LocalDateTime createdAt) {
    }

    public record DecisionDetailView(DecisionView decision, String requestPayload, String responsePayload,
                                     List<String> legalActions) {
    }

    // ---------- 叙事消息 ----------

    public record NarrativeView(String messageId, String campaignId, String decisionId,
                                String characterId, String characterName, String messageType,
                                String content, String status, LocalDateTime createdAt) {
    }

    // ---------- 人格绑定 ----------

    public record PersonaRequest(String personaId) {
    }

    public record PersonaView(String characterId, String personaId) {
    }

    private AiDtos() {
    }
}
