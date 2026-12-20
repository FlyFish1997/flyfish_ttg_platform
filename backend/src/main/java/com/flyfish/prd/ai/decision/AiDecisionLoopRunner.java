package com.flyfish.prd.ai.decision;

import com.flyfish.prd.aicenter.AiDecisionClient;
import com.flyfish.prd.aicenter.AiDecisionClient.DecisionCallResult;
import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.user.UserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 决策协议 v2.0 连续决策循环（PRD-10）。
 *
 * <p>每次请求生成新 requestId；stepNo 从 1 起，成功执行非 end_turn 动作后加一；
 * 非法动作保持 stepNo 并携带 feedback 重试，同一步最多 3 次；成功执行 20 个非 end_turn 动作后降级；
 * 超时 / 连接失败 / 非 2xx / 响应非法 / 模型失败直接降级。每次请求尝试都写 T_AI_ACTION_CALL。
 *
 * <p>循环不持有长事务：模型调用在事务外；每次行动执行由 BattleService 的独立事务完成；
 * 每次留痕 / 降级由 {@link AiDecisionCallLogService} 的独立事务完成。这样业务拒绝不会污染循环事务。
 */
@Service
public class AiDecisionLoopRunner {

    private static final int MAX_ATTEMPTS_PER_STEP = 3;
    private static final int MAX_EXECUTED_ACTIONS = 20;

