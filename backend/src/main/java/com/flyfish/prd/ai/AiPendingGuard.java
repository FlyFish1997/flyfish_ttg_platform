package com.flyfish.prd.ai;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 「待审窗口」闸门（批次 39 / D28，契约 §46.3；业务规则 §18.1）。
 *
 * 口径：**一个回合里前位角色未完成行动时，后位角色不能行动**。所以只要该战役还有
 * {@code PENDING_REVIEW} 决策，战斗行动一律 `40942`。
 *
 * 单独抽成一个只依赖仓库的小组件，是为了**不让服务之间循环依赖**：
 * `AiDecisionService` → `BattleService`（执行 AI 行动），`BattleService` → 这里（查闸门）。
 */
@Component
public class AiPendingGuard {

    private final AiDecisionRepository decisionRepository;

    public AiPendingGuard(AiDecisionRepository decisionRepository) {
        this.decisionRepository = decisionRepository;
    }

    /**
     * 该战役是否有待审决策；有则抛 `40942`。顺带把**过期未处置**的决策惰性置为「超时暂停」，
     * 免得一条 60 秒前的待审把战场永久卡住（契约 §46.3 的惰性判定）。
     */
    public void requireClear(String campaignId) {
        requireClear(campaignId, null);
    }

    /**
     * 同上，但**放行指定的一条决策**（批次 39 修 P1 / verifier F-21）。
     *
     * 原因：`approve` / `override` 的执行走 `REQUIRES_NEW` 内层事务，内层看不到外层
     * 「已改成 APPROVED」的未提交变更，库里那条决策仍是 `PENDING_REVIEW` → 闸门会把
     * **正在执行的自己**当成「前位未完成」，战斗类动作全部自锁（P1）。
     * 人类发起的战斗行动走 {@link #requireClear(String)}（ignore 为 null），语义不变。
     */
    public void requireClear(String campaignId, String ignoreDecisionId) {
        suspendExpired(campaignId);
        // 批次 39：**超时暂停也算「未完成」**。业务规则 §18.1 的口径是整场暂停等主持人，
        // 所以 PENDING_REVIEW 与 SUSPENDED 都挡住后续行动（修 P2：原先只看 PENDING_REVIEW，
        // 会让超时自动解除暂停）。
        List<AiDecisionEntity> blocking = decisionRepository.findByCampaignIdAndStatusInOrderByCreatedAtDesc(
                campaignId, List.of(AiCodes.PENDING_REVIEW, AiCodes.SUSPENDED));
        List<AiDecisionEntity> others = blocking.stream()
                .filter(decision -> ignoreDecisionId == null
                        || !ignoreDecisionId.equals(decision.getDecisionId()))
                .toList();
        if (!others.isEmpty()) {
            AiDecisionEntity first = others.get(0);
            throw new BizException(ErrorCode.AI_PENDING_BLOCKS,
                    "还有未完成决策（" + first.getDecisionId() + "，状态 " + first.getStatus()
                            + "），前位行动未完成");
        }
    }

    /** 过期待审 → 超时暂停（无后台任务，读取时判定）。 */
    public void suspendExpired(String campaignId) {
        LocalDateTime now = LocalDateTime.now();
        List<AiDecisionEntity> expired = decisionRepository
                .findByCampaignIdAndStatusAndReviewDeadlineAtBefore(
                        campaignId, AiCodes.PENDING_REVIEW, now);
        if (expired.isEmpty()) {
            return;
        }
        for (AiDecisionEntity decision : expired) {
            decision.setStatus(AiCodes.SUSPENDED);
            decision.setUpdatedAt(now);
        }
        decisionRepository.saveAll(expired);
    }
}
