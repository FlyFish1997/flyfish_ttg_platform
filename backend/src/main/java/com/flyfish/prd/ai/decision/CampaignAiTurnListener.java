package com.flyfish.prd.ai.decision;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** 回合事件监听：事务提交后再调度编排器，避免异步线程读到未提交的行动 / 行动者状态。 */
@Component
public class CampaignAiTurnListener {

    private final CampaignAiTurnOrchestrator orchestrator;

    public CampaignAiTurnListener(CampaignAiTurnOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTurnEvent(CampaignAiTurnEvent event) {
        if (event.humanAction()) {
            orchestrator.onHumanAction(event.campaignId(), event.actorCampaignCharacterId());
        } else {
            orchestrator.maybeStart(event.campaignId());
        }
    }
}