    private final AiDecisionClient client;
    private final AiDecisionContextBuilder contextBuilder;
    private final AiDecisionToolCatalogBuilder toolCatalogBuilder;
    private final AiDecisionActionExecutor actionExecutor;
    private final AiDecisionCallLogService callLogService;
    private final BattleService battleService;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AiDecisionLoopRunner(AiDecisionClient client,
                                AiDecisionContextBuilder contextBuilder,
                                AiDecisionToolCatalogBuilder toolCatalogBuilder,
                                AiDecisionActionExecutor actionExecutor,
                                AiDecisionCallLogService callLogService,
                                BattleService battleService,
                                JdbcTemplate jdbc,
                                ObjectMapper objectMapper) {
        this.client = client;
        this.contextBuilder = contextBuilder;
        this.toolCatalogBuilder = toolCatalogBuilder;
        this.actionExecutor = actionExecutor;
        this.callLogService = callLogService;
        this.battleService = battleService;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public enum LoopOutcome {
        COMPLETED, DEGRADED, STOPPED
    }

    public LoopOutcome run(String campaignId, String actorCampaignCharacterId, AiDecisionLoopToken token) {
        int stepNo = 1;
        int attemptNo = 1;
        int executedCount = 0;
        Map<String, Object> feedback = null;
        while (true) {
            if (!eligible(campaignId, actorCampaignCharacterId, token)) {
                return LoopOutcome.STOPPED;
            }
            AiDecisionContext context;
            List<Map<String, Object>> tools;
            try {
                context = contextBuilder.build(campaignId, actorCampaignCharacterId);
                tools = toolCatalogBuilder.build(campaignId, actorCampaignCharacterId);
            } catch (BizException e) {
                recordBuildFailure(campaignId, actorCampaignCharacterId, stepNo, attemptNo, e.getMessage());
                return LoopOutcome.DEGRADED;
            } catch (RuntimeException e) {
                recordBuildFailure(campaignId, actorCampaignCharacterId, stepNo, attemptNo,
                        "请求构建异常：" + safeMessage(e));
                return LoopOutcome.DEGRADED;
            }
            Set<String> availableTools = namesOf(tools);
            String requestId = UserService.newId();
            String callId = AiDecisionCallLogService.newCallId();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("protocolVersion", "2.0");
            payload.put("requestId", requestId);
            payload.put("campaignId", campaignId);
            payload.put("roundNo", context.roundNo());
            payload.put("stepNo", stepNo);
            payload.put("npc", context.npc());
            payload.put("state", context.state());
            payload.put("history", context.history());
            payload.put("tools", tools);
            payload.put("feedback", feedback);
            callLogService.start(callId, requestId, campaignId, actorCampaignCharacterId,
                    context.npc().characterId(), context.npc().personaId(), context.roundNo(), stepNo, attemptNo);

            DecisionCallResult result;
            try {
                result = client.requestDecision(requestId, payload);
            } catch (RuntimeException e) {
                String reason = "CLIENT_ERROR: " + safeMessage(e);
                callLogService.degradeFailedCall(callId, campaignId, actorCampaignCharacterId,
                        null, null, reason, 0L);
                return LoopOutcome.DEGRADED;
            }

            String toolName = result.toolName();
            String argsJson = result.success() ? toJson(result.arguments()) : null;
            if (!eligible(campaignId, actorCampaignCharacterId, token)) {
                callLogService.abandoned(callId, toolName, argsJson,
                        "响应已作废：循环已取消或角色不再满足托管条件", result.latencyMs());
                return LoopOutcome.STOPPED;
            }
            if (!result.success()) {
                String reason = result.outcome().name() + ": " + (result.errorMessage() == null ? "AI 中心调用失败" : result.errorMessage());
                callLogService.degradeFailedCall(callId, campaignId, actorCampaignCharacterId,
                        toolName, argsJson, reason, result.latencyMs());
                return LoopOutcome.DEGRADED;
            }
            if (toolName == null || !availableTools.contains(toolName)) {
                String reason = "工具 " + toolName + " 不在本次可用工具清单中";
                LoopOutcome handled = handleIllegal(callId, campaignId, actorCampaignCharacterId,
                        toolName, argsJson, reason, result.latencyMs(), stepNo, attemptNo);
                if (handled != null) {
                    return handled;
                }
                feedback = feedback(toolName, reason);
                attemptNo++;
                continue;
            }
            AiDecisionActionExecutor.AiActionResult actionResult = actionExecutor.execute(
                    campaignId, actorCampaignCharacterId, toolName, result.arguments());
            if (!actionResult.success()) {
                String reason = actionResult.message() == null ? "动作被规则拒绝" : actionResult.message();
                LoopOutcome handled = handleIllegal(callId, campaignId, actorCampaignCharacterId,
                        toolName, argsJson, reason, result.latencyMs(), stepNo, attemptNo);
                if (handled != null) {
                    return handled;
                }
                feedback = feedback(toolName, reason);
                attemptNo++;
                continue;
            }
            callLogService.executed(callId, toolName, argsJson, actionResult.actionId(), result.latencyMs());
            if ("end_turn".equals(toolName)) {
                return LoopOutcome.COMPLETED;
            }
            executedCount++;
            if (executedCount >= MAX_EXECUTED_ACTIONS) {
                callLogService.degradeExecutedLimit(callId, campaignId, actorCampaignCharacterId,
                        "MAX_ACTIONS_REACHED: 已成功执行 " + MAX_EXECUTED_ACTIONS + " 个动作且第 "
                                + MAX_EXECUTED_ACTIONS + " 个不是 end_turn");
                return LoopOutcome.DEGRADED;
            }
            stepNo++;
            attemptNo = 1;
            feedback = null;
        }
    }

    /** 返回 null 表示已写拒绝留痕并继续重试；返回非 null 表示已降级终止。 */
    private LoopOutcome handleIllegal(String callId, String campaignId, String campaignCharacterId,
                                      String toolName, String argsJson, String reason, long latencyMs,
                                      int stepNo, int attemptNo) {
        if (attemptNo >= MAX_ATTEMPTS_PER_STEP) {
            callLogService.degradeIllegalAttempt(callId, campaignId, campaignCharacterId, toolName, argsJson,
                    reason, "ILLEGAL_ACTION_RETRIES_EXHAUSTED: 第 " + stepNo + " 步尝试 "
                            + MAX_ATTEMPTS_PER_STEP + " 次仍不合法", latencyMs);
            return LoopOutcome.DEGRADED;
        }
        callLogService.rejected(callId, toolName, argsJson, reason, latencyMs);
        return null;
    }

    private void recordBuildFailure(String campaignId, String actorCcId, int stepNo, int attemptNo, String message) {
        String requestId = UserService.newId();
        String callId = AiDecisionCallLogService.newCallId();
        String characterId = actorCharacterId(actorCcId);
        Integer round = campaignRound(campaignId);
        callLogService.start(callId, requestId, campaignId, actorCcId, characterId, null,
                round == null ? 1 : round, stepNo, attemptNo);
        callLogService.degradeFailedCall(callId, campaignId, actorCcId, null, null,
                "REQUEST_BUILD_FAILED: " + (message == null ? "请求上下文取数失败" : message), 0L);
    }

    private boolean eligible(String campaignId, String actorCcId, AiDecisionLoopToken token) {
        if (token.isCancelled()) {
            return false;
        }
        List<Map<String, Object>> campaigns = jdbc.queryForList(
                "select status from public.t_campaign where campaign_id = ?", campaignId);
        if (campaigns.isEmpty()) {
            return false;
        }
        String status = stringOf(campaigns.get(0).get("STATUS"));
        if (CampaignStatuses.blocksActions(status) || CampaignStatuses.isTerminal(status)) {
            return false;
        }
        Integer configOn = jdbc.queryForObject(
                "select count(*) from public.t_ai_campaign_config where campaign_id = ? and ai_enabled = 1",
                Integer.class, campaignId);
        if (configOn == null || configOn == 0) {
            return false;
        }
        Integer hosted = jdbc.queryForObject(
                "select count(*) from public.t_campaign_character where campaign_id = ? and campaign_character_id = ?"
                        + " and status = 'ACTIVE' and coalesce(ai_hosted, 0) = 1",
                Integer.class, campaignId, actorCcId);
        if (hosted == null || hosted == 0) {
            return false;
        }
        String current = battleService.currentActorCampaignCharacterId(campaignId);
        return actorCcId.equals(current);
    }

    private static Set<String> namesOf(List<Map<String, Object>> tools) {
        Set<String> names = new java.util.LinkedHashSet<>();
        for (Map<String, Object> tool : tools) {
            Object function = tool.get("function");
            if (function instanceof Map<?, ?> map && map.get("name") instanceof String name) {
                names.add(name);
            }
        }
        return names;
    }

    private Map<String, Object> feedback(String toolName, String reason) {
        Map<String, Object> feedback = new LinkedHashMap<>();
        feedback.put("rejectedTool", toolName == null ? "" : toolName);
        String trimmed = reason == null ? "动作不合法" : reason;
        feedback.put("reason", trimmed.length() <= 500 ? trimmed : trimmed.substring(0, 500));
        return feedback;
    }

    private String toJson(Object value) {
        if (value == null) {
            return "{}";
        }
        try {
            String json = objectMapper.writeValueAsString(value);
            return json.length() <= 4000 ? json : json.substring(0, 4000);
        } catch (RuntimeException e) {
            return "{}";
        }
    }

    private String actorCharacterId(String actorCcId) {
        List<String> rows = jdbc.queryForList(
                "select character_id from public.t_campaign_character where campaign_character_id = ?",
                String.class, actorCcId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Integer campaignRound(String campaignId) {
        List<Integer> rows = jdbc.query(
                "select round_no from public.t_campaign where campaign_id = ?",
                (rs, rowNum) -> rs.getObject(1, Integer.class), campaignId);
        return rows.isEmpty() || rows.get(0) == null ? 1 : rows.get(0);
    }

    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String safeMessage(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
