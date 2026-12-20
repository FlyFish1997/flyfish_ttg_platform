package com.flyfish.prd.ai.decision;

/**
 * 回合事件（PRD-09）：只在当前行动者可能切换、或人类对战役执行了一次动作后发布。
 * 监听器在事务提交后触发 AI 回合编排；AI 自己执行的路径由决策循环结束后再触发下一位，不重复入队。
 */
public record CampaignAiTurnEvent(String campaignId, String actorCampaignCharacterId, boolean humanAction) {
}
