package com.flyfish.prd.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** AI 决策记录仓库（一次尝试一行；归组键 {@code (request_id, attempt_no)}）。 */
public interface AiDecisionRepository extends JpaRepository<AiDecisionEntity, String> {

    List<AiDecisionEntity> findByCampaignIdAndStatusOrderByCreatedAtAsc(String campaignId, String status);

    List<AiDecisionEntity> findByCampaignIdAndStatusOrderByCreatedAtDesc(String campaignId, String status);

    List<AiDecisionEntity> findByCampaignIdAndCharacterIdAndStatusOrderByCreatedAtAsc(
            String campaignId, String characterId, String status);

    List<AiDecisionEntity> findByCampaignIdOrderByCreatedAtDesc(String campaignId);

    List<AiDecisionEntity> findByRequestIdOrderByAttemptNoAsc(String requestId);

    Optional<AiDecisionEntity> findByRequestIdAndAttemptNo(String requestId, Integer attemptNo);

    List<AiDecisionEntity> findByCampaignIdAndStatusAndReviewDeadlineAtBefore(
            String campaignId, String status, LocalDateTime deadline);

    List<AiDecisionEntity> findByCampaignIdAndStatusInOrderByCreatedAtDesc(
            String campaignId, java.util.Collection<String> statuses);

    /**
     * 该战役**最近一条非战斗决策**（`battle_id is null`；批次 45 / 契约 §51.2 第 3 条）——
     * 非战斗轮转的「续位」与「节流」都以它为准：
     * 下一位 = 它的 `character_id` 之后的第一位 NPC；节流 = 距它的 `created_at` ≥ 间隔秒数。
     *
     * 任何状态都算（FAILED 占位行也占位）：失败那一轮已经过账，不应在同一位置反复重试。
     */
    Optional<AiDecisionEntity> findFirstByCampaignIdAndBattleIdIsNullOrderByCreatedAtDesc(String campaignId);

    /** 某场战斗某一回合的全部决策行（批次 45 / 契约 §51.2 第 2 条「本回合已发起过」的判据）。 */
    List<AiDecisionEntity> findByBattleIdAndRoundNo(String battleId, Integer roundNo);
}
