package com.flyfish.prd.ai;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * AI 托管接口的请求 / 响应形状（批次 39 / D28，契约 §46.4）。
 *
 * 全部用 record：与项目其它模块保持一致（DTO 不带行为）。
 *
 * # 批次 45（D71，契约 §51.5）在这份形状上的增量
 *
 * - `SaveConfigRequest` / `ConfigView` 加 `autoRotationEnabled` / `autoRotationIntervalSeconds`
 *   （`PUT` 仍是**整体替换**：缺省 `false` / `3`）；
 * - `ConfigView` 额外回 `lastAutoPause`（可空）：取该战役**最近一条由系统写入的暂停日志**，
 *   给待审队列页的「托管已被系统自动暂停」横幅用。
 *
 * `autoRotationEnabled` / `autoRotationIntervalSeconds` 在**请求**里声明成 {@link Object}：
 * 契约 §51.4 / 应用层校验第 67 条要求「开关只收 0 / 1、间隔只收 1..60，越界 → `40000`」，
 * 若声明成 `Boolean` / `Integer`，`{"autoRotationIntervalSeconds":"abc"}` 会在反序列化阶段抛
 * `HttpMessageNotReadableException` 被兜底成 `50000`，把调用方参数错误报成"服务器坏了"
 * （与 {@code BattleDtos.CreateBattleRequest.randomSeed} 同一条做法）。
 */
public final class AiDtos {

    // ---------- 托管配置 ----------

    public record RuleRequest(String scopeType, String scopeValue, Boolean autoApprove, String note) {
    }

    public record SaveConfigRequest(Boolean aiEnabled, Object autoRotationEnabled,
                                    Object autoRotationIntervalSeconds,
                                    String note, List<RuleRequest> rules) {
    }

    public record RuleView(String scopeType, String scopeValue, Boolean autoApprove, String note) {
    }

    /**
     * 「托管已被系统自动暂停」的展示信息（契约 §51.5）。
     *
     * @param errorCode 暂停原因的错误码（`50200` / `50201` / `50202`）
     * @param at        暂停时刻（= 那条系统操作日志的 `created_at`）
     * @param detail    给前端看的**简述文本**（原因串；不是日志的原始 `detail` JSON）
     */
    public record AutoPauseView(Integer errorCode, LocalDateTime at, String detail) {
    }

    public record ConfigView(Boolean aiEnabled, Boolean autoRotationEnabled,
                             Integer autoRotationIntervalSeconds,
                             String note, List<RuleView> rules, boolean aiCenterEnabled,
                             AutoPauseView lastAutoPause) {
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
